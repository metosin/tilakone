(ns tilakone.util
  (:require [clojure.set :as set]
            #?@(:cljs [[goog.string :as gstring]
                       [goog.string.format]])))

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
  the states, `:parent` the name of each substate's parent state, and `:order`
  each state's position, depth first (document order). The first state with a
  name wins, as in a linear search."
  ([states] (state-index {:index {}, :parent {}, :order {}} nil states))
  ([acc parent states]
   (reduce (fn [acc state]
             (let [state-name (:name state)]
               (if (or (not (map? state)) (contains? (:index acc) state-name))
                 acc
                 (cond-> (-> acc
                             (assoc-in [:index state-name] state)
                             (assoc-in [:order state-name] (count (:order acc))))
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
;; whole tree, so a state's name tells its path from the top. A state with
;; `:type :parallel` is in all its substates (regions) at once; otherwise it's
;; in one of them.
;;

(defn compound?
  "`true` if the state has substates (also a parallel state)."
  [state]
  (boolean (seq (:states state))))

(defn parallel?
  "`true` if the state is a parallel state: in all its substates at once."
  [state]
  (and (= :parallel (:type state)) (compound? state)))

(defn all-states
  "The states and their substates, depth first."
  [states]
  (when (sequential? states)
    (mapcat (fn [state]
              (cons state (when (map? state) (all-states (:states state)))))
            states)))

(defn parent
  "The name of the state's parent state, or `nil` for a top-level state."
  [fsm state-name]
  (-> fsm (compile-fsm) (compiled) :parent (get state-name)))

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

(defn in-order
  "The state names in document order: depth first, parents before their
  substates."
  [fsm state-names]
  (let [order (-> fsm (compile-fsm) (compiled) :order)]
    (vec (sort-by #(get order %) state-names))))

(defn- descendant?
  "`true` if the state is below the ancestor. Every state is below `nil`, the
  top."
  [fsm state-name ancestor]
  (or (nil? ancestor)
      (boolean (some #{ancestor} (pop (path fsm state-name))))))

(defn initial-substate
  "The name of the state's `:initial` substate, default its first."
  [state]
  (if (contains? state :initial)
    (:initial state)
    (-> state :states first :name)))

(defn entry-states
  "The names of the states entered below the state when entering it,
  outermost first: its `:initial` substate (default the first), and that
  one's, down to states without substates; for a parallel state, all its
  substates. Empty for a state without substates."
  [fsm state-name]
  (let [s (state fsm state-name)]
    (cond
      (parallel? s) (vec (mapcat (fn [region]
                                   (cons (:name region) (entry-states fsm (:name region))))
                                 (:states s)))
      (compound? s) (let [child (initial-substate s)]
                      (vec (cons child (entry-states fsm child))))
      :else [])))

(defn active-states
  "The names of the active states of the internal context, a set: `:active`,
  or the current state `:state` and its ancestors."
  [fsm]
  (or (:active fsm) (set (path fsm (:state fsm)))))

(defn leaves
  "The innermost of the active states, in document order."
  [fsm active]
  (in-order fsm (remove #(compound? (state fsm %)) active)))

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

(defn- transition-domain
  "The state whose substates a transition from `source` to `target` leaves and
  enters: the deepest state in both paths, but not a parallel state, as only
  part of a parallel state can't be left. `nil` for the top."
  [fsm source target]
  (loop [domain (common-ancestor (path fsm source) (path fsm target))]
    (if (and (some? domain) (parallel? (state fsm domain)))
      (recur (parent fsm domain))
      domain)))

(defn transition-plan
  "What taking the transition of the `source` state does, when the transition
  was found from the innermost state `(:state fsm)`, and the active states are
  `(active-states fsm)`:

  - `:stay`: the states that stay, from the innermost state up to `source`,
    when the transition has no `:to`, or its `:to` is the innermost state.
  - `:exit`: the states left, innermost first.
  - `:enter`: the states entered, outermost first, down to states without
    substates: a state with substates enters its `:initial` substate, and a
    parallel state all its substates.
  - `:active`: the active states after.
  - `:to`: the target state, or the innermost state when staying.

  The active states below the transition's domain are left and entered: the
  deepest state shared by the source's and the target's paths, or the state
  around it if that's a parallel state. So a transition to a substate of the
  source doesn't leave the source, and a transition to an ancestor of the
  source leaves the ancestor's substates and enters its initial substate
  again."
  [fsm source transition]
  (let [current (:state fsm)
        active  (active-states fsm)
        target  (:to transition)]
    (if (or (nil? target) (= target current source))
      {:stay   (vec (reverse (drop-while #(not= source %) (path fsm current))))
       :exit   []
       :enter  []
       :active active
       :to     current}
      (let [domain     (transition-domain fsm source target)
            path-below (below (path fsm target) domain)
            on-path?   (set path-below)
            ; The target's substates, and the other substates of the parallel
            ; states on the way to the target:
            more       (concat (entry-states fsm target)
                               (mapcat (fn [state-name]
                                         (let [s (state fsm state-name)]
                                           (when (and (not= state-name target) (parallel? s))
                                             (->> (:states s)
                                                  (map :name)
                                                  (remove on-path?)
                                                  (mapcat #(cons % (entry-states fsm %)))))))
                                       path-below))
            enter      (in-order fsm (distinct (concat path-below more)))
            exit       (vec (rseq (in-order fsm (filter #(descendant? fsm % domain) active))))]
        {:stay   []
         :exit   exit
         :enter  enter
         :active (into (apply disj active exit) enter)
         :to     target}))))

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
  current state. With substates, `:state` is the innermost state the
  transition was found from, `:source` the state whose transition it is, and
  `:active` the set of active states."
  ([fsm signal transition] (callback-fsm fsm signal (:state fsm) transition))
  ([fsm signal source transition]
   (-> fsm
       (dissoc :value)
       (assoc :signal signal
              :source source
              :active (active-states fsm)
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
  "The transitions that match the signal, found from the innermost state
  `leaf` (default the current state `(:state fsm)`), as `{:leaf <leaf>,
  :source <state name>, :index <index in its :transitions>, :transition
  <transition>}`: the leaf's first, then its parent's, up to the top, each in
  order."
  ([fsm signal] (candidates fsm signal (:state fsm)))
  ([fsm signal leaf]
   (let [match? (-> fsm :match? (or default-match?))]
     (->> (path fsm leaf)
          (rseq)
          (mapcat (fn [source]
                    (keep-indexed (fn [i transition]
                                    (let [on (:on transition)]
                                      (when (or (= on :tilakone.core/_)
                                                (match? signal on))
                                        {:leaf leaf, :source source, :index i, :transition transition})))
                                  (:transitions (state fsm source)))))
          (seq)))))

(defn all-candidates
  "The candidates (see `candidates`) of all innermost active states, in
  document order, each transition once."
  [fsm signal]
  (let [active (active-states fsm)]
    (->> (leaves fsm active)
         (mapcat #(candidates (assoc fsm :state % :active active) signal %))
         (reduce (fn [[seen acc] {:keys [source index] :as candidate}]
                   (if (contains? seen [source index])
                     [seen acc]
                     [(conj seen [source index]) (conj acc candidate)]))
                 [#{} []])
         (second)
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
                     :transitions (mapv #(select-keys % [:allow? :transition :rejected-by-guards])
                                        transition-checks)}))))

(defn- conflicting?
  "`true` if the two selected transitions leave some state both, or are the
  same transition."
  [a b]
  (or (and (= (:source a) (:source b)) (= (:index a) (:index b)))
      (boolean (seq (set/intersection (set (:exit (:plan a))) (set (:exit (:plan b))))))))

(defn- remove-conflicts
  "Of the selected transitions that leave the same states, keeps the earlier
  one, unless the later one's source is a substate of the earlier ones'
  sources: a substate's transition takes precedence over its parent's."
  [fsm selected]
  (reduce (fn [chosen candidate]
            (let [conflicts (filter #(conflicting? % candidate) chosen)]
              (cond
                (empty? conflicts)
                (conj chosen candidate)

                (every? #(and (not= (:source %) (:source candidate))
                              (descendant? fsm (:source candidate) (:source %)))
                        conflicts)
                (conj (into [] (remove (set conflicts)) chosen) candidate)

                :else chosen)))
          []
          selected))

(defn select-transitions
  "The transitions to take for the signal, as candidates (see `candidates`)
  with their `:plan` (see `transition-plan`). From each innermost active state,
  in document order, the first candidate whose guards allow it: so a substate
  can handle a signal differently, and a signal its transitions don't handle,
  or whose guards reject it, goes to the parent. In a parallel state, each
  region can take its own transition. Of transitions that would leave the same
  states, the earlier one is taken, or the one of the substate.

  Returns `{:selected [...]}`, or `{:missing? true}` if no transition matches
  the signal, or `{:rejected [...]}` with the rejected candidates if the guards
  reject every one."
  [fsm signal]
  (let [active   (active-states fsm)
        per-leaf (for [leaf (leaves fsm active)
                       :let [ctx (assoc fsm :state leaf :active active)]]
                   [ctx (candidates ctx signal leaf)])]
    (if (every? (comp empty? second) per-leaf)
      {:missing? true}
      (let [; Stops at the first allowed transition of each leaf, so the
            ; guards of the later transitions are not run:
            results  (vec (for [[ctx leaf-candidates] per-leaf
                                :when (seq leaf-candidates)]
                            (reduce (fn [rejected candidate]
                                      (let [check (check-transition ctx signal candidate)]
                                        (if (:allow? check)
                                          (reduced (assoc check :plan (transition-plan ctx (:source check) (:transition check))))
                                          (conj rejected check))))
                                    []
                                    leaf-candidates)))
            selected (filter map? results)]
        (if (seq selected)
          {:selected (mapv #(dissoc % :allow?) (remove-conflicts fsm selected))}
          {:rejected (vec (mapcat identity results))})))))

(defn select-transitions!
  "The `:selected` transitions of `select-transitions`. Throws if no
  transition matches the signal, or the guards reject every one."
  [fsm signal]
  (let [{:keys [selected missing? rejected]} (select-transitions fsm signal)]
    (cond
      missing? (missing-transition! fsm signal)
      rejected (none-allowed! fsm signal rejected)
      :else selected)))

(defn get-transition [fsm signal]
  (:transition (first (select-transitions! fsm signal))))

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

(defn take-transitions
  "Takes the selected transitions (see `select-transitions`) one by one, and
  returns `{:value <the new value>, :active <the new active states>}`. With
  `actions? false`, runs no actions, e.g. to find out where the transitions
  lead."
  [fsm signal selected actions?]
  (reduce (fn [{:keys [value active]} {:keys [leaf source transition]}]
            (let [ctx (assoc fsm :state leaf :active active :value value)]
              {:value  (if actions? (apply-actions ctx signal source transition) value)
               :active (:active (transition-plan ctx source transition))}))
          {:value  (:value fsm)
           :active (active-states fsm)}
          selected))
