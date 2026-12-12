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


(def ^:private default-checker (s/checker FSM))


(defn validate-fsm
  "Checks the shape of the FSM against the FSM schema, then its structure with
  `tilakone.core/validate`. Throws an `ex-info` with `:type`
  `:tilakone.core/schema-error` (and the `:schema-errors`) or
  `:tilakone.core/invalid-fsm` (and the `:errors`). Returns the FSM if it's
  valid.

  Options:
  - `:schema` the FSM schema to use, e.g. from `fsm-schema`. Default `FSM`."
  ([fsm] (validate-fsm fsm {}))
  ([fsm {:keys [schema]}]
   (when-let [schema-errors (if schema
                              (s/check schema fsm)
                              (default-checker fsm))]
     (throw (ex-info "FSM does not match schema"
                     {:type          :tilakone.core/schema-error
                      :schema-errors schema-errors})))
   (v/validate! fsm)))
