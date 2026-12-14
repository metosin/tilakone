(ns tilakone.core
  (:refer-clojure :exclude [compile])
  (:require [tilakone.util :as u]
            [tilakone.validation :as v]))

(def _
  "Special value to denote that the transition matches any signal"
  ::_)

;;
;; The state machine is the definition: `:states`, the functions and options.
;; The value is your own data, e.g. an entity from a database, and holds the
;; current state, by default under `:state`:
;;
;;   (tk/apply-signal machine {:state :draft, :title "Report"} :submit)
;;   ;=> {:state :submitted, :title "Report"}
;;

(defn explain
  "Checks the machine, and returns a seq of errors, or `nil` if it's valid. Each
  error is a map with `:type`, `:message` and data about where the error is.
  Checks the keys and that the parts fit together:

  - the machine, its states, transitions and `:enter`, `:leave` and `:stay`
    have only the keys tilakone uses (`:tilakone.core/unknown-key`, with the
    `:keys` and the `:known` ones, see `tilakone.validation/known-keys`), so a
    misspelled key isn't silently ignored: your own keys must be namespaced,
    e.g. `:ui/color`
  - `:transitions`, `:always`, `:done`, `:guards` and `:actions` are vectors,
    and transitions and `:enter`, `:leave` and `:stay` are maps
    (`:tilakone.core/invalid-shape`)
  - every transition in `:transitions` has an `:on`
    (`:tilakone.core/missing-key`)
  - `:states` is a vector of maps, each with a `:name`
  - no two states have the same name (`:tilakone.core/duplicate-state`)
  - every transition's `:to` is a defined state (`:tilakone.core/unknown-target-state`)
  - every eventless transition (`:always`, `:done`) has a `:to`
    (`:tilakone.core/eventless-without-target`), and an `:always` one to its
    own state has guards, as it would loop (`:tilakone.core/eventless-loop`)
  - a final state (`:type :final`) has no substates or transitions
    (`:tilakone.core/invalid-final-state`), and only a state with substates
    has `:done` transitions (`:tilakone.core/done-without-substates`)
  - the machine has no `:state` or `:value`: the current state is in your own
    data now (`:tilakone.core/instance-in-machine`)

  Only the data is checked, so a definition without the `:guard?` and `:action!`
  functions (e.g. loaded from a database, before attaching them) can be checked.
  Running a guard without `:guard?` or an action without `:action!` throws
  `:tilakone.core/missing-guard-fn` / `:tilakone.core/missing-action-fn`, an
  action that returns `nil` for a value that isn't `nil` throws
  `:tilakone.core/invalid-action-result`, and a value whose current state
  isn't defined throws `:tilakone.core/unknown-state`.

  Takes the options of `compile`. With `:validation`, e.g. from
  `tilakone.malli/create` or `tilakone.schema/create` to also check the types
  of the values and your own data, its errors are returned first, with the
  unknown keys, which the schemas don't report, and without the other checks
  above."
  ([machine] (explain machine nil))
  ([machine options]
   (v/explain machine options)))

(defn validate
  "Returns `true` if the machine is valid, see `explain`. Takes the options of
  `compile`. Uses the fast validator of the `:validation` option, not its
  explainer."
  ([machine] (validate machine nil))
  ([machine options]
   (v/valid? machine options)))

(defn compile
  "Compiles the machine for repeated use and returns it. The result is the same
  map, so it prints, compares and stores like the uncompiled machine. The
  compiled data (e.g. an index of the states by name) is attached to it
  internally (currently as metadata); don't rely on how.

  All functions accept both compiled and uncompiled machines, and compile an
  uncompiled machine on each call. Compile once if you apply many signals or run
  many queries on the same machine, e.g. when loading it.

  Compiling checks the machine (see `explain`) and throws an `ex-info` with
  `:type` `:tilakone.core/invalid-machine` and the `:errors` if it's invalid. As
  uncompiled machines are compiled on each call, they are also checked on each
  call.

  Options, added to the machine:

  - `:guard?`, `:action!`, `:match?`: the functions. Useful when the definition
    is data, e.g. from a database.
  - `:state-path`: where the current state is in your value, a key (`:status`)
    or a path (`[:workflow :state]`). Default `:state`.
  - `:get-state`, `:set-state`: functions `(fn [machine value] state)` and
    `(fn [machine value state] value)`, for anything a path can't express, e.g.
    storing the state as its innermost states with `state->leaves` and
    `leaves->state`, which take the `machine`. They take precedence over
    `:state-path`. A `:set-state` that returns `nil` throws
    `:tilakone.core/invalid-set-state-result`.
  - `:unhandled`: what to do with a signal that has no allowed transition: no
    transition matches it, or the guards reject them. `:throw` (the default)
    throws, see `transition`. `:ignore` leaves the value as it is:
    `apply-signal` returns it unchanged and `transition` returns `nil`. E.g. in
    a UI, where a double click or a late response is not an error.
  - `:validation`: checks the machine, and the signals and values at runtime,
    e.g. `(tilakone.malli/create {:schema ...})` or
    `(tilakone.schema/create ...)`, or any `tilakone.validation/Validation`. Its
    errors are reported first, without the checks of `explain`. Its fast
    validator is used, and its explainer only if the machine is invalid. A
    plain function of the machine that returns a seq of errors (maps with
    `:type` and `:message`) or `nil` works too. Like the functions, it's in
    the machine, so the machine keeps its checks when the compiled data is
    lost, e.g. after `into {}`, and is compiled again with them.

    With `tilakone.malli/create` or `tilakone.schema/create`, the compiled
    machine also checks at runtime that signals match the machine's
    `:signal-schema`, and that the new value of `apply-signal` matches its new
    state's value schema (`:value-schema`), see `transition`.

  The options are added first, so `:validation` sees them. A machine that is
  already compiled is returned as is, with the options added, unless they
  change what it was compiled from: its `:states`, `:validation`, schemas, or
  how the state is read and written (`:state-path`, `:get-state`,
  `:set-state`). Then it's checked and compiled again. A variant built from a
  compiled machine keeps its `:validation`, as it's a key of the machine.

  An option with a `nil` value isn't given. `explain` and `validate` take the
  same options as an optional last argument.

  The functions that apply signals (`transition`, `apply-signal`,
  `apply-guards`, `transfers-to`, `explain-signal`, `allowed-signals`) take
  only the runtime options, which don't change what the machine is compiled
  from: `:guard?`, `:action!`, `:match?` and `:unhandled`. They never compile a
  compiled machine again, so options built for each call, e.g.
  `(tilakone.registry/runtime-options registry)`, cost nothing. They throw
  `:tilakone.core/compile-only-option` for `:validation`, `:state-path`,
  `:get-state` and `:set-state`: compile the machine with them once, or put
  them in the machine."
  ([machine] (compile machine nil))
  ([machine options]
   (let [machine (v/with-options machine options)]
     (if (u/compiled? machine)
       machine
       (do (when-not (validate machine)
             (v/throw-invalid! (or (explain machine)
                                   [{:type    ::invalid-machine
                                     :message "the :validation's validator rejected the state machine, but its explainer found no errors"}])))
           (u/compile-machine machine {:checks (some-> (:validation machine) (v/-checks machine))}))))))

(defn- check-runtime-options! [options]
  (when-let [ks (seq (filterv #(some? (get options %)) v/compile-only-keys))]
    (throw (ex-info (str "the options " (pr-str (vec ks)) " are only for tilakone.core/compile:"
                         " compile the state machine with them once, or put :state-path, :get-state and"
                         " :set-state in the state machine")
                    {:type ::compile-only-option
                     :keys (vec ks)}))))

(defn- prepare
  "The machine for the runtime functions: compiled, with the runtime options
  added. The runtime options don't change what the machine is compiled from, so
  a compiled machine isn't compiled again. Throws
  `:tilakone.core/compile-only-option` for the options that would, see
  `compile`."
  [machine options]
  (when options (check-runtime-options! options))
  (let [machine (v/with-options machine options)]
    (if (u/compiled? machine) machine (compile machine))))

;;
;; Reading and writing the current state in the value:
;;

(defn- state-path [machine]
  (let [p (:state-path machine :state)]
    (if (sequential? p) (vec p) [p])))

(defn current-state
  "The current state in the value, read with the machine's `:get-state` or
  `:state-path` (default `:state`): the name of a state, or with substates, a
  map from each state to its current substate, e.g.
  `{:awaiting-approval :pending}`. See `active-states`."
  [machine value]
  (if-let [get-state (:get-state machine)]
    (get-state machine value)
    (get-in value (state-path machine))))

(defn- set-state [machine value state]
  (if-let [set-state (:set-state machine)]
    (let [new-value (set-state machine value state)]
      (when (nil? new-value)
        (throw (ex-info (str ":set-state returned nil for state [" (pr-str state) "]:"
                             " it returns the value with the state stored in it")
                        {:type  ::invalid-set-state-result
                         :state state})))
      new-value)
    (assoc-in value (state-path machine) state)))

;;
;; Substates: a state can have its own states in `:states`, and an `:initial`
;; one (default the first). The current state is then a map from the state to
;; its current substate, e.g. `{:awaiting-approval :pending}`, or deeper
;; `{:awaiting-approval {:quorum :collecting}}`. A parallel state
;; (`:type :parallel`) is in all its substates, its regions, at once: its
;; current state is a map from each region to the region's current substate,
;; e.g. `{:fulfillment {:payment :paid, :shipping :packing}}`. A state without
;; substates is just its name, as without substates. Names are unique in the
;; whole machine.
;;

(defn- invalid-state! [reason]
  (throw (ex-info "invalid state" {::reason reason})))

(defn- state-name?
  "`true` if the value is a state's name, and not a map of substates."
  [machine x]
  (or (not (map? x)) (some? (u/state machine x))))

(defn- parse-state
  "The active states of the current state, a set. Throws an `ex-info` with the
  `::reason`, `::unknown-state` or `::compound-state`, if it's not valid."
  [machine state]
  (letfn [(active [x parent-name]
            ; x is the current state below the parent (nil for the top):
            (let [parent (some->> parent-name (u/state machine))]
              (cond
                (and parent (u/parallel? parent))
                (if (and (map? x)
                         (not (state-name? machine x))
                         (= (set (keys x)) (set (map :name (:states parent)))))
                  (into #{} (mapcat (fn [[k v]] (substate k v parent-name))) x)
                  (invalid-state! ::unknown-state))

                (state-name? machine x)
                (let [s (u/state machine x)]
                  (cond
                    (or (nil? s) (not= parent-name (u/parent machine x))) (invalid-state! ::unknown-state)
                    (u/compound? s) (invalid-state! ::compound-state)
                    :else #{x}))

                (= 1 (count x))
                (let [[k v] (first x)]
                  (substate k v parent-name))

                :else (invalid-state! ::unknown-state))))
          (substate [k v parent-name]
            ; k is a state with substates below the parent, v its current state:
            (let [s (u/state machine k)]
              (if (and s (= parent-name (u/parent machine k)) (u/compound? s))
                (conj (active v k) k)
                (invalid-state! ::unknown-state))))]
    (active state nil)))

(defn- resolve-state
  "The active states of the state, a set, or a keyword telling why it can't be
  resolved."
  [machine state]
  (try
    (parse-state machine state)
    (catch #?(:clj clojure.lang.ExceptionInfo :cljs :default) e
      (or (::reason (ex-data e)) (throw e)))))

(defn- active->state
  "The current state, from the set of active states."
  [machine active]
  (letfn [(current [states]
            (some #(when (contains? active (:name %)) (:name %)) states))
          (state-of [state-name]
            (let [s (u/state machine state-name)]
              (cond
                (u/parallel? s) {state-name (into {} (map (comp state-of :name)) (:states s))}
                (u/compound? s) {state-name (state-of (current (:states s)))}
                :else state-name)))]
    (state-of (current (:states machine)))))

(defn state->active
  "The names of the active states of the current state: the innermost ones and
  the states they're in, in document order (parents before their substates),
  e.g. `[:awaiting-approval :pending]` for `{:awaiting-approval :pending}`, or
  `nil` if the state isn't valid. See `active-states` for a value's."
  [machine state]
  (let [machine (compile machine)
        result  (resolve-state machine state)]
    (when (set? result) (u/in-order machine result))))

(defn active-states
  "The names of the value's active states: its current state and the states
  it's in, in document order (parents before their substates), e.g.
  `[:awaiting-approval :pending]`, or `nil` if the current state isn't valid in
  the machine."
  [machine value]
  (let [machine (compile machine)]
    (state->active machine (current-state machine value))))

(defn state-names
  "The names of all states, substates included, in document order (parents
  before their substates)."
  [machine]
  (mapv :name (u/all-states (:states (compile machine)))))

(defn leaf-names
  "The names of the innermost states, the ones without substates, in document
  order: the states `state->leaves` can return. E.g. to store the state as a
  flag per state, see `:get-state` and `:set-state`."
  [machine]
  (let [machine (compile machine)]
    (filterv #(not (u/compound? (u/state machine %))) (state-names machine))))

(defn in-state?
  "`true` if the value is in the state: its current state is the state, or a
  substate of it."
  [machine value state-name]
  (boolean (some #{state-name} (active-states machine value))))

(defn done?
  "`true` if the value is done: its current state is a top-level final state
  (`:type :final`). A final state has no transitions, so a signal to a done
  value throws `:tilakone.core/missing-transition`, or with `:unhandled
  :ignore`, leaves it as it is."
  [machine value]
  (let [machine (compile machine)]
    (u/final? (u/state machine (first (active-states machine value))))))

(defn state->leaves
  "The names of the innermost active states of the current state, as a set,
  e.g. `#{:paid :packing}` for `{:fulfillment {:payment :paid, :shipping
  :packing}}`, or `nil` if the state isn't valid. With `leaves->state`, for
  storing the current state another way, see `:get-state` and `:set-state`."
  [machine state]
  (let [machine (compile machine)
        result  (resolve-state machine state)]
    (when (set? result) (set (u/leaves machine result)))))

(defn leaves->state
  "The current state from the names of its innermost active states, see
  `state->leaves`, or `nil` if they don't make a valid state, e.g. a parallel
  state's region is missing."
  [machine leaves]
  (let [machine (compile machine)
        active  (set (mapcat #(u/path machine %) leaves))]
    (when (and (seq leaves) (every? #(u/path machine %) leaves))
      (let [state (active->state machine active)]
        (when (= active (resolve-state machine state))
          state)))))

(defn- start-state-name
  "The state to start in: the given one, or with `nil`, the machine's
  `:initial` state (default its first). Throws
  `:tilakone.core/unknown-state` if the machine has no such state."
  [machine state-name]
  (let [state-name (if (some? state-name) state-name (u/initial-substate machine))]
    (when-not (u/state machine state-name)
      (throw (ex-info (str "state [" (pr-str state-name) "] is not defined in the state machine")
                      {:type  ::unknown-state
                       :state state-name})))
    state-name))

(defn- context
  "The internal view of a compiled machine and a value: the machine with the
  `:active` states, the first innermost one as `:state`, and the `:value`."
  [machine value]
  (let [machine (u/with-data machine)
        state   (current-state machine value)
        result  (resolve-state machine state)]
    (case result
      ::unknown-state
      (throw (ex-info (str "current state [" (pr-str state) "] is not defined in the state machine")
                      {:type  ::unknown-state
                       :state state}))
      ::compound-state
      (throw (ex-info (str "current state [" (pr-str state) "] has substates, but none of them is current")
                      {:type  ::compound-state
                       :state state}))
      (assoc machine
             :active result
             :state (first (u/leaves machine result))
             :value value))))

;;
;; Runtime checks, if the machine was compiled with a `:validation` that has
;; them:
;;

(defn- signal-errors [machine signal]
  (when-let [check (:signal (u/checks machine))]
    (seq (check signal))))

(defn- signal-error [machine signal]
  (when-let [errors (signal-errors machine signal)]
    {:message (str "invalid signal: " (pr-str signal))
     :data    {:type   ::invalid-signal
               :signal signal
               :errors (vec errors)}}))

(defn- value-error [machine value state-name]
  (when-let [check (:value (u/checks machine))]
    (when-let [errors (seq (check value))]
      {:message (str "invalid value in state " (pr-str state-name))
       :data    {:type   ::invalid-value
                 :state  state-name
                 :errors (vec errors)}})))

(def ^:private max-eventless-steps
  "The most eventless steps after a signal before it's taken to be a loop."
  100)

(defn- settle
  "Takes the eventless transitions from the active states `start`, with the
  guards and actions of the `signal` that started it, until none is allowed:
  the `:always` transitions first, and when none is allowed, the `:done`
  transitions of the states that became done, starting with the ones done by
  entering the states `entered`. A state's `:done` transitions are checked once,
  when it becomes done: if their guards reject them, they're not checked
  again on later signals. Returns `{:active <active states>, :value <value>,
  :steps [...]}`, where each step is `{:kind :eventless, :from <state>, :to
  <state>, :transitions [...]}`. Throws `:tilakone.core/eventless-loop` after
  `max-eventless-steps` steps."
  [ctx signal entered start value actions?]
  (loop [active start, value value, steps [], done (u/newly-done ctx start entered)]
    (let [ctx'     (assoc ctx :active active :state (first (u/leaves ctx active)) :value value)
          always   (u/select-always ctx' signal)
          selected (or always (when (seq done) (u/select-done ctx' signal done)))]
      (cond
        (empty? selected)
        {:active active, :value value, :steps steps}

        (>= (count steps) max-eventless-steps)
        (throw (ex-info (str "more than " max-eventless-steps " eventless steps after signal " (pr-str signal)
                             ", the :always or :done transitions loop")
                        {:type   ::eventless-loop
                         :signal signal
                         :states (into [(active->state ctx start)] (map :to) steps)}))

        :else
        (let [{value' :value, active' :active} (u/take-transitions ctx' signal selected actions?)
              ; The done states that are still active wait for the :always
              ; transitions; once their :done transitions are checked, they're done:
              done' (into (if always (set (filter active' done)) #{})
                          (u/newly-done ctx active' (mapcat (comp :enter :plan) selected)))]
          (recur active'
                 value'
                 (conj steps {:kind        :eventless
                              :from        (active->state ctx active)
                              :to          (active->state ctx active')
                              :transitions (mapv :transition selected)})
                 done'))))))

(defn- take-step
  "Takes the selected transitions in the context `ctx`, then the eventless
  transitions until none is allowed (see `settle`), and only then writes the
  new state to the value and checks it: the states passed through are never
  stored or checked. Returns `{:result <see transition>}`, or `{:error
  {:message <message>, :data <ex-data>}}` for an invalid new value. The first
  step is of the `kind`, from the state `from`. With `actions?` false, runs
  no actions and doesn't check the value (`:value` is not set)."
  [machine ctx signal kind from selected actions?]
  (let [{value :value, active :active} (u/take-transitions ctx signal selected actions?)
        first-step                     {:kind        kind
                                        :from        from
                                        :to          (active->state ctx active)
                                        :transitions (mapv :transition selected)}
        {value :value, more :steps}    (if (u/eventless? ctx)
                                         (settle ctx signal (mapcat (comp :enter :plan) selected) active value actions?)
                                         {:value value, :steps []})
        to-state                       (if (seq more) (:to (peek more)) (:to first-step))
        value                          (when actions? (set-state machine value to-state))]
    (if-let [error (when actions? (value-error machine value to-state))]
      {:error error}
      {:result {:value       value
                :signal      signal
                :from        from
                :to          to-state
                :transition  (:transition (first selected))
                :transitions (into (:transitions first-step) (mapcat :transitions) more)
                :steps       (into [first-step] more)}})))

(defn- step
  "Applies the signal to the value without throwing for a signal that isn't
  allowed: returns `{:result <see transition>}`, or `{:error {:message
  <message>, :data <ex-data>}}` with the first error found: an invalid signal,
  no matching transition, guards that reject every one, or an invalid new
  value. Exceptions from guards and actions propagate, and so does
  `:tilakone.core/eventless-loop`.

  After the signal's transitions, takes the eventless transitions until none
  is allowed (see `settle`), and only then writes the new state to the value
  and checks it: the states passed through are never stored or checked.

  Options: `:actions?` (default `true`) runs the actions and checks the new
  value, else only finds out where the transitions lead (`:value` is not
  set); `:all-guards?` runs every guard of a rejected transition;
  `:dry-run?` gives `:dry-run? true` to the guards and actions."
  [machine value signal {:keys [actions? all-guards? dry-run?] :or {actions? true}}]
  (or (when-let [error (signal-error machine signal)]
        {:error error})
      (let [ctx       (cond-> (context machine value) dry-run? (assoc :dry-run? true))
            selection (u/select-transitions ctx signal all-guards?)
            selected  (:selected selection)]
        (if-not (seq selected)
          {:error (u/selection-error ctx signal selection)}
          (take-step machine ctx signal :signal (current-state machine value) selected actions?)))))

(defn- unhandled? [error]
  (contains? #{::missing-transition ::rejected-by-guard} (-> error :data :type)))

;;
;; Signals:
;;

(defn transition
  "Applies the signal to the value, and returns what happened:

      {:value       <the new value>
       :signal      <the signal>
       :from        <the current state before>
       :to          <the current state after>
       :transition  <the transition map that was taken>
       :transitions <all transitions taken>
       :steps       [{:kind :signal, :from <state>, :to <state>, :transitions [...]}
                     {:kind :eventless, ...}]}

  With substates, `:from` and `:to` are current states as in `current-state`,
  maps of substates, and a signal can take one transition in each region of a
  parallel state: `:transitions` has them all, `:transition` the first.

  After the signal's transitions, the eventless transitions (`:always`) of the
  active states are taken, in the same way as for a signal, until none is
  allowed. Their guards and actions get the signal, and see the value as the
  earlier actions left it. `:to` is the state after them all, `:transition`
  is still the signal's, `:transitions` has every transition taken, and
  `:steps` has each step: first the signal's, then one per eventless step.
  A state with substates is done when its active substate is a final state
  (`:type :final`), and a parallel state when all its regions are done; then
  its `:done` transitions are checked once, when none of the `:always`
  transitions is allowed: if their guards reject them, they aren't checked
  again on later signals.
  The new state is written to the value, and checked, only after the last
  step, so the states passed through are never stored. More than 100
  eventless steps throw `:tilakone.core/eventless-loop` with the `:states`
  visited.

  E.g. to record the transition in the value's history. `apply-signal` returns
  just the `:value`. The `options` are the
  runtime options, see `compile`.

  Throws if no transition matches the signal (`:tilakone.core/missing-transition`),
  or if the guards reject every matching transition
  (`:tilakone.core/rejected-by-guard`). With the `:unhandled :ignore` option
  (see `compile`), returns `nil` for those instead. Always throws if the value's current state isn't
  defined (`:tilakone.core/unknown-state`). With the runtime checks of a
  `:validation` (see `compile`), also if the signal doesn't match the machine's
  `:signal-schema` (`:tilakone.core/invalid-signal`), or the new value doesn't
  match its new state's value schema (`:tilakone.core/invalid-value`): then no
  new value is returned."
  ([machine value signal] (transition machine value signal nil))
  ([machine value signal options]
   (let [machine                (prepare machine options)
         {:keys [result error]} (step machine value signal nil)]
     (cond
       result result
       (and (= :ignore (:unhandled machine)) (unhandled? error)) nil
       :else (throw (ex-info (:message error) (:data error)))))))

(defn apply-signal
  "Applies the signal to the value, and returns the new value: as updated by the
  actions, with the new state. See `transition` for what it throws. With the
  `:unhandled :ignore` option (see `compile`), a signal that has no allowed
  transition returns the value unchanged. The `options` are the
  runtime options, see `compile`."
  ([machine value signal] (apply-signal machine value signal nil))
  ([machine value signal options]
   (if-let [result (transition machine value signal options)]
     (:value result)
     value)))

(defn start-transition
  "Starts the value in the state, default the machine's `:initial` state
  (default its first top-level state), as if it entered the state from
  outside the machine, and returns what happened, as `transition` does. E.g.
  for a new entity, whose first state may decide with `:always` transitions
  where it goes.

  Enters the state, its `:initial` substates (default the first) down to states
  without substates, and for a parallel state all its regions; for a
  substate, its parents and the other regions of the parallel states on the
  way. Runs the `:enter` actions of the states entered, outermost first. Then takes the eventless
  transitions (`:always`, and `:done` of states that are done) until none is
  allowed, as after a signal, and writes the new state in the value, with the
  machine's `:set-state` or at its `:state-path` (default `:state`). The
  value's state before isn't read.

  The guards and actions get a `nil` `:signal`, and for the start, a `nil`
  `:state` and `:source`, no `:active` states, and `:transition` `{:to
  <state-name>}`. In the result, `:signal` and `:from` are `nil`, and the first
  step is `{:kind :start, :from nil, :to <state>, :transitions [{:to
  <state-name>}]}`.

  Throws `:tilakone.core/unknown-state` if the machine has no such state, and
  `:tilakone.core/rejected-by-guard` if an `:enter` guard of a state entered
  rejects the start, also with `:unhandled :ignore`. With the runtime checks
  of a `:validation`, throws `:tilakone.core/invalid-value` if the new value
  doesn't match its state's value schema. The `options` are the runtime
  options, see `compile`; with options, give `nil` as the state for the
  machine's `:initial` state."
  ([machine value] (start-transition machine value nil nil))
  ([machine value state-name] (start-transition machine value state-name nil))
  ([machine value state-name options]
   (let [machine    (prepare machine options)
         state-name (start-state-name machine state-name)
         ctx        (assoc (u/with-data machine) :state nil :active #{} :value value)
         start      (u/check-transition ctx nil {:transition {:to state-name}} false)]
     (when-not (:allow? start)
       (throw (ex-info (str "start in state [" (pr-str state-name) "] forbidden by guard(s)")
                       {:type        ::rejected-by-guard
                        :signal      nil
                        :transitions [(select-keys start [:allow? :transition :rejected-by-guards])]})))
     (let [{:keys [result error]} (take-step machine ctx nil :start nil [start] true)]
       (if error
         (throw (ex-info (:message error) (:data error)))
         result)))))

(defn start
  "Starts the value in the state, default the machine's `:initial` state, and
  returns the new value: as updated by the `:enter` actions, with the state
  after the eventless transitions, e.g. a new entity, `(start machine {:id
  1})`. See `start-transition` for what it does and throws. The `options` are
  the runtime options, see `compile`; with options, give `nil` as the state
  for the machine's `:initial` state."
  ([machine value] (start machine value nil nil))
  ([machine value state-name] (start machine value state-name nil))
  ([machine value state-name options]
   (:value (start-transition machine value state-name options))))

(defn apply-guards
  "Finds the transitions of the value's current state that match the signal
  (with substates, the innermost state's first, then its parents'), runs all
  their guards, and returns a vector of maps, one per transition:

  - `:transition`: the transition
  - `:source`: the name of the state the transition belongs to, e.g. a
    parent of the current state
  - `:allow?`: `true` if every guard allowed the transition
  - `:guard-results`: a vector of the guards' results, each a map with
    `:allow?` (the guard's verdict), `:guard` (the guard) and `:result` (what
    `:guard?` returned)

  Unlike `transition`, it runs every guard, also after one rejects the
  transition. An exception thrown by a guard propagates. The `options` are the
  runtime options, see `compile`."
  ([machine value signal] (apply-guards machine value signal nil))
  ([machine value signal options]
   (let [ctx (context (prepare machine options) value)]
     (mapv (fn [{:keys [leaf source transition]}]
             (let [results (vec (u/apply-guards (assoc ctx :state leaf) signal source transition))]
               {:transition    transition
                :source        source
                :allow?        (every? :allow? results)
                :guard-results results}))
           (u/all-candidates ctx signal)))))

(defn transfers-to
  "Returns the state the signal would transfer the value to if applied (with
  substates, the current state as in `current-state`), or `nil` if the signal
  is not allowed: no transition matches it, the
  guards reject them, or it doesn't match the machine's `:signal-schema` (with
  the runtime checks of a `:validation`). The `options` are the
  runtime options, see `compile`.

  It doesn't run the actions or check the new value against its new state's
  value schema. The eventless transitions (`:always`) after the signal are
  followed, but as the actions don't run, their guards see the value as it is
  now: if they depend on what the actions write, the state can differ from
  `apply-signal`'s. A signal it allows can also throw
  `:tilakone.core/invalid-value` in `apply-signal`, e.g. when the new state
  requires a field the value doesn't have yet. It's meant for what to offer,
  e.g. before a user has filled in the signal's data. For whether a complete
  signal would be applied, and why not, see `explain-signal`."
  ([machine value signal] (transfers-to machine value signal nil))
  ([machine value signal options]
   (:to (:result (step (prepare machine options) value signal {:actions? false})))))

(defn explain-signal
  "Returns `nil` if the signal would be applied to the value, or why not: the
  ex-data `transition` would throw, a map with `:type`:

  - `:tilakone.core/invalid-signal`: the signal doesn't match the machine's
    `:signal-schema`, with the `:errors`
  - `:tilakone.core/missing-transition`: no transition matches the signal
  - `:tilakone.core/rejected-by-guard`: the guards reject every matching
    transition. Unlike `transition`, every guard of a rejected transition
    runs, so `:rejected-by-guards` of each of the `:transitions` has all the
    guards that rejected it, e.g. to show a user every unmet condition.
  - `:tilakone.core/invalid-value`: the new value wouldn't match its new
    state's value schema, with the `:state` and the `:errors`

  Unlike `transfers-to`, it applies the signal, eventless transitions
  (`:always`) included: it runs the actions and checks the new value (with the runtime checks of a `:validation`), and returns
  `nil` exactly when `transition` would return a new value. The new value is
  thrown away. The guards and actions get `:dry-run? true` in the machine, so
  an action with side effects can skip them, and the signal must be the one
  you'd send, with its data: an action that copies a field from an incomplete
  signal can make the value invalid.

  The checks are in that order, and it returns the first error: e.g. a value
  is only checked once the guards allow a transition. As every guard runs,
  a guard can't assume the earlier guards of its transition allowed it.
  Exceptions from guards and actions propagate, and so do
  `:tilakone.core/unknown-state` and the like for a value whose state isn't
  defined. The `options` are the runtime options, see `compile`."
  ([machine value signal] (explain-signal machine value signal nil))
  ([machine value signal options]
   (:data (:error (step (prepare machine options) value signal {:all-guards? true, :dry-run? true})))))

;;
;; Queries:
;;

(defn current-transitions
  "The transitions of the value's current state, whether their guards allow
  them or not. With substates, the transitions of the innermost state first,
  then its parent's, up to the top."
  [machine value]
  (let [ctx (context (compile machine) value)]
    (->> (u/all-candidates (assoc ctx :match? (constantly true)) nil)
         (mapv :transition))))

(defn allowed-signals
  "Returns the signals of `candidates` that would be allowed for the value now,
  see `transfers-to`. E.g. to decide which actions to offer a user, given the
  signals the user could send:

      (allowed-signals machine document [{:type :approve, :by user}
                                     {:type :reject, :by user}])

  The candidates come from the caller, as signals can be any data, and a
  transition's `:on` can match many signals (`tilakone.core/_`, a custom
  `:match?`). The `options` are the
  runtime options, see `compile`.

  Like `transfers-to`, it doesn't check the new value against its new state's
  value schema: `apply-signal` can still throw `:tilakone.core/invalid-value`
  for an allowed signal. To check the complete signal before sending it, see
  `explain-signal`. For guards that read data the user hasn't entered yet,
  give a `:guard?` that allows them: see \"Which signals to offer\" in the
  README."
  ([machine value candidates] (allowed-signals machine value candidates nil))
  ([machine value candidates options]
   (let [machine (prepare machine options)]
     (filterv #(some? (transfers-to machine value %)) candidates))))

;;
;; Building variants of a definition, e.g. a customer's version of a default
;; process. These change `:states`, so the machine is compiled again on its
;; next use.
;;

(defn- find-state
  "The state with the name, also a substate, or `nil`."
  [states state-name]
  (some (fn [state]
          (if (= state-name (:name state))
            state
            (find-state (:states state) state-name)))
        states))

(defn- replace-state
  "The states with the state with the same `:name` replaced, also a substate,
  keeping its position."
  [states state]
  (mapv (fn [s]
          (cond
            (= (:name s) (:name state)) state
            (sequential? (:states s)) (update s :states replace-state state)
            :else s))
        states))

(defn assoc-state
  "Adds the state to the machine, or replaces the state with the same `:name`,
  keeping its position, also a substate. A new state is added last at the top;
  add a substate with `update-state` on its parent."
  [machine state]
  (if (find-state (:states machine) (:name state))
    (update machine :states replace-state state)
    (update machine :states #(conj (vec %) state))))

(defn update-state
  "Updates the state with the name, also a substate, with
  `(apply f state args)`, keeping its position. Throws if there's no such
  state."
  [machine state-name f & args]
  (let [state (find-state (:states machine) state-name)]
    (when-not state
      (throw (ex-info (str "no state " (pr-str state-name))
                      {:type  ::unknown-state
                       :state state-name})))
    (assoc-state machine (assoc (apply f state args) :name state-name))))

(defn remove-states
  "Removes the states with the names, also substates, with their substates."
  [machine state-names]
  (let [remove? (set state-names)]
    (letfn [(remove-from [states]
              (into []
                    (comp (remove (comp remove? :name))
                          (map (fn [s]
                                 (cond-> s
                                   (sequential? (:states s)) (update :states remove-from)))))
                    states))]
      (update machine :states remove-from))))

(defn merge-states
  "Adds or replaces the states, see `assoc-state`."
  [machine states]
  (reduce assoc-state machine states))

(comment

  ;
  ; The machine looks like this:
  ;

  (def Machine
    {:states     [{:name        Any ;                   State name (can be string, keyword, symbol, any clojure value)
                   :desc        Str ;                   Optional state description
                   :transitions [{:name    Any ;        Transition name
                                  :desc    Str ;        Transition description
                                  :to      Any ;        Name of the next state
                                  :on      Matcher ;    Data for match?, does the signal match this transition?
                                  :guards  [Guard] ;    Data for guard?, is this transition allowed?
                                  :actions [Action]}] ; Actions to be performed on this transition
                   ; Guards and actions used when state is transferred to this state:
                   :enter       {:guards  [Guard]
                                 :actions [Action]}
                   ; Guards and actions used when state is transferred from this state:
                   :leave       {:guards  [Guard]
                                 :actions [Action]}
                   ; Guards and actions used when state transfer is not made:
                   :stay        {:guards  [Guard]
                                 :actions [Action]}
                   ; Eventless transitions, taken after a signal's as soon as their guards allow:
                   :always      [{:to Any, :guards [Guard], :actions [Action]}]
                   ; Substates, and the one entered first (default the first):
                   :states      [State]
                   :initial     Any
                   ; :parallel (in all substates at once), or :final (no transitions; its parent is done):
                   :type        (enum :parallel :final)
                   ; Taken like :always transitions when the state is done:
                   :done        [{:to Any, :guards [Guard], :actions [Action]}]}]
     :initial    Any ;                                  The top-level state values start in, default the first
     :state-path Any ;                                  Where the current state is in the value, default :state
     :match?     (fn [signal on] ... true/false) ;      Signal matching predicate
     ; The guard? and action! get the context of the call, with the :signal, the
     ; :state (name of the current state), the :transition being taken and its
     ; target state as :to-state, the :guard or :action data, and the machine
     ; under :machine, and the value as the second argument:
     :guard?     (fn [{:keys [signal state transition to-state guard machine] :as ctx} value] ... true/false)
     :action!    (fn [{:keys [signal state transition to-state action machine] :as ctx} value] ... value)}) ; returns the new value
  )
