(ns tilakone.core
  (:refer-clojure :exclude [compile])
  (:require [tilakone.util :as u]
            [tilakone.validation :as v]))

(def _
  "Special value to denote that the transition matches any signal"
  ::_)

;;
;; The FSM is the definition: `:states`, the functions and options. The
;; value is your own data, e.g. an entity from a database, and holds the
;; current state, by default under `:state`:
;;
;;   (tk/apply-signal fsm {:state :draft, :title "Report"} :submit)
;;   ;=> {:state :submitted, :title "Report"}
;;

(defn explain
  "Checks the FSM, and returns a seq of errors, or `nil` if it's valid. Each
  error is a map with `:type`, `:message` and data about where the error is.
  Checks that the parts fit together:

  - `:states` is a vector of maps, each with a `:name`
  - no two states have the same name (`:tilakone.core/duplicate-state`)
  - every transition's `:to` is a defined state (`:tilakone.core/unknown-target-state`)
  - every eventless transition (`:always`, `:done`) has a `:to`
    (`:tilakone.core/eventless-without-target`), and an `:always` one to its
    own state has guards, as it would loop (`:tilakone.core/eventless-loop`)
  - a final state (`:type :final`) has no substates or transitions
    (`:tilakone.core/invalid-final-state`), and only a state with substates
    has `:done` transitions (`:tilakone.core/done-without-substates`)
  - the FSM has no `:state` or `:value`: the current state is in your own
    data now (`:tilakone.core/instance-in-fsm`)

  Only the data is checked, so a definition without the `:guard?` and `:action!`
  functions (e.g. loaded from a database, before attaching them) can be checked.
  Running a guard without `:guard?` or an action without `:action!` throws
  `:tilakone.core/missing-guard-fn` / `:tilakone.core/missing-action-fn`, and a
  value whose current state isn't defined throws `:tilakone.core/unknown-state`.

  Takes the options of `compile`. With `:validation`, e.g. from
  `tilakone.malli/create` or `tilakone.schema/create` to also check the shape of
  the data and your own data, its errors are returned first, without the checks
  above."
  ([fsm] (explain fsm nil))
  ([fsm options]
   (v/explain fsm options)))

(defn validate
  "Returns `true` if the FSM is valid, see `explain`. Takes the options of
  `compile`. Uses the fast validator of the `:validation` option, not its
  explainer."
  ([fsm] (validate fsm nil))
  ([fsm options]
   (v/valid? fsm options)))

(defn compile
  "Compiles the FSM for repeated use and returns it. The result is the same
  map, so it prints, compares and stores like the uncompiled FSM. The
  compiled data (e.g. an index of the states by name) is attached to it
  internally (currently as metadata); don't rely on how.

  All functions accept both compiled and uncompiled FSMs, and compile an
  uncompiled FSM on each call. Compile once if you apply many signals or run
  many queries on the same FSM, e.g. when loading it.

  Compiling checks the FSM (see `explain`) and throws an `ex-info` with
  `:type` `:tilakone.core/invalid-fsm` and the `:errors` if it's invalid. As
  uncompiled FSMs are compiled on each call, they are also checked on each
  call.

  Options, added to the FSM:

  - `:guard?`, `:action!`, `:match?`: the functions. Useful when the definition
    is data, e.g. from a database.
  - `:state-path`: where the current state is in your value, a key (`:status`)
    or a path (`[:workflow :state]`). Default `:state`.
  - `:get-state`, `:set-state`: functions `(fn [fsm value] state)` and
    `(fn [fsm value state] value)`, for anything a path can't express, e.g.
    storing the state as its innermost states with `state->leaves` and
    `leaves->state`, which take the `fsm`. They take precedence over
    `:state-path`.
  - `:unhandled`: what to do with a signal that has no allowed transition: no
    transition matches it, or the guards reject them. `:throw` (the default)
    throws, see `transition`. `:ignore` leaves the value as it is:
    `apply-signal` returns it unchanged and `transition` returns `nil`. E.g. in
    a UI, where a double click or a late response is not an error.

  Options, not added to the FSM:

  - `:validation`: checks the FSM, and the signals and values at runtime, e.g.
    `(tilakone.malli/create {:schema ...})` or `(tilakone.schema/create ...)`,
    or any `tilakone.validation/Validation`. Its errors are reported first,
    without the checks of `explain`. Its fast validator is used, and its
    explainer only if the FSM is invalid. A plain function of the FSM
    that returns a seq of errors (maps with `:type` and `:message`) or `nil`
    works too.

    With `tilakone.malli/create` or `tilakone.schema/create`, the compiled FSM
    also checks at runtime that signals match the FSM's `:signal-schema`, and
    that the new value of `apply-signal` matches its new state's value schema
    (`:value-schema`), see `transition`.

  The options are added first, so `:validation` sees them. An FSM that is
  already compiled is returned as is, with the options added, unless they
  change what it was compiled from: its `:states`, schemas, or how the state is
  read and written (`:state-path`, `:get-state`, `:set-state`), or give another
  `:validation`. Then it's checked and compiled again. Without a `:validation`
  option, the one it was compiled with is used again, so e.g. a variant built
  from a compiled FSM keeps its checks.

  `explain` and `validate` take the same options as an optional last argument.

  The functions that apply signals and the queries on a value (`transition`,
  `apply-signal`, `apply-guards`, `transfers-to`, `transitions`,
  `allowed-signals`, `active-states`, `in-state?`) take them too, except that
  for an FSM that has been compiled, their `:validation` is ignored: the FSM
  keeps the one it was compiled with, also if the options change what it was
  compiled from and it's compiled again. So options built anew for each call,
  e.g. `(tilakone.registry/options registry)`, don't check the whole FSM again
  on each call. Call `compile` to give a compiled FSM another validation. An
  uncompiled FSM is checked with the given `:validation` on each call."
  ([fsm] (compile fsm nil))
  ([fsm options]
   (let [fsm        (v/with-options fsm options)
         previous   (u/validation fsm)
         validation (or (:validation options) previous)
         options    (assoc options :validation validation)]
     (if (and (u/compiled? fsm) (identical? validation previous))
       fsm
       (do (when-not (validate fsm options)
             (v/throw-invalid! (or (explain fsm options)
                                   [{:type    ::invalid-fsm
                                     :message "the :validation's validator rejected the FSM, but its explainer found no errors"}])))
           (u/compile-fsm fsm {:validation validation
                               :checks     (some-> validation (v/-checks fsm))}))))))

(defn- prepare
  "The FSM for the runtime functions: compiled, with the options added. Unlike
  `compile`, ignores the `:validation` of the options for an FSM that has been
  compiled, as the options may be built anew for each call, e.g. with
  `tilakone.registry/options`, and a new `:validation` would check and compile
  the whole FSM again on each call. It's still compiled again, with the
  validation it was compiled with, if the options change what it was compiled
  from, e.g. `:state-path`."
  [fsm options]
  (let [with-options (v/with-options fsm options)]
    (cond
      (u/compiled? with-options) with-options
      (u/compiled-before? fsm) (compile fsm (dissoc options :validation))
      :else (compile fsm options))))

;;
;; Reading and writing the current state in the value:
;;

(defn- state-path [fsm]
  (let [p (:state-path fsm :state)]
    (if (sequential? p) (vec p) [p])))

(defn current-state
  "The current state in the value, read with the FSM's `:get-state` or
  `:state-path` (default `:state`): the name of a state, or with substates, a
  map from each state to its current substate, e.g.
  `{:awaiting-approval :pending}`. See `active-states`."
  [fsm value]
  (if-let [get-state (:get-state fsm)]
    (get-state fsm value)
    (get-in value (state-path fsm))))

(defn- set-state [fsm value state]
  (if-let [set-state (:set-state fsm)]
    (set-state fsm value state)
    (assoc-in value (state-path fsm) state)))

;;
;; Substates: a state can have its own states in `:states`, and an `:initial`
;; one (default the first). The current state is then a map from the state to
;; its current substate, e.g. `{:awaiting-approval :pending}`, or deeper
;; `{:awaiting-approval {:quorum :collecting}}`. A parallel state
;; (`:type :parallel`) is in all its substates, its regions, at once: its
;; current state is a map from each region to the region's current substate,
;; e.g. `{:fulfillment {:payment :paid, :shipping :packing}}`. A state without
;; substates is just its name, as without substates. Names are unique in the
;; whole FSM.
;;

(defn- invalid-state! [reason]
  (throw (ex-info "invalid state" {::reason reason})))

(defn- state-name?
  "`true` if the value is a state's name, and not a map of substates."
  [fsm x]
  (or (not (map? x)) (some? (u/state fsm x))))

(defn- parse-state
  "The active states of the current state, a set. Throws an `ex-info` with the
  `::reason`, `::unknown-state` or `::compound-state`, if it's not valid."
  [fsm state]
  (letfn [(active [x parent-name]
            ; x is the current state below the parent (nil for the top):
            (let [parent (some->> parent-name (u/state fsm))]
              (cond
                (and parent (u/parallel? parent))
                (if (and (map? x)
                         (not (state-name? fsm x))
                         (= (set (keys x)) (set (map :name (:states parent)))))
                  (into #{} (mapcat (fn [[k v]] (substate k v parent-name))) x)
                  (invalid-state! ::unknown-state))

                (state-name? fsm x)
                (let [s (u/state fsm x)]
                  (cond
                    (or (nil? s) (not= parent-name (u/parent fsm x))) (invalid-state! ::unknown-state)
                    (u/compound? s) (invalid-state! ::compound-state)
                    :else #{x}))

                (= 1 (count x))
                (let [[k v] (first x)]
                  (substate k v parent-name))

                :else (invalid-state! ::unknown-state))))
          (substate [k v parent-name]
            ; k is a state with substates below the parent, v its current state:
            (let [s (u/state fsm k)]
              (if (and s (= parent-name (u/parent fsm k)) (u/compound? s))
                (conj (active v k) k)
                (invalid-state! ::unknown-state))))]
    (active state nil)))

(defn- resolve-state
  "The active states of the state, a set, or a keyword telling why it can't be
  resolved."
  [fsm state]
  (try
    (parse-state fsm state)
    (catch #?(:clj clojure.lang.ExceptionInfo :cljs :default) e
      (or (::reason (ex-data e)) (throw e)))))

(defn- active->state
  "The current state, from the set of active states."
  [fsm active]
  (letfn [(current [states]
            (some #(when (contains? active (:name %)) (:name %)) states))
          (state-of [state-name]
            (let [s (u/state fsm state-name)]
              (cond
                (u/parallel? s) {state-name (into {} (map (comp state-of :name)) (:states s))}
                (u/compound? s) {state-name (state-of (current (:states s)))}
                :else state-name)))]
    (state-of (current (:states fsm)))))

(defn state->active
  "The names of the active states of the current state: the innermost ones and
  the states they're in, in document order (parents before their substates),
  e.g. `[:awaiting-approval :pending]` for `{:awaiting-approval :pending}`, or
  `nil` if the state isn't valid. See `active-states` for a value's."
  [fsm state]
  (let [fsm    (compile fsm)
        result (resolve-state fsm state)]
    (when (set? result) (u/in-order fsm result))))

(defn active-states
  "The names of the value's active states: its current state and the states
  it's in, in document order (parents before their substates), e.g.
  `[:awaiting-approval :pending]`, or `nil` if the current state isn't valid in
  the FSM. The `options` are those of `compile`,
  see there how they are used at runtime."
  ([fsm value] (active-states fsm value nil))
  ([fsm value options]
   (let [fsm (prepare fsm options)]
     (state->active fsm (current-state fsm value)))))

(defn state-names
  "The names of all states, substates included, in document order (parents
  before their substates)."
  [fsm]
  (mapv :name (u/all-states (:states (compile fsm)))))

(defn leaf-names
  "The names of the innermost states, the ones without substates, in document
  order: the states `state->leaves` can return. E.g. to store the state as a
  flag per state, see `:get-state` and `:set-state`."
  [fsm]
  (let [fsm (compile fsm)]
    (filterv #(not (u/compound? (u/state fsm %))) (state-names fsm))))

(defn in-state?
  "`true` if the value is in the state: its current state is the state, or a
  substate of it. The `options` are those of `compile`,
  see there how they are used at runtime."
  ([fsm value state-name] (in-state? fsm value state-name nil))
  ([fsm value state-name options]
   (boolean (some #{state-name} (active-states fsm value options)))))

(defn done?
  "`true` if the value is done: its current state is a top-level final state
  (`:type :final`). A final state has no transitions, so a signal to a done
  value throws `:tilakone.core/missing-transition`, or with `:unhandled
  :ignore`, leaves it as it is. The `options` are those of `compile`, see
  there how they are used at runtime."
  ([fsm value] (done? fsm value nil))
  ([fsm value options]
   (let [fsm (prepare fsm options)]
     (u/final? (u/state fsm (first (active-states fsm value)))))))

(defn state->leaves
  "The names of the innermost active states of the current state, as a set,
  e.g. `#{:paid :packing}` for `{:fulfillment {:payment :paid, :shipping
  :packing}}`, or `nil` if the state isn't valid. With `leaves->state`, for
  storing the current state another way, see `:get-state` and `:set-state`."
  [fsm state]
  (let [fsm    (compile fsm)
        result (resolve-state fsm state)]
    (when (set? result) (set (u/leaves fsm result)))))

(defn leaves->state
  "The current state from the names of its innermost active states, see
  `state->leaves`, or `nil` if they don't make a valid state, e.g. a parallel
  state's region is missing."
  [fsm leaves]
  (let [fsm    (compile fsm)
        active (set (mapcat #(u/path fsm %) leaves))]
    (when (and (seq leaves) (every? #(u/path fsm %) leaves))
      (let [state (active->state fsm active)]
        (when (= active (resolve-state fsm state))
          state)))))

(defn- context
  "The internal view of a compiled FSM and a value: the FSM with the `:active`
  states, the first innermost one as `:state`, and the `:value`."
  [fsm value]
  (let [fsm    (u/with-data fsm)
        state  (current-state fsm value)
        result (resolve-state fsm state)]
    (case result
      ::unknown-state
      (throw (ex-info (str "current state [" (pr-str state) "] is not defined in the FSM")
                      {:type  ::unknown-state
                       :state state}))
      ::compound-state
      (throw (ex-info (str "current state [" (pr-str state) "] has substates, but none of them is current")
                      {:type  ::compound-state
                       :state state}))
      (assoc fsm
             :active result
             :state (first (u/leaves fsm result))
             :value value))))

;;
;; Runtime checks, if the FSM was compiled with a `:validation` that has them:
;;

(defn- signal-errors [fsm signal]
  (when-let [check (:signal (u/checks fsm))]
    (seq (check signal))))

(defn- signal-error [fsm signal]
  (when-let [errors (signal-errors fsm signal)]
    {:message (str "invalid signal: " (pr-str signal))
     :data    {:type   ::invalid-signal
               :signal signal
               :errors (vec errors)}}))

(defn- value-error [fsm value state-name]
  (when-let [check (:value (u/checks fsm))]
    (when-let [errors (seq (check value))]
      {:message (str "invalid value in state " (pr-str state-name))
       :data    {:type   ::invalid-value
                 :state  state-name
                 :errors (vec errors)}})))

(def ^:private max-eventless-steps
  "The most eventless steps after a signal before it's taken to be a loop."
  100)

(defn- settle
  "Takes the eventless transitions (`:always`, and `:done` of the states that
  are done) from the active states, with
  the guards and actions of the `signal` that started it, until none is
  allowed. Returns `{:active <active states>, :value <value>, :steps [...]}`,
  where each step is `{:kind :eventless, :from <state>, :to <state>,
  :transitions [...]}`. Throws `:tilakone.core/eventless-loop` after
  `max-eventless-steps` steps."
  [ctx signal start value actions?]
  (loop [active start, value value, steps []]
    (let [ctx'     (assoc ctx :active active :state (first (u/leaves ctx active)) :value value)
          selected (u/select-eventless ctx' signal)]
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
        (let [{value' :value, active' :active} (u/take-transitions ctx' signal selected actions?)]
          (recur active'
                 value'
                 (conj steps {:kind        :eventless
                              :from        (active->state ctx active)
                              :to          (active->state ctx active')
                              :transitions (mapv :transition selected)})))))))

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
  [fsm value signal {:keys [actions? all-guards? dry-run?] :or {actions? true}}]
  (or (when-let [error (signal-error fsm signal)]
        {:error error})
      (let [ctx       (cond-> (context fsm value) dry-run? (assoc :dry-run? true))
            selection (u/select-transitions ctx signal all-guards?)
            selected  (:selected selection)]
        (if-not (seq selected)
          {:error (u/selection-error ctx signal selection)}
          (let [{value' :value, active :active} (u/take-transitions ctx signal selected actions?)
                from          (current-state fsm value)
                first-step    {:kind        :signal
                               :from        from
                               :to          (active->state ctx active)
                               :transitions (mapv :transition selected)}
                {value' :value, more :steps}
                (if (u/eventless? ctx)
                  (settle ctx signal active value' actions?)
                  {:value value', :steps []})
                to-state      (if (seq more) (:to (peek more)) (:to first-step))
                value'        (when actions? (set-state fsm value' to-state))]
            (if-let [error (when actions? (value-error fsm value' to-state))]
              {:error error}
              {:result {:value       value'
                        :signal      signal
                        :from        from
                        :to          to-state
                        :transition  (:transition (first selected))
                        :transitions (into (:transitions first-step) (mapcat :transitions) more)
                        :steps       (into [first-step] more)}}))))))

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
  its `:done` transitions are taken like `:always` transitions, after the
  `:enter` actions of the final state.
  The new state is written to the value, and checked, only after the last
  step, so the states passed through are never stored. More than 100
  eventless steps throw `:tilakone.core/eventless-loop` with the `:states`
  visited.

  E.g. to record the transition in the value's history. `apply-signal` returns
  just the `:value`. The `options` are those of `compile`,
  see there how they are used at runtime.

  Throws if no transition matches the signal (`:tilakone.core/missing-transition`),
  or if the guards reject every matching transition
  (`:tilakone.core/rejected-by-guard`). With the `:unhandled :ignore` option
  (see `compile`), returns `nil` for those instead. Always throws if the value's current state isn't
  defined (`:tilakone.core/unknown-state`). With the runtime checks of a
  `:validation` (see `compile`), also if the signal doesn't match the FSM's
  `:signal-schema` (`:tilakone.core/invalid-signal`), or the new value doesn't
  match its new state's value schema (`:tilakone.core/invalid-value`): then no
  new value is returned."
  ([fsm value signal] (transition fsm value signal nil))
  ([fsm value signal options]
   (let [fsm                    (prepare fsm options)
         {:keys [result error]} (step fsm value signal nil)]
     (cond
       result result
       (and (= :ignore (:unhandled fsm)) (unhandled? error)) nil
       :else (throw (ex-info (:message error) (:data error)))))))

(defn apply-signal
  "Applies the signal to the value, and returns the new value: as updated by the
  actions, with the new state. See `transition` for what it throws. With the
  `:unhandled :ignore` option (see `compile`), a signal that has no allowed
  transition returns the value unchanged. The `options` are those of
  `compile`, see there how they are used at runtime."
  ([fsm value signal] (apply-signal fsm value signal nil))
  ([fsm value signal options]
   (if-let [result (transition fsm value signal options)]
     (:value result)
     value)))

(defn apply-guards
  "Resolves all transitions from the value's current state that match the
  signal, and returns a seq of tuples of `[transition guard-results]`, where
  `guard-results` is a seq of results reported by guards, each result is a map
  with `:allow?` (boolean indicating guard verdict), `:guard` (the guard data),
  and `:result` (the return value of guard). The guards run eagerly, and an
  exception thrown by a guard propagates. The `options` are those of
  `compile`, see there how they are used at runtime."
  ([fsm value signal] (apply-guards fsm value signal nil))
  ([fsm value signal options]
   (let [ctx (context (prepare fsm options) value)]
     (->> (u/all-candidates ctx signal)
          (map (fn [{:keys [leaf source transition]}]
                 [transition (u/apply-guards (assoc ctx :state leaf) signal source transition)]))
          (doall)))))

(defn transfers-to
  "Returns the state the signal would transfer the value to if applied (with
  substates, the current state as in `current-state`), or `nil` if the signal
  is not allowed: no transition matches it, the
  guards reject them, or it doesn't match the FSM's `:signal-schema` (with the
  runtime checks of a `:validation`). The `options` are those of `compile`,
  see there how they are used at runtime.

  It doesn't run the actions or check the new value against its new state's
  value schema. The eventless transitions (`:always`) after the signal are
  followed, but as the actions don't run, their guards see the value as it is
  now: if they depend on what the actions write, the state can differ from
  `apply-signal`'s. A signal it allows can also throw
  `:tilakone.core/invalid-value` in `apply-signal`, e.g. when the new state
  requires a field the value doesn't have yet. It's meant for what to offer,
  e.g. before a user has filled in the signal's data. For whether a complete
  signal would be applied, and why not, see `explain-signal`."
  ([fsm value signal] (transfers-to fsm value signal nil))
  ([fsm value signal options]
   (:to (:result (step (prepare fsm options) value signal {:actions? false})))))

(defn explain-signal
  "Returns `nil` if the signal would be applied to the value, or why not: the
  ex-data `transition` would throw, a map with `:type`:

  - `:tilakone.core/invalid-signal`: the signal doesn't match the FSM's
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
  thrown away. The guards and actions get `:dry-run? true` in the FSM, so
  an action with side effects can skip them, and the signal must be the one
  you'd send, with its data: an action that copies a field from an incomplete
  signal can make the value invalid.

  The checks are in that order, and it returns the first error: e.g. a value
  is only checked once the guards allow a transition. As every guard runs,
  a guard can't assume the earlier guards of its transition allowed it.
  Exceptions from guards and actions propagate, and so do
  `:tilakone.core/unknown-state` and the like for a value whose state isn't
  defined. The `options` are those of `compile`, see there how they are used
  at runtime."
  ([fsm value signal] (explain-signal fsm value signal nil))
  ([fsm value signal options]
   (:data (:error (step (prepare fsm options) value signal {:all-guards? true, :dry-run? true})))))

;;
;; Queries:
;;

(defn transitions
  "The transitions of the value's current state, whether their guards allow
  them or not. With substates, the transitions of the innermost state first,
  then its parent's, up to the top. The `options` are those of `compile`,
  see there how they are used at runtime."
  ([fsm value] (transitions fsm value nil))
  ([fsm value options]
   (let [ctx (context (prepare fsm options) value)]
     (->> (u/all-candidates (assoc ctx :match? (constantly true)) nil)
          (mapv :transition)))))

(defn allowed-signals
  "Returns the signals of `candidates` that would be allowed for the value now,
  see `transfers-to`. E.g. to decide which actions to offer a user, given the
  signals the user could send:

      (allowed-signals fsm document [{:type :approve, :by user}
                                     {:type :reject, :by user}])

  The candidates come from the caller, as signals can be any data, and a
  transition's `:on` can match many signals (`tilakone.core/_`, a custom
  `:match?`). The `options` are those of `compile`,
  see there how they are used at runtime.

  Like `transfers-to`, it doesn't check the new value against its new state's
  value schema: `apply-signal` can still throw `:tilakone.core/invalid-value`
  for an allowed signal. To check the complete signal before sending it, see
  `explain-signal`."
  ([fsm value candidates] (allowed-signals fsm value candidates nil))
  ([fsm value candidates options]
   (let [fsm (prepare fsm options)]
     (filterv #(some? (transfers-to fsm value %)) candidates))))

;;
;; Building variants of a definition, e.g. a customer's version of a default
;; process. These change `:states`, so the FSM is compiled again on its next use.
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
  "Adds the state to the FSM, or replaces the state with the same `:name`,
  keeping its position, also a substate. A new state is added last at the top;
  add a substate with `update-state` on its parent."
  [fsm state]
  (if (find-state (:states fsm) (:name state))
    (update fsm :states replace-state state)
    (update fsm :states #(conj (vec %) state))))

(defn update-state
  "Updates the state with the name, also a substate, with
  `(apply f state args)`, keeping its position. Throws if there's no such
  state."
  [fsm state-name f & args]
  (let [state (find-state (:states fsm) state-name)]
    (when-not state
      (throw (ex-info (str "no state " (pr-str state-name))
                      {:type  ::unknown-state
                       :state state-name})))
    (assoc-state fsm (assoc (apply f state args) :name state-name))))

(defn remove-states
  "Removes the states with the names, also substates, with their substates."
  [fsm state-names]
  (let [remove? (set state-names)]
    (letfn [(remove-from [states]
              (into []
                    (comp (remove (comp remove? :name))
                          (map (fn [s]
                                 (cond-> s
                                   (sequential? (:states s)) (update :states remove-from)))))
                    states))]
      (update fsm :states remove-from))))

(defn merge-states
  "Adds or replaces the states, see `assoc-state`."
  [fsm states]
  (reduce assoc-state fsm states))

(comment

  ;
  ; The FSM looks like this:
  ;

  (def FSM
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
     :state-path Any ;                                  Where the current state is in the value, default :state
     :match?     (fn [signal on] ... true/false) ;      Signal matching predicate
     ; The guard? and action! get the FSM, with the :signal, the :state (name
     ; of the current state), the :transition being taken and its target state
     ; as :to-state, and the :guard or :action data, and the value as the
     ; second argument:
     :guard?     (fn [{:keys [signal state transition to-state guard] :as fsm} value] ... true/false)
     :action!    (fn [{:keys [signal state transition to-state action] :as fsm} value] ... value)}) ; returns the new value
  )
