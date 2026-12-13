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

(defn- state-index
  "Indexes the states, and their substates in `:states`, by name: `:index` has
  the states, and `:parent` the name of each substate's parent state. The first
  state with a name wins, as in a linear search."
  ([states] (state-index {:index {}, :parent {}} nil states))
  ([acc parent states]
   (reduce (fn [acc state]
             (let [state-name (:name state)]
               (if (or (not (map? state)) (contains? (:index acc) state-name))
                 acc
                 (cond-> (assoc-in acc [:index state-name] state)
                   (some? parent) (assoc-in [:parent state-name] parent)
                   (sequential? (:states state)) (state-index state-name (:states state))))))
           acc
           states)))

(defn- build [fsm extra]
  (vary-meta fsm assoc ::compiled (merge extra
                                         {:source (select-keys fsm source-keys)}
                                         (state-index (:states fsm)))))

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
;; Hierarchy: a state can have substates in `:states`. Names are unique in the
;; whole tree, so a state's name tells its path from the top.
;;

(defn compound?
  "`true` if the state has substates."
  [state]
  (boolean (seq (:states state))))

(defn all-states
  "The states and their substates, depth first."
  [states]
  (when (sequential? states)
    (mapcat (fn [state]
              (cons state (when (map? state) (all-states (:states state)))))
            states)))

(defn path
  "The names of the state's ancestors and the state, from the top, or `nil` if
  there's no such state."
  [fsm state-name]
  (let [{:keys [index parent]} (-> fsm (compile-fsm) (compiled))]
    (when (contains? index state-name)
      (loop [path (list state-name)]
        (if-let [p (get parent (first path))]
          (recur (conj path p))
          (vec path))))))

(defn initial-path
  "The names of the states entered below the state when entering it: its
  `:initial` substate (default its first), and that one's, down to a state
  without substates. Empty for a state without substates."
  [fsm state-name]
  (loop [path [], s (state fsm state-name)]
    (if (compound? s)
      (let [child-name (if (contains? s :initial)
                         (:initial s)
                         (-> s :states first :name))]
        (recur (conj path child-name) (state fsm child-name)))
      path)))

(defn- common-ancestor
  "The deepest state in both paths, or `nil` if they have none in common."
  [path-a path-b]
  (->> (map vector path-a path-b)
       (take-while (fn [[a b]] (= a b)))
       (last)
       (first)))

(defn- below
  "The names in the path after `state-name`, or the whole path if `state-name`
  is `nil`."
  [path state-name]
  (if (nil? state-name)
    path
    (vec (rest (drop-while #(not= state-name %) path)))))

(defn transition-plan
  "What taking the transition of the `source` state does, when the current
  state (the innermost one) is `(:state fsm)`:

  - `:stay`: the states that stay, from the current state up to `source`,
    when the transition has no `:to`, or its `:to` is the current state.
  - `:exit`: the states left, innermost first.
  - `:enter`: the states entered, outermost first, down to a state without
    substates: a `:to` with substates enters its `:initial` substate.
  - `:to`: the new current state, the innermost one.

  The states below the deepest state shared by the source's and the target's
  paths are left and entered. So a transition to a substate of the source
  doesn't leave the source, and a transition to an ancestor of the source
  leaves the ancestor's substates and enters its initial substate again."
  [fsm source transition]
  (let [current (:state fsm)
        active  (path fsm current)
        target  (:to transition)]
    (if (or (nil? target) (= target current source))
      {:stay (vec (reverse (drop-while #(not= source %) active)))
       :exit []
       :enter []
       :to current}
      (let [target-path (path fsm target)
            domain      (common-ancestor (path fsm source) target-path)
            enter       (into (below target-path domain) (initial-path fsm target))]
        {:stay []
         :exit (vec (reverse (below active domain)))
         :enter enter
         :to (or (peek enter) current)}))))

;;
;; Helper to find guards or actions:
;;

(defn- get-transition-fns
  "The guards or actions of taking the transition of the `source` state
  (default the current state): the `:leave` ones of the states left, innermost
  first, the transition's own, and the `:enter` ones of the states entered,
  outermost first. Or, when no state is left, the transition's own and the
  `:stay` ones of the states that stay, innermost first."
  ([fn-type fsm transition] (get-transition-fns fn-type fsm (:state fsm) transition))
  ([fn-type fsm source transition]
   (let [{:keys [stay exit enter]} (transition-plan fsm source transition)
         fns-of                    (fn [k state-names]
                                     (mapcat #(-> fsm (state %) k fn-type) state-names))]
     (concat (fns-of :leave exit)
             (-> transition fn-type)
             (fns-of :enter enter)
             (fns-of :stay stay)))))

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
  current state. With substates, both are the innermost states, and `:source`
  is the state whose transition is taken."
  ([fsm signal transition] (callback-fsm fsm signal (:state fsm) transition))
  ([fsm signal source transition]
   (-> fsm
       (dissoc :value)
       (assoc :signal signal
              :source source
              :transition transition
              :to-state (:to (transition-plan fsm source transition))))))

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

(defn apply-guards
  "Runs all the guards of taking the transition of the `source` state (default
  the current state), and returns their results."
  ([fsm signal transition] (apply-guards fsm signal (:state fsm) transition))
  ([fsm signal source transition]
   (let [value (-> fsm :value)
         fsm   (callback-fsm fsm signal source transition)]
     (->> (get-transition-guards fsm source transition)
          (map #(try-guard fsm value %))
          (seq)))))

;;
;; Transitions:
;;

(defn- default-match? [signal on]
  (= signal on))

(defn candidates
  "The transitions that match the signal, as `{:source <state name>,
  :transition <transition>}`: the current state's first, then its parent's,
  up to the top, each in order."
  [fsm signal]
  (let [match? (-> fsm :match? (or default-match?))]
    (->> (path fsm (:state fsm))
         (reverse)
         (mapcat (fn [source]
                   (for [transition (:transitions (state fsm source))
                         :let [on (:on transition)]
                         :when (or (= on :tilakone.core/_)
                                   (match? signal on))]
                     {:source source, :transition transition})))
         (seq))))

(defn get-transitions [fsm signal]
  (seq (map :transition (candidates fsm signal))))

(defn- check-transition
  "Runs the guards of the candidate's transition until one rejects it. Returns
  the candidate with `:allow?`, plus `:rejected-by-guards` (the result of the
  guard that rejected the transition) if it was not allowed."
  [fsm signal {:keys [source transition] :as candidate}]
  (let [value    (-> fsm :value)
        fsm      (callback-fsm fsm signal source transition)
        rejected (some (fn [guard]
                         (let [result (try-guard fsm value guard)]
                           (when-not (:allow? result)
                             result)))
                       (get-transition-guards fsm source transition))]
    (cond-> (assoc candidate :allow? (nil? rejected))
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
                     :transitions (mapv #(dissoc % :source) transition-checks)}))))

(defn select-transition
  "The first candidate (see `candidates`) whose guards allow it, as
  `{:source <state name>, :transition <transition>}`. A transition of a
  substate is tried before its parent's, so a substate can handle a signal
  differently, and a signal its transitions don't handle, or whose guards
  reject it, goes to the parent. Throws if no transition matches the signal, or
  the guards reject every one."
  [fsm signal]
  (let [candidates (or (candidates fsm signal)
                       (missing-transition! fsm signal))
        ; Stops at the first allowed transition, so the guards of the later
        ; transitions are not run:
        result     (reduce (fn [rejected candidate]
                             (let [check (check-transition fsm signal candidate)]
                               (if (:allow? check)
                                 (reduced check)
                                 (conj rejected check))))
                           []
                           candidates)]
    (if (map? result)
      (select-keys result [:source :transition])
      (none-allowed! fsm signal result))))

(defn get-transition [fsm signal]
  (:transition (select-transition fsm signal)))

;;
;; Actions:
;;

(defn apply-actions
  "Runs the actions of taking the transition of the `source` state (default the
  current state) and returns the new value."
  ([fsm signal transition] (apply-actions fsm signal (:state fsm) transition))
  ([fsm signal source transition]
   (let [action! (-> fsm :action!)
         value   (-> fsm :value)
         fsm     (callback-fsm fsm signal source transition)]
     (reduce (fn [value action]
               (when-not action!
                 (missing-fn! :tilakone.core/missing-action-fn :action! :action action fsm))
               (action! (assoc fsm :action action) value))
             value
             (get-transition-actions fsm source transition)))))
