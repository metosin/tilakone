(ns tilakone.schema
  "The shape of a tilakone FSM as Prismatic Schema schemas. `validate-fsm` checks
  the shape, then the structure with `tilakone.core/validate`.

  `fsm-schema` builds the FSM schema with your own schemas for the parts that are
  your data: the value, guards, actions, state names and signals."
  (:require [schema.core :as s]
            [tilakone.validation :as v]))


(def StateName s/Any)
(def TransitionName s/Any)
(def Action s/Any)
(def Matcher s/Any)
(def Guard s/Any)
(def Fn (s/pred fn? 'fn?))


(def ^:private defaults
  {:value  s/Any
   :guard  Guard
   :action Action
   :state  StateName
   :signal Matcher})


(defn- options->schemas [options]
  (let [{:keys [guard action state signal]} (merge defaults options)
        guards-and-actions {(s/optional-key :guards)  [guard]
                            (s/optional-key :actions) [action]
                            s/Keyword                 s/Any}
        transition         {(s/optional-key :name)    TransitionName
                            (s/optional-key :desc)    s/Str
                            (s/optional-key :to)      state
                            :on                       (s/conditional
                                                        #(= :tilakone.core/_ %) (s/eq :tilakone.core/_)
                                                        :else signal)
                            (s/optional-key :guards)  [guard]
                            (s/optional-key :actions) [action]
                            s/Keyword                 s/Any}
        state-schema       {:name                         state
                            (s/optional-key :desc)        s/Str
                            (s/optional-key :transitions) [transition]
                            (s/optional-key :enter)       guards-and-actions
                            (s/optional-key :stay)        guards-and-actions
                            (s/optional-key :leave)       guards-and-actions
                            s/Keyword                     s/Any}]
    {:guards-and-actions guards-and-actions
     :transition         transition
     :state              state-schema}))


(defn fsm-schema
  "Returns the Schema of an FSM. Options, each a schema, default `s/Any`:

  - `:value`  the application value (`:value`)
  - `:guard`  a guard (an item of `:guards`)
  - `:action` an action (an item of `:actions`)
  - `:state`  a state name (`:name`, `:to` and the current `:state`)
  - `:signal` a signal matcher (`:on`); `tilakone.core/_` is always allowed

  For example:

      (fsm-schema {:value  {:title s/Str}
                   :guard  (s/enum :has-title? :is-reviewer?)
                   :action (s/enum :notify-reviewer)
                   :state  (s/enum :draft :submitted :approved)})"
  ([] (fsm-schema {}))
  ([options]
   (let [{:keys [value state]} (merge defaults options)]
     {:states                   [(:state (options->schemas options))]
      (s/optional-key :state)   state
      (s/optional-key :value)   value
      (s/optional-key :match?)  Fn
      (s/optional-key :guard?)  Fn
      (s/optional-key :action!) Fn
      s/Keyword                 s/Any})))


(def GuardsAndActions (:guards-and-actions (options->schemas {})))
(def Transition (:transition (options->schemas {})))
(def State (:state (options->schemas {})))
(def FSM
  "The FSM schema with the default options: your data can be anything."
  (fsm-schema))


(defn validator
  "Returns a function that checks the shape of an FSM against the schema
  (default `FSM`, e.g. from `fsm-schema`), and throws an `ex-info` with `:type`
  `:tilakone.core/schema-error` (and the `:schema-errors`) if it doesn't match.
  Returns the FSM if it does.

  Use it as the `:validate` option of `tilakone.core/compile`:

      (tk/compile definition {:validate (validator my-fsm-schema)})"
  ([] (validator FSM))
  ([schema]
   (let [checker (s/checker schema)]
     (fn [fsm]
       (when-let [schema-errors (checker fsm)]
         (throw (ex-info "FSM does not match schema"
                         {:type          :tilakone.core/schema-error
                          :schema-errors schema-errors})))
       fsm))))


(def ^:private default-validator (validator))


(defn validate-fsm
  "Checks the shape of the FSM (see `validator`), then its structure with
  `tilakone.core/validate`, without compiling it. Throws an `ex-info` with
  `:type` `:tilakone.core/schema-error` or `:tilakone.core/invalid-fsm` (with the
  `:errors`). Returns the FSM if it's valid. Useful to check a definition before
  storing it; to check while compiling, use `validator` with `tilakone.core/compile`.

  Options:
  - `:schema` the FSM schema to use, e.g. from `fsm-schema`. Default `FSM`."
  ([fsm] (validate-fsm fsm {}))
  ([fsm {:keys [schema]}]
   ((if schema (validator schema) default-validator) fsm)
   (v/validate! fsm)))
