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
  - `:get-state`, `:set-state`: functions `(fn [value] state)` and
    `(fn [value state] value)`, for anything a path can't express. They take
    precedence over `:state-path`.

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

  `explain`, `validate`, `apply-signal`, `apply-guards` and `transfers-to` take
  the same options as an optional last argument."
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
    (get-state value)
    (get-in value (state-path fsm))))

(defn- set-state [fsm value state]
  (if-let [set-state (:set-state fsm)]
    (set-state value state)
    (assoc-in value (state-path fsm) state)))

;;
;; Substates: a state can have its own states in `:states`, and an `:initial`
;; one (default the first). The current state is then a map from the state to
;; its current substate, e.g. `{:awaiting-approval :pending}`, or deeper
;; `{:awaiting-approval {:quorum :collecting}}`. A state without substates is
;; just its name, as without substates. Names are unique in the whole FSM.
;;

(defn- path->state
  "`[:a :b :c]` => `{:a {:b :c}}`, `[:a]` => `:a`."
  [path]
  (reduce (fn [state parent] {parent state})
          (peek path)
          (rseq (pop path))))

(defn- state->path [fsm state]
  ; A map is a state name if the FSM has a state with that name:
  (loop [path [], state state]
    (if (and (map? state) (= 1 (count state)) (not (u/state fsm state)))
      (let [[parent child] (first state)]
        (recur (conj path parent) child))
      (conj path state))))

(defn- resolve-state
  "The active states of the state, from the top, or a keyword telling why it
  can't be resolved."
  [fsm state]
  (let [path       (state->path fsm state)
        state-name (peek path)]
    (cond
      (not= path (u/path fsm state-name)) ::unknown-state
      (u/compound? (u/state fsm state-name)) ::compound-state
      :else path)))

(defn active-states
  "The names of the value's active states: its current state and the states
  it's in, from the top, e.g. `[:awaiting-approval :pending]`, or `nil` if the
  current state isn't defined in the FSM. The `options` are given to `compile`."
  ([fsm value] (active-states fsm value nil))
  ([fsm value options]
   (let [fsm    (compile fsm options)
         result (resolve-state fsm (current-state fsm value))]
     (when (vector? result) result))))

(defn in-state?
  "`true` if the value is in the state: its current state is the state, or a
  substate of it. The `options` are given to `compile`."
  ([fsm value state-name] (in-state? fsm value state-name nil))
  ([fsm value state-name options]
   (boolean (some #{state-name} (active-states fsm value options)))))

(defn state->leaves
  "The names of the innermost active states of the current state, as a set,
  e.g. `#{:pending}` for `{:awaiting-approval :pending}`. With `leaves->state`,
  for storing the current state another way, see `:get-state` and `:set-state`."
  [fsm state]
  (let [fsm    (compile fsm)
        result (resolve-state fsm state)]
    (when (vector? result) #{(peek result)})))

(defn leaves->state
  "The current state from the names of its innermost active states, see
  `state->leaves`."
  [fsm leaves]
  (let [fsm (compile fsm)]
    (when-let [path (u/path fsm (first leaves))]
      (path->state path))))

(defn- context
  "The internal view of a compiled FSM and a value: the FSM with the name of
  the current, innermost `:state` and the `:value`."
  [fsm value]
  (let [state  (current-state fsm value)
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
      (assoc fsm :state (peek result) :value value))))

;;
;; Runtime checks, if the FSM was compiled with a `:validation` that has them:
;;

(defn- signal-errors [fsm signal]
  (when-let [check (:signal (u/checks fsm))]
    (seq (check signal))))

(defn- check-signal! [fsm signal]
  (when-let [errors (signal-errors fsm signal)]
    (throw (ex-info (str "invalid signal: " (pr-str signal))
                    {:type   ::invalid-signal
                     :signal signal
                     :errors (vec errors)}))))

(defn- check-value! [fsm value state-name]
  (when-let [check (:value (u/checks fsm))]
    (when-let [errors (seq (check value))]
      (throw (ex-info (str "invalid value in state " (pr-str state-name))
                      {:type   ::invalid-value
                       :state  state-name
                       :errors (vec errors)})))))

;;
;; Signals:
;;

(defn transition
  "Applies the signal to the value, and returns what happened:

      {:value      <the new value>
       :signal     <the signal>
       :from       <the name of the state before>
       :to         <the name of the state after>
       :transition <the transition map that was taken>}

  E.g. to record the transition in the value's history. `apply-signal` returns
  just the `:value`. The `options` are given to `compile`.

  Throws if no transition matches the signal (`:tilakone.core/missing-transition`),
  if the guards reject every matching transition
  (`:tilakone.core/rejected-by-guard`), or if the value's current state isn't
  defined (`:tilakone.core/unknown-state`). With the runtime checks of a
  `:validation` (see `compile`), also if the signal doesn't match the FSM's
  `:signal-schema` (`:tilakone.core/invalid-signal`), or the new value doesn't
  match its new state's value schema (`:tilakone.core/invalid-value`): then no
  new value is returned."
  ([fsm value signal] (transition fsm value signal nil))
  ([fsm value signal options]
   (let [fsm                         (compile fsm options)
         _                           (check-signal! fsm signal)
         ctx                         (context fsm value)
         {:keys [source transition]} (u/select-transition ctx signal)
         to-state                    (path->state (u/path fsm (:to (u/transition-plan ctx source transition))))
         value'                      (set-state fsm (u/apply-actions ctx signal source transition) to-state)]
     (check-value! fsm value' to-state)
     {:value      value'
      :signal     signal
      :from       (current-state fsm value)
      :to         to-state
      :transition transition})))

(defn apply-signal
  "Applies the signal to the value, and returns the new value: as updated by the
  actions, with the new state. See `transition` for what it throws. The
  `options` are given to `compile`."
  ([fsm value signal] (apply-signal fsm value signal nil))
  ([fsm value signal options]
   (:value (transition fsm value signal options))))

(defn apply-guards
  "Resolves all transitions from the value's current state that match the
  signal, and returns a seq of tuples of `[transition guard-results]`, where
  `guard-results` is a seq of results reported by guards, each result is a map
  with `:allow?` (boolean indicating guard verdict), `:guard` (the guard data),
  and `:result` (the return value of guard, or an exception). The `options` are
  given to `compile`."
  ([fsm value signal] (apply-guards fsm value signal nil))
  ([fsm value signal options]
   (let [ctx (context (compile fsm options) value)]
     (->> (u/candidates ctx signal)
          (map (fn [{:keys [source transition]}]
                 [transition (u/apply-guards ctx signal source transition)]))))))

(defn transfers-to
  "Returns the name of the state the signal would transfer the value to if
  applied, or `nil` if the signal is not allowed: no transition matches it, the
  guards reject them, or it doesn't match the FSM's `:signal-schema` (with the
  runtime checks of a `:validation`). The `options` are given to `compile`."
  ([fsm value signal] (transfers-to fsm value signal nil))
  ([fsm value signal options]
   (let [fsm (compile fsm options)]
     (when-not (signal-errors fsm signal)
       (let [ctx (context fsm value)]
         (when-let [{:keys [source transition]}
                    (->> (u/candidates ctx signal)
                         (u/find-first (fn [{:keys [source transition]}]
                                         (every? :allow? (u/apply-guards ctx signal source transition)))))]
           (path->state (u/path fsm (:to (u/transition-plan ctx source transition))))))))))

;;
;; Queries:
;;

(defn transitions
  "The transitions of the value's current state, whether their guards allow
  them or not. With substates, the transitions of the innermost state first,
  then its parent's, up to the top. The `options` are given to `compile`."
  ([fsm value] (transitions fsm value nil))
  ([fsm value options]
   (let [ctx (context (compile fsm options) value)]
     (->> (u/path ctx (:state ctx))
          (rseq)
          (mapcat #(:transitions (u/state ctx %)))
          (vec)))))

(defn allowed-signals
  "Returns the signals of `candidates` that would be allowed for the value now,
  see `transfers-to`. E.g. to decide which actions to offer a user, given the
  signals the user could send:

      (allowed-signals fsm document [{:type :approve, :by user}
                                     {:type :reject, :by user}])

  The candidates come from the caller, as signals can be any data, and a
  transition's `:on` can match many signals (`tilakone.core/_`, a custom
  `:match?`). The `options` are given to `compile`."
  ([fsm value candidates] (allowed-signals fsm value candidates nil))
  ([fsm value candidates options]
   (let [fsm (compile fsm options)]
     (filterv #(some? (transfers-to fsm value %)) candidates))))

;;
;; Building variants of a definition, e.g. a customer's version of a default
;; process. These change `:states`, so the FSM is compiled again on its next use.
;;

(defn assoc-state
  "Adds the state to the FSM, or replaces the state with the same `:name`,
  keeping its position."
  [fsm state]
  (let [states (:states fsm)
        i      (first (keep-indexed (fn [i s] (when (= (:name s) (:name state)) i)) states))]
    (assoc fsm :states (if i
                         (assoc (vec states) i state)
                         (conj (vec states) state)))))

(defn update-state
  "Updates the state with the name with `(apply f state args)`, keeping its
  position. Throws if there's no such state."
  [fsm state-name f & args]
  (let [state (some #(when (= state-name (:name %)) %) (:states fsm))]
    (when-not state
      (throw (ex-info (str "no state " (pr-str state-name))
                      {:type  ::unknown-state
                       :state state-name})))
    (assoc-state fsm (assoc (apply f state args) :name state-name))))

(defn remove-states
  "Removes the states with the names."
  [fsm state-names]
  (let [remove? (set state-names)]
    (update fsm :states #(into [] (remove (comp remove? :name)) %))))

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
                                 :actions [Action]}}]
     :state-path Any ;                                  Where the current state is in the value, default :state
     :match?     (fn [signal on] ... true/false) ;      Signal matching predicate
     ; The guard? and action! get the FSM, with the :signal, the :state (name
     ; of the current state), the :transition being taken and its target state
     ; as :to-state, and the :guard or :action data, and the value as the
     ; second argument:
     :guard?     (fn [{:keys [signal state transition to-state guard] :as fsm} value] ... true/false)
     :action!    (fn [{:keys [signal state transition to-state action] :as fsm} value] ... value)}) ; returns the new value
  )
