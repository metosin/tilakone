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


(defn state [fsm state-name]
  (->> fsm
       :states
       (find-first #(-> % :name (= state-name)))))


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
  "The FSM given to the `guard?` and `action!` callbacks: the value is given to
  them as a separate argument, so it's not in the FSM."
  [fsm signal]
  (-> fsm
      (dissoc :value)
      (assoc :signal signal)))


;;
;; Guards:
;;


(defn- try-guard [fsm value guard]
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
        fsm   (callback-fsm fsm signal)]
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
        fsm      (callback-fsm fsm signal)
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
        fsm     (callback-fsm fsm signal)]
    (reduce (fn [value action]
              (action! (assoc fsm :action action) value))
            value
            (get-transition-actions fsm transition))))
