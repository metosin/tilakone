(ns tilakone.util
  #?@(:cljs
      [(:require [goog.string :as gstring]
                 [goog.string.format])]))

;;
;; Generic utils:
;;

(defn find-first [pred? coll]
  (some (fn [v]
          (when (pred? v)
            v))
        coll))

(defn- fmt [& args]
  #?(:clj  (apply format args)
     :cljs (apply gstring/format args)))

;;
;; State:
;;

;;
;; Compilation:
;;
;; The compiled data is kept in the FSM's metadata, so a compiled FSM is still
;; the same plain map: it prints, compares and stores like the uncompiled one,
;; and `assoc` (e.g. a new :state or :value) keeps it compiled. Changing the
;; keys the compiled data is built from makes it stale.
;;

(def ^:private source-keys
  "The keys of the FSM the compiled data is built from: the states, and what
  the runtime checks depend on."
  [:states :signal-schema :value-schema :state-path :get-state :set-state])

(defn- compiled
  "The compiled data of the FSM, if it's compiled from its current
  `source-keys`."
  [fsm]
  (let [c (-> fsm meta ::compiled)]
    (when (and c
               (identical? (get-in c [:source :states]) (:states fsm))
               ; The others are small, and may be given again in each call's options:
               (every? #(= (get-in c [:source %]) (get fsm %)) (rest source-keys)))
      c)))

(defn compiled? [fsm]
  (some? (compiled fsm)))

(defn- state-index [states]
  ; The first state with a name wins, as in a linear search:
  (reduce (fn [index state]
            (let [state-name (:name state)]
              (if (contains? index state-name)
                index
                (assoc index state-name state))))
          {}
          states))

(defn- build [fsm extra]
  (vary-meta fsm assoc ::compiled (merge extra
                                         {:source (select-keys fsm source-keys)
                                          :index  (state-index (:states fsm))})))

(defn compile-fsm
  "Returns the FSM with its compiled data in the metadata. Without `extra`,
  returns the FSM as is if it's already compiled. With `extra` data, e.g. the
  `:validation` and its runtime `:checks`, always compiles it again."
  ([fsm] (if (compiled? fsm) fsm (build fsm nil)))
  ([fsm extra] (build fsm extra)))

(defn validation
  "The `:validation` the FSM was last compiled with, even if its compiled data
  is stale: e.g. a variant of a compiled FSM keeps it."
  [fsm]
  (-> fsm meta ::compiled :validation))

(defn checks
  "The runtime checks of a compiled FSM, see `tilakone.validation/Checks`."
  [fsm]
  (:checks (compiled fsm)))

(defn state
  "The state with the given name. Uses the compiled index; an uncompiled FSM is
  compiled for this lookup, which costs about the same as a linear search."
  [fsm state-name]
  (-> fsm (compile-fsm) (compiled) :index (get state-name)))

(defn current-state [fsm]
  (state fsm (-> fsm :state)))

;;
;; Helper to find guards or actions:
;;

(defn- get-transition-fns [fn-type fsm transition]
  (let [from (-> fsm :state)
        to   (-> transition :to (or from))]
    (if (= from to)
      ; No state change:
      (concat (-> transition fn-type)
              (-> fsm (state from) :stay fn-type))
      ; State change:
      (concat (-> fsm (state from) :leave fn-type)
              (-> transition fn-type)
              (-> fsm (state to) :enter fn-type)))))

(def ^:private get-transition-guards (partial get-transition-fns :guards))
(def ^:private get-transition-actions (partial get-transition-fns :actions))

;;
;; Callbacks:
;;

(defn- callback-fsm
  "The FSM given to the `guard?` and `action!` callbacks. The value is given to
  them as a separate argument, so it's not in the FSM. They get the `:signal`,
  the `:transition` being taken, and its target state as `:to-state` (the
  current state when the transition stays in it). `:state` is the name of the
  current state."
  [fsm signal transition]
  (-> fsm
      (dissoc :value)
      (assoc :signal signal
             :transition transition
             :to-state (-> transition :to (or (:state fsm))))))

;;
;; Guards:
;;

(defn- missing-fn! [type fn-key data-key data fsm]
  (throw (ex-info (fmt "%s %s in state [%s], but the FSM has no %s function"
                       (name data-key)
                       (pr-str data)
                       (pr-str (-> fsm :state))
                       fn-key)
                  {:type    type
                   :state   (-> fsm :state)
                   :signal  (-> fsm :signal)
                   data-key data})))

(defn- try-guard [fsm value guard]
  ; Checked outside the try, so that a missing function is an error and not a
  ; rejected guard:
  (when-not (-> fsm :guard?)
    (missing-fn! :tilakone.core/missing-guard-fn :guard? :guard guard fsm))
  (try
    (let [guard?   (-> fsm :guard?)
          response (guard? (assoc fsm :guard guard) value)]
      {:allow? (if response true false)
       :guard  guard
       :result response})
    (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) e
      {:allow? false
       :guard  guard
       :result e})))

(defn apply-guards [fsm signal transition]
  (let [value (-> fsm :value)
        fsm   (callback-fsm fsm signal transition)]
    (->> (get-transition-guards fsm transition)
         (map #(try-guard fsm value %))
         (seq))))

;;
;; Transitions:
;;

(defn- default-match? [signal on]
  (= signal on))

(defn get-transitions [fsm signal]
  (let [match? (-> fsm :match? (or default-match?))]
    (->> fsm
         (current-state)
         :transitions
         (filter (fn [{:keys [on]}]
                   (or (= on :tilakone.core/_)
                       (match? signal on))))
         (seq))))

(defn- check-transition
  "Runs the guards of the transition until one rejects it. Returns a map with
  `:allow?` and `:transition`, plus `:rejected-by-guards` (the result of the
  guard that rejected the transition) if it was not allowed."
  [fsm signal transition]
  (let [value    (-> fsm :value)
        fsm      (callback-fsm fsm signal transition)
        rejected (some (fn [guard]
                         (let [result (try-guard fsm value guard)]
                           (when-not (:allow? result)
                             result)))
                       (get-transition-guards fsm transition))]
    (cond-> {:allow?     (nil? rejected)
             :transition transition}
      rejected (assoc :rejected-by-guards [rejected]))))

(defn- missing-transition! [fsm signal]
  (let [state-name (-> fsm (current-state) :name)]
    (throw (ex-info (fmt "missing transition from state [%s] with signal [%s]"
                         state-name
                         (pr-str signal))
                    {:type   :tilakone.core/missing-transition
                     :state  state-name
                     :signal signal}))))

(defn- none-allowed! [fsm signal transition-checks]
  (let [state-name (-> fsm (current-state) :name)]
    (throw (ex-info (fmt "transition from state [%s] with signal [%s] forbidden by guard(s)"
                         state-name
                         (pr-str signal))
                    {:type        :tilakone.core/rejected-by-guard
                     :state       state-name
                     :signal      signal
                     ; Every candidate transition, with the guard that rejected it:
                     :transitions transition-checks}))))

(defn get-transition [fsm signal]
  (let [transitions (or (get-transitions fsm signal)
                        (missing-transition! fsm signal))
        ; Stops at the first allowed transition, so the guards of the later
        ; transitions are not run:
        result      (reduce (fn [rejected transition]
                              (let [check (check-transition fsm signal transition)]
                                (if (:allow? check)
                                  (reduced check)
                                  (conj rejected check))))
                            []
                            transitions)]
    (if (map? result)
      (:transition result)
      (none-allowed! fsm signal result))))

;;
;; Actions:
;;

(defn apply-actions
  "Runs the actions of the transition and returns the new value."
  [fsm signal transition]
  (let [action! (-> fsm :action!)
        value   (-> fsm :value)
        fsm     (callback-fsm fsm signal transition)]
    (reduce (fn [value action]
              (when-not action!
                (missing-fn! :tilakone.core/missing-action-fn :action! :action action fsm))
              (action! (assoc fsm :action action) value))
            value
            (get-transition-actions fsm transition))))
