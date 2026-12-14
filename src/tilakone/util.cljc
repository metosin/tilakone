(ns tilakone.util
  "Internal: the implementation of `tilakone.core`. No compatibility promise:
  these functions can change or go away in any release. Use `tilakone.core`."
  (:require [clojure.set :as set]
            [tilakone.validation :as v]))

;;
;; Generic utils:
;;

(defn find-first [pred? coll]
  (some (fn [v]
          (when (pred? v)
            v))
        coll))

;;
;; State:
;;

;;
;; Compilation:
;;
;; The compiled data is kept in the machine's metadata, so a compiled machine is
;; still the same plain map: it prints, compares and stores like the uncompiled
;; one, and `assoc` (e.g. a new :state or :value) keeps it compiled. Changing
;; the keys the compiled data is built from makes it stale.
;;

(def ^:private source-keys
  "The keys of the machine the compiled data is built from, or that it's
  checked with: the states, the machine's `:initial`, its `:validation` and the
  schemas it checks, and how the state is read and written. `:states` first."
  (into [:states :initial :validation] (concat v/schema-keys [:state-path :get-state :set-state])))

(defn- compiled
  "The compiled data of the machine, if it's compiled from its current
  `source-keys`."
  [machine]
  (let [c      (-> machine meta ::compiled)
        source (:source c)]
    (when (and c
               (identical? (:states source) (:states machine))
               ; The others are small, and may be given again in each call's options:
               (every? (fn [k]
                         (let [a (get source k), b (get machine k)]
                           (or (identical? a b) (= a b))))
                       (rest source-keys)))
      c)))

(defn compiled? [machine]
  (some? (compiled machine)))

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

(defn- paths
  "The path of each state: the names of its ancestors and the state, from the
  top."
  [{:keys [index parent]}]
  (into {}
        (for [state-name (keys index)]
          [state-name (loop [path (list state-name)]
                        (if-let [p (get parent (first path))]
                          (recur (conj path p))
                          (vec path)))])))

(declare all-states)

(defn- build [machine extra]
  (let [index (state-index (:states machine))]
    (vary-meta machine assoc ::compiled (merge extra
                                               {:source     (select-keys machine source-keys)
                                                :paths      (paths index)
                                            ; Whether a signal can be followed by eventless steps:
                                                :eventless? (boolean (some #(and (map? %) (or (seq (:always %)) (seq (:done %))))
                                                                           (all-states (:states machine))))}
                                               index))))

(defn compile-machine
  "Returns the machine with its compiled data in the metadata. Without `extra`,
  returns the machine as is if it's already compiled. With `extra` data, e.g.
  the runtime `:checks` of its `:validation`, always compiles it again. The
  metadata is only a cache: everything it's built from is in the machine, so
  a machine that lost it, e.g. after `into {}`, is compiled again the same."
  ([machine] (if (compiled? machine) machine (build machine nil)))
  ([machine extra] (build machine extra)))

(defn checks
  "The runtime checks of a compiled machine, see `tilakone.validation/Checks`."
  [machine]
  (:checks (compiled machine)))

(defn- data
  "The compiled data: cached in the internal context (see `with-data`), or
  from the machine's metadata, compiling it if needed."
  [machine]
  (or (::data machine) (-> machine (compile-machine) (compiled))))

(defn with-data
  "The machine with its compiled data cached in it, for the internal context of
  a signal, so that looking up states doesn't check each time that the compiled
  data is current. Not for the machine given to callbacks, see
  `callback-context`."
  [machine]
  (assoc machine ::data (data machine)))

(defn state
  "The state with the given name. Uses the compiled index; an uncompiled machine
  is compiled for this lookup, which costs about the same as a linear search."
  [machine state-name]
  (-> machine (data) :index (get state-name)))

(defn eventless?
  "`true` if the machine has eventless transitions (`:always` or `:done`), so a
  step can be followed by more."
  [machine]
  (-> machine (data) :eventless?))

(defn current-state [machine]
  (state machine (-> machine :state)))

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

(defn final?
  "`true` if the state is a final state (`:type :final`)."
  [state]
  (= :final (:type state)))

(defn all-states
  "The states and their substates, depth first."
  [states]
  (when (sequential? states)
    (mapcat (fn [state]
              (cons state (when (map? state) (all-states (:states state)))))
            states)))

(defn parent
  "The name of the state's parent state, or `nil` for a top-level state."
  [machine state-name]
  (-> machine (data) :parent (get state-name)))

(defn path
  "The names of the state's ancestors and the state, from the top, or `nil` if
  there's no such state."
  [machine state-name]
  (-> machine (data) :paths (get state-name)))

(defn in-order
  "The state names in document order: depth first, parents before their
  substates."
  [machine state-names]
  (let [order (-> machine (data) :order)]
    (vec (sort-by #(get order %) state-names))))

(defn- descendant?
  "`true` if the state is below the ancestor. Every state is below `nil`, the
  top."
  [machine state-name ancestor]
  (or (nil? ancestor)
      (boolean (some #{ancestor} (pop (path machine state-name))))))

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
  [machine state-name]
  (let [s (state machine state-name)]
    (cond
      (parallel? s) (vec (mapcat (fn [region]
                                   (cons (:name region) (entry-states machine (:name region))))
                                 (:states s)))
      (compound? s) (let [child (initial-substate s)]
                      (vec (cons child (entry-states machine child))))
      :else [])))

(defn active-states
  "The names of the active states of the internal context, a set: `:active`,
  or the current state `:state` and its ancestors."
  [machine]
  (or (:active machine) (set (path machine (:state machine)))))

(defn leaves
  "The innermost of the active states, in document order."
  [machine active]
  (if (= 1 (count active))
    ; Without substates:
    (vec active)
    (in-order machine (remove #(compound? (state machine %)) active))))

(defn- below
  "The names in the path after `state-name`, or the whole path if `state-name`
  is `nil`."
  [path state-name]
  (if (nil? state-name)
    path
    (vec (rest (drop-while #(not= state-name %) path)))))

(defn- in-or-below?
  "`true` if the state is the ancestor or below it."
  [machine state-name ancestor]
  (or (= state-name ancestor) (descendant? machine state-name ancestor)))

(defn- narrow
  "Narrows a parallel domain to its region that contains the target, so that
  a transition within one region doesn't leave or reset the other regions."
  [machine domain target]
  (loop [domain domain]
    (let [s (state machine domain)]
      (if-let [region (when (parallel? s)
                        (some #(when (in-or-below? machine target (:name %)) (:name %)) (:states s)))]
        (recur region)
        domain))))

(defn- transition-domain
  "The state whose active substates a transition from `source` to `target`
  leaves, and below which it enters states; `nil` for the top. The domain
  itself isn't left, and it's narrowed to a parallel region, so a transition
  within a region doesn't leave the other regions:

  - A target in the source, or the source itself: the source, narrowed to the
    parallel region of the target.
  - Otherwise, the nearest ancestor of the target that contains the source,
    narrowed the same way. So a transition to an ancestor of the source
    leaves and enters the ancestor, but a transition to a region it's in only
    starts the region's substates over, as a transition to the source itself
    does.
  - But a transition between the regions of a parallel state leaves the whole
    parallel state: the domain is the nearest state around it that isn't
    parallel."
  [machine source target]
  (if (in-or-below? machine target source)
    (narrow machine source target)
    (let [lca (some #(when (descendant? machine source %) %) (rseq (pop (path machine target))))]
      (cond
        (nil? lca)
        nil

        (and (parallel? (state machine lca))
             (not-any? #(and (in-or-below? machine source (:name %)) (in-or-below? machine target (:name %)))
                       (:states (state machine lca))))
        (loop [p (parent machine lca)]
          (if (and (some? p) (parallel? (state machine p)))
            (recur (parent machine p))
            p))

        :else
        (narrow machine lca target)))))

(defn entered-states
  "The names of the states entered when entering the target from below the
  `domain` state (`nil` for the top), outermost first: the states on the path
  from the domain to the target, the target's substates down to states without
  substates (see `entry-states`), and the other regions of the parallel states
  on the way, with their substates."
  [machine domain target]
  (let [path-below (below (path machine target) domain)
        on-path?   (set path-below)
        more       (concat (entry-states machine target)
                           (mapcat (fn [state-name]
                                     (let [s (state machine state-name)]
                                       (when (and (not= state-name target) (parallel? s))
                                         (->> (:states s)
                                              (map :name)
                                              (remove on-path?)
                                              (mapcat #(cons % (entry-states machine %)))))))
                                   path-below))]
    (in-order machine (distinct (concat path-below more)))))

(defn transition-plan
  "What taking the transition of the `source` state does, when the transition
  was found from the innermost state `(:state machine)`, and the active states
  are `(active-states machine)`:

  - `:stay`: the states that stay, when the transition has no `:to`, or its
    `:to` is the innermost state: the source and its active substates, in all
    regions, innermost and last first.
  - `:exit`: the states left, innermost first.
  - `:enter`: the states entered, outermost first, down to states without
    substates: a state with substates enters its `:initial` substate, and a
    parallel state all its substates.
  - `:active`: the active states after.
  - `:to`: the target state, or the innermost state when staying.

  The active states below the transition's domain are left, and states below
  it entered, see `transition-domain`. So a transition to a substate of the
  source doesn't leave the source, a transition to the source itself resets
  its substates, and a transition to an ancestor of the source leaves and
  enters the ancestor, unless the ancestor is a region of a parallel state:
  then it only resets the region's substates."
  [machine source transition]
  (let [current (:state machine)
        active  (active-states machine)
        target  (:to transition)]
    (cond
      (or (nil? target) (= target current source))
      {:stay   (if (= active #{current})
                 [current]
                 ; The source and its active substates, in all regions:
                 (vec (rseq (in-order machine (filter #(or (= source %) (descendant? machine % source)) active)))))
       :exit   []
       :enter  []
       :active active
       :to     current}

      ; The fast path, e.g. for all transitions of a machine without substates:
      ; between two top-level states without substates.
      (and (= active #{current})
           (nil? (parent machine target))
           (not (compound? (state machine target))))
      {:stay   []
       :exit   [current]
       :enter  [target]
       :active #{target}
       :to     target}

      :else
      (let [domain (transition-domain machine source target)
            enter  (entered-states machine domain target)
            exit   (vec (rseq (in-order machine (filter #(descendant? machine % domain) active))))]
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
  ([fn-type machine transition] (get-transition-fns fn-type machine (:state machine) transition))
  ([fn-type machine source transition] (get-transition-fns fn-type machine source transition (transition-plan machine source transition)))
  ([fn-type machine _source transition {:keys [stay exit enter]}]
   (let [fns-of (fn [k state-names]
                  (mapcat #(-> machine (state %) k fn-type) state-names))]
     (concat (fns-of :leave exit)
             (-> transition fn-type)
             (fns-of :enter enter)
             (fns-of :stay stay)))))

(def ^:private get-transition-guards (partial get-transition-fns :guards))

;;
;; Callbacks:
;;

(defn- callback-context
  "The context given to the `guard?` and `action!` callbacks: a map of the
  call, with the machine under `:machine`, so the machine's own keys never
  collide with the context's. The value is given to them as a separate
  argument. They get the `:signal`, the `:transition` being taken, and its
  target state as `:to-state` (the current state when the transition stays
  in it). `:state` is the name of the current state. With substates, `:state`
  is the innermost state the transition was found from, `:source` the state
  whose transition it is, and `:active` the set of active states. A dry run
  has `:dry-run? true`. The callback gets the `:guard` or `:action` too."
  ([machine signal transition] (callback-context machine signal (:state machine) transition))
  ([machine signal source transition] (callback-context machine signal source transition (transition-plan machine source transition)))
  ([machine signal source transition plan]
   (cond-> {:machine    (dissoc machine :value :state :active :dry-run? ::data)
            :signal     signal
            :state      (:state machine)
            :source     source
            :active     (active-states machine)
            :transition transition
            :to-state   (:to plan)}
     (:dry-run? machine) (assoc :dry-run? true))))

;;
;; Guards:
;;

(defn- missing-fn! [type fn-key data-key data machine]
  (throw (ex-info (str (name data-key) " " (pr-str data) " in state [" (pr-str (-> machine :state)) "],"
                       " but the state machine has no " fn-key " function")
                  {:type    type
                   :state   (-> machine :state)
                   :signal  (-> machine :signal)
                   data-key data})))

(defn- run-guard
  "Runs the guard. An exception from the `:guard?` function propagates to the
  caller: a guard that fails (e.g. its database is down) is an error, not a
  rejected transition."
  [ctx value guard]
  (let [guard?   (or (-> ctx :machine :guard?)
                     (missing-fn! :tilakone.core/missing-guard-fn :guard? :guard guard ctx))
        response (guard? (assoc ctx :guard guard) value)]
    {:allow? (if response true false)
     :guard  guard
     :result response}))

(defn apply-guards
  "Runs all the guards of taking the transition of the `source` state (default
  the current state), and returns their results."
  ([machine signal transition] (apply-guards machine signal (:state machine) transition))
  ([machine signal source transition]
   (let [value (-> machine :value)
         plan  (transition-plan machine source transition)
         cb    (callback-context machine signal source transition plan)]
     (->> (get-transition-guards machine source transition plan)
          (map #(run-guard cb value %))
          (doall)
          (seq)))))

;;
;; Transitions:
;;

(defn- default-match? [signal on]
  (= signal on))

(defn candidates
  "The transitions that match the signal, found from the innermost state
  `leaf` (default the current state `(:state machine)`), as `{:leaf <leaf>,
  :source <state name>, :index <index in its :transitions>, :transition
  <transition>}`: the leaf's first, then its parent's, up to the top, each in
  order."
  ([machine signal] (candidates machine signal (:state machine)))
  ([machine signal leaf]
   (let [match? (-> machine :match? (or default-match?))]
     (->> (path machine leaf)
          (rseq)
          (mapcat (fn [source]
                    (keep-indexed (fn [i transition]
                                    (let [on (:on transition)]
                                      (when (or (= on :tilakone.core/_)
                                                (match? signal on))
                                        {:leaf leaf, :source source, :index i, :transition transition})))
                                  (:transitions (state machine source)))))
          (seq)))))

(defn done?
  "`true` if the state is done with the active states: a state with
  substates whose active substate is a final state, or a parallel state
  whose regions are all done."
  [machine active state-name]
  (let [s (state machine state-name)]
    (cond
      (parallel? s) (every? #(done? machine active (:name %)) (:states s))
      (compound? s) (boolean (some #(and (final? %) (contains? active (:name %))) (:states s)))
      :else false)))

(defn always-candidates
  "The `:always` transitions found from the innermost state `leaf`, like
  `candidates`: the leaf's first, then its parent's, up to the top, each in
  order. Their `:index` is `[:always <index>]`."
  [machine leaf]
  (->> (path machine leaf)
       (rseq)
       (mapcat (fn [source]
                 (map-indexed (fn [i transition]
                                {:leaf leaf, :source source, :index [:always i], :transition transition})
                              (:always (state machine source)))))
       (seq)))

(defn done-candidates
  "The `:done` transitions of the states in `done-states` found from the
  innermost state `leaf`, like `always-candidates`. Their `:index` is
  `[:done <index>]`."
  [machine leaf done-states]
  (->> (path machine leaf)
       (rseq)
       (filter done-states)
       (mapcat (fn [source]
                 (map-indexed (fn [i transition]
                                {:leaf leaf, :source source, :index [:done i], :transition transition})
                              (:done (state machine source)))))
       (seq)))

(defn newly-done
  "The states with `:done` transitions that became done (see `done?`) in a
  step that entered the states `entered` and left the active states `active`:
  it entered the final state, or the last region's, that makes them done.
  Their `:done` transitions are checked once, as in SCXML a done event is
  raised once when the state becomes done."
  [machine active entered]
  (let [entered-below (set (mapcat #(path machine %) entered))]
    (set (filter #(and (seq (:done (state machine %)))
                       (contains? entered-below %)
                       (done? machine active %))
                 active))))

(defn all-candidates
  "The candidates (see `candidates`) of all innermost active states, in
  document order, each transition once."
  [machine signal]
  (let [active (active-states machine)]
    (->> (leaves machine active)
         (mapcat #(candidates (assoc machine :state % :active active) signal %))
         (reduce (fn [[seen acc] {:keys [source index] :as candidate}]
                   (if (contains? seen [source index])
                     [seen acc]
                     [(conj seen [source index]) (conj acc candidate)]))
                 [#{} []])
         (second)
         (seq))))

(defn get-transitions [machine signal]
  (seq (map :transition (candidates machine signal))))

(defn check-transition
  "Runs the guards of the candidate's transition until one rejects it, or with
  `all-guards?`, all of them. Returns the candidate with `:allow?` and its
  `:plan`, plus `:rejected-by-guards` (the results of the guards that rejected
  the transition) if it was not allowed. With a `nil` `:source`, and no
  current `:state` or `:active` states, it's a start: the transition enters
  its target from outside the machine."
  [machine signal {:keys [source transition] :as candidate} all-guards?]
  (let [value    (-> machine :value)
        plan     (transition-plan machine source transition)
        cb       (callback-context machine signal source transition plan)
        guards   (get-transition-guards machine source transition plan)
        rejected (if all-guards?
                   (into [] (comp (map #(run-guard cb value %)) (remove :allow?)) guards)
                   (some (fn [guard]
                           (let [result (run-guard cb value guard)]
                             (when-not (:allow? result)
                               [result])))
                         guards))]
    (cond-> (assoc candidate :allow? (empty? rejected), :plan plan)
      (seq rejected) (assoc :rejected-by-guards rejected))))

(defn- error-states
  "The innermost active states, and how to show them in an error message:
  one state as itself, several as a vector."
  [machine]
  (let [states (leaves machine (active-states machine))]
    [states (if (= 1 (count states))
              (str (first states))
              (pr-str states))]))

(defn- missing-transition [machine signal]
  (let [[states label] (error-states machine)]
    {:message (str "missing transition from state [" label "] with signal [" (pr-str signal) "]")
     :data    {:type   :tilakone.core/missing-transition
               ; The first innermost state, and all of them:
               :state  (first states)
               :states states
               :signal signal}}))

(defn- none-allowed [machine signal transition-checks]
  (let [[states label] (error-states machine)]
    {:message (str "transition from state [" label "] with signal [" (pr-str signal) "] forbidden by guard(s)")
     :data    {:type        :tilakone.core/rejected-by-guard
               ; The first innermost state, and all of them:
               :state       (first states)
               :states      states
               :signal      signal
               ; Every candidate transition, with the guards that rejected it:
               :transitions (mapv #(select-keys % [:allow? :transition :rejected-by-guards])
                                  transition-checks)}}))

(defn selection-error
  "The error of a `select-transitions` result without selected transitions,
  as `{:message <message>, :data <ex-data>}`, or `nil` if it has some."
  [machine signal {:keys [missing? rejected]}]
  (cond
    missing? (missing-transition machine signal)
    rejected (none-allowed machine signal rejected)))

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
  [machine selected]
  (reduce (fn [chosen candidate]
            (let [conflicts (filter #(conflicting? % candidate) chosen)]
              (cond
                (empty? conflicts)
                (conj chosen candidate)

                (every? #(and (not= (:source %) (:source candidate))
                              (descendant? machine (:source candidate) (:source %)))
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
  states, the earlier one is taken, or the one of the substate. A transition
  found from several innermost states, e.g. a parallel state's, has its guards
  checked once, from the first innermost state that finds it.

  Returns `{:selected [...]}`, or `{:missing? true}` if no transition matches
  the signal, or `{:rejected [...]}` with the rejected candidates if the guards
  reject every one. With `all-guards?`, a rejected candidate's guards all run,
  and `:rejected-by-guards` has every one that rejected it. `candidates-of`,
  `(fn [machine leaf] candidates)`, finds the candidates, default `candidates`
  of the signal, see `select-always`."
  ([machine signal] (select-transitions machine signal false))
  ([machine signal all-guards?] (select-transitions machine signal all-guards? #(candidates %1 signal %2)))
  ([machine signal all-guards? candidates-of]
   (let [active   (active-states machine)
         per-leaf (for [leaf (leaves machine active)
                        :let [ctx (assoc machine :state leaf :active active)]]
                    [ctx (candidates-of ctx leaf)])]
     (if (every? (comp empty? second) per-leaf)
       {:missing? true}
       (let [; For each leaf, the first allowed candidate. Stops there, so the
            ; guards of the later candidates are not run. A transition found
            ; from several leaves, e.g. a parallel state's, is checked once,
            ; from the first leaf that finds it:
             {:keys [selected rejected]}
             (reduce (fn [acc [ctx leaf-candidates]]
                       (loop [acc acc, [candidate & more :as cs] leaf-candidates]
                         (if (empty? cs)
                           acc
                           (let [k      [(:source candidate) (:index candidate)]
                                 cached (get-in acc [:checks k])
                                 check  (or cached (check-transition ctx signal candidate all-guards?))
                                 acc    (cond-> (assoc-in acc [:checks k] check)
                                          (and (not cached) (not (:allow? check))) (update :rejected conj check))]
                             (if (:allow? check)
                               (cond-> acc (not cached) (update :selected conj check))
                               (recur acc more))))))
                     {:checks {}, :selected [], :rejected []}
                     per-leaf)]
         (if (seq selected)
           {:selected (mapv #(dissoc % :allow?) (remove-conflicts machine selected))}
           {:rejected rejected}))))))

(defn select-always
  "The `:always` transitions to take now, selected like the transitions of a
  signal (see `select-transitions`), or `nil` if none is allowed. The guards
  and actions get the `signal` that started the step."
  [machine signal]
  (:selected (select-transitions machine signal false always-candidates)))

(defn select-done
  "The `:done` transitions of the states in `done-states` to take now, like
  `select-always`."
  [machine signal done-states]
  (:selected (select-transitions machine signal false #(done-candidates %1 %2 done-states))))

(defn select-transitions!
  "The `:selected` transitions of `select-transitions`. Throws if no
  transition matches the signal, or the guards reject every one."
  [machine signal]
  (let [result (select-transitions machine signal)]
    (if-let [{:keys [message data]} (selection-error machine signal result)]
      (throw (ex-info message data))
      (:selected result))))

(defn get-transition [machine signal]
  (:transition (first (select-transitions! machine signal))))

;;
;; Actions:
;;

;; The actions of the transitions taken for a signal run in three batches, as
;; in XState and SCXML: the `:leave` actions of all the states left, innermost
;; and last first; then each transition's own actions, and the `:stay` actions
;; of the states it stays in (and no other transition leaves); then the `:enter`
;; actions of all the states entered, outermost and first first. Each action is
;; called with the transition it belongs to.

(declare batch-actions*)

(defn- invalid-action-result! [ctx action]
  (throw (ex-info (str "action " (pr-str action) " in state [" (pr-str (:state ctx)) "] returned nil:"
                       " an action returns the new value, e.g. (do (send-email!) value) after a side effect")
                  {:type       :tilakone.core/invalid-action-result
                   :action     action
                   :state      (:state ctx)
                   :signal     (:signal ctx)
                   :transition (:transition ctx)})))

(defn- run-actions
  "Calls `action!` with each `[ctx action]` in turn, the callback context and
  the action, and returns the new value. An action that turns a value into
  `nil` throws: it lost the value, e.g. by returning the result of a side
  effect."
  [action! value ctx-actions]
  (reduce (fn [value [ctx action]]
            (when-not action!
              (missing-fn! :tilakone.core/missing-action-fn :action! :action action ctx))
            (let [new-value (action! (assoc ctx :action action) value)]
              (when (and (nil? new-value) (some? value))
                (invalid-action-result! ctx action))
              new-value))
          value
          ctx-actions))

(defn- state-actions
  "`[machine action]` for the `k` actions (`:leave`, `:enter`) of each state,
  with the states as `[machine state-name]`."
  [machine k machine-states]
  (for [[ctx state-name] machine-states
        action (-> machine (state state-name) k :actions)]
    [ctx action]))

(defn- batch-actions
  "The `[machine action]` of taking the selected transitions, in order."
  [machine signal selected]
  (if (= 1 (count selected))
    ; One transition: its plan has the states in order already.
    (let [{:keys [leaf source transition plan]} (first selected)
          ctx                                    (callback-context (assoc machine :state leaf) signal source transition plan)]
      (map (fn [action] [ctx action])
           (get-transition-fns :actions machine source transition plan)))
    (batch-actions* machine signal selected)))

(defn- batch-actions*
  [machine signal selected]
  (let [steps  (for [{:keys [leaf source transition plan]} selected]
                 {:ctx  (callback-context (assoc machine :state leaf) signal source transition plan)
                  :plan plan})
        left   (set (mapcat (comp :exit :plan) steps))
        order  (-> machine (data) :order)
        by     (fn [k] (for [{:keys [ctx plan]} steps, state-name (get plan k)] [ctx state-name]))]
    (concat
     (state-actions machine :leave (sort-by (comp - order second) (by :exit)))
     (for [{:keys [ctx plan]} steps
           action (concat (-> ctx :transition :actions)
                          (->> (:stay plan)
                               (remove left)
                               (mapcat #(-> machine (state %) :stay :actions))))]
       [ctx action])
     (state-actions machine :enter (->> (by :enter)
                                        (sort-by (comp order second))
                                        (reduce (fn [[seen acc] [_ state-name :as x]]
                                                  (if (seen state-name)
                                                    [seen acc]
                                                    [(conj seen state-name) (conj acc x)]))
                                                [#{} []])
                                        (second))))))

(defn apply-actions
  "Runs the actions of taking the transition of the `source` state (default the
  current state) and returns the new value."
  ([machine signal transition] (apply-actions machine signal (:state machine) transition))
  ([machine signal source transition]
   (run-actions (:action! machine)
                (:value machine)
                (batch-actions machine signal [{:leaf       (:state machine)
                                                :source     source
                                                :transition transition
                                                :plan       (transition-plan machine source transition)}]))))

(defn take-transitions
  "Takes the selected transitions (see `select-transitions`), and returns
  `{:value <the new value>, :active <the new active states>}`. The selected
  transitions don't leave the same states, so the states they leave and enter
  are combined. With `actions? false`, runs no actions, e.g. to find out where
  the transitions lead."
  [machine signal selected actions?]
  (let [active (active-states machine)]
    {:value  (if actions?
               (run-actions (:action! machine) (:value machine) (batch-actions machine signal selected))
               (:value machine))
     :active (-> (apply disj active (mapcat (comp :exit :plan) selected))
                 (into (mapcat (comp :enter :plan) selected)))}))
