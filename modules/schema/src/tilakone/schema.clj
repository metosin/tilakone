(ns tilakone.schema
  "Prismatic Schema schemas for tilakone FSMs. `create` returns a validation for
  the `:validation` option of `tilakone.core/compile`, `explain` and `validate`,
  like `reitit.coercion.schema/create`.

  Like with `tilakone.malli`, an FSM can describe its own data with schemas:
  `:guard-schema`, `:action-schema`, `:signal-schema` and `:value-schema` (also
  per state). Prismatic schemas are code, so such FSMs can't be stored as data;
  use `tilakone.malli` for that."
  (:require [schema.core :as s]
            [tilakone.core :as tk]
            [tilakone.util :as u]
            [tilakone.validation :as v]))

(def StateName s/Any)
(def TransitionName s/Any)
(def Action s/Any)
(def Matcher s/Any)
(def Guard s/Any)
(def Fn (s/pred fn? 'fn?))

(def ^:private schema-keys
  [:guard-schema :action-schema :signal-schema :value-schema])

(defn- options->schemas [{:keys [guard-schema action-schema]}]
  (let [guard              (or guard-schema Guard)
        action             (or action-schema Action)
        guards-and-actions {(s/optional-key :guards)  [guard]
                            (s/optional-key :actions) [action]
                            s/Keyword                 s/Any}
        transition         {(s/optional-key :name)    TransitionName
                            (s/optional-key :desc)    s/Str
                            (s/optional-key :to)      StateName
                            :on                       Matcher
                            (s/optional-key :guards)  [guard]
                            (s/optional-key :actions) [action]
                            s/Keyword                 s/Any}
        eventless          {(s/optional-key :name)    TransitionName
                            (s/optional-key :desc)    s/Str
                            :to                       StateName
                            (s/optional-key :guards)  [guard]
                            (s/optional-key :actions) [action]
                            s/Keyword                 s/Any}
        state-ref          (atom nil)
        state-schema       {:name                          StateName
                            (s/optional-key :desc)         s/Str
                            (s/optional-key :value-schema) s/Any
                            (s/optional-key :transitions)  [transition]
                            (s/optional-key :always)       [eventless]
                            (s/optional-key :enter)        guards-and-actions
                            (s/optional-key :stay)         guards-and-actions
                            (s/optional-key :leave)        guards-and-actions
                            (s/optional-key :type)         (s/enum :parallel :final)
                            (s/optional-key :done)         [eventless]
                            (s/optional-key :initial)      StateName
                            (s/optional-key :states)       [(s/recursive state-ref)]
                            s/Keyword                      s/Any}
        _                  (reset! state-ref state-schema)]
    {:guards-and-actions guards-and-actions
     :transition         transition
     :eventless          eventless
     :state              state-schema}))

(defn fsm-schema
  "Returns the Schema of an FSM. Options, each a schema, default `s/Any`:

  - `:guard-schema`  a guard (an item of `:guards`)
  - `:action-schema` an action (an item of `:actions`)

  `create` builds it from the FSM's own `:guard-schema` and `:action-schema`."
  ([] (fsm-schema {}))
  ([options]
   {:states                         [(:state (options->schemas options))]
    (s/optional-key :guard-schema)  s/Any
    (s/optional-key :action-schema) s/Any
    (s/optional-key :signal-schema) s/Any
    (s/optional-key :value-schema)  s/Any
    (s/optional-key :state-path)    s/Any
    (s/optional-key :get-state)     Fn
    (s/optional-key :set-state)     Fn
    (s/optional-key :match?)        Fn
    (s/optional-key :unhandled)     (s/enum :throw :ignore)
    (s/optional-key :guard?)        Fn
    (s/optional-key :action!)       Fn
    s/Keyword                       s/Any}))

(def GuardsAndActions (:guards-and-actions (options->schemas {})))
(def Transition (:transition (options->schemas {})))
(def EventlessTransition (:eventless (options->schemas {})))
(def State (:state (options->schemas {})))
(def FSM
  "The FSM schema with any guards and actions."
  (fsm-schema))

(defn- schemas [fsm defaults]
  (merge (select-keys defaults schema-keys)
         (select-keys fsm schema-keys)))

(defn- schema-error [message schema-errors]
  {:type          :tilakone.core/schema-error
   :message       message
   :schema-errors schema-errors})

(defn- value-checker
  "Checks a value against the FSM's `:value-schema` and its state's own
  `:value-schema`. Two map schemas are merged, so the state's keys replace the
  base's."
  [fsm base]
  (let [state-schemas (into {} (keep (fn [state] (when-let [schema (:value-schema state)]
                                                   [(:name state) schema])))
                            (u/all-states (:states fsm)))
        ; Indexes the states, without checking the FSM:
        fsm           (u/compile-fsm fsm)
        combine       (fn [base state-schema]
                        (cond
                          (nil? state-schema) base
                          (nil? base) state-schema
                          (and (map? base) (map? state-schema)) (merge base state-schema)
                          :else (s/both base state-schema)))
        ; With substates, the schemas of the states the value is in, from the top:
        checker       (memoize (fn [active-states]
                                 (s/checker (or (reduce (fn [schema state-name]
                                                          (combine schema (get state-schemas state-name)))
                                                        base
                                                        active-states)
                                                s/Any))))]
    (when (or base (seq state-schemas))
      (fn [value]
        (some->> ((checker (tk/active-states fsm value)) value)
                 (schema-error "value does not match the value schema of its state")
                 (vector))))))

(defn create
  "Returns a validation for the `:validation` option of `tilakone.core/compile`,
  `explain` and `validate`:

  - Checking the FSM: its shape must match `fsm-schema` with its own
    `:guard-schema` and `:action-schema` (`:tilakone.core/schema-error`, with
    the `:schema-errors`).
  - At runtime, in a compiled FSM: signals must match the FSM's
    `:signal-schema`, and the new value of `apply-signal` its new state's value
    schema: the FSM's `:value-schema` with the state's own merged on top.

  Options: defaults for the FSM's `:guard-schema`, `:action-schema`,
  `:signal-schema` and `:value-schema`. The FSM's own schemas take precedence."
  ([] (create {}))
  ([options]
   (let [checker (memoize (fn [s] (s/checker (fsm-schema s))))]
     (reify
       v/Validation
       (-validator [_] (fn [fsm] (nil? ((checker (schemas fsm options)) fsm))))
       (-explainer [_]
         (fn [fsm]
           (some->> ((checker (schemas fsm options)) fsm)
                    (schema-error "FSM does not match schema")
                    (vector))))

       v/Checks
       (-checks [_ fsm]
         (let [{:keys [signal-schema value-schema]} (schemas fsm options)]
           {:signal (when signal-schema
                      (let [checker (s/checker signal-schema)]
                        (fn [signal]
                          (some->> (checker signal)
                                   (schema-error "signal does not match the :signal-schema")
                                   (vector)))))
            :value  (value-checker fsm value-schema)}))))))
