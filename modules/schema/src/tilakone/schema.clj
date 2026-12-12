(ns tilakone.schema
  "The shape of a tilakone FSM as Prismatic Schema schemas. `explainer` checks an
  FSM against them, for the `:explain` option of `tilakone.core/explain` and
  `tilakone.core/compile`.

  `fsm-schema` builds the FSM schema with your own schemas for the parts that are
  your data: the value, guards, actions, state names and signals."
  (:require [schema.core :as s]))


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


(defn explainer
  "Returns a function that checks the shape of an FSM against the schema
  (default `FSM`, e.g. from `fsm-schema`), and returns `nil` if it matches, or
  a seq of one error with `:type` `:tilakone.core/schema-error` and the
  `:schema-errors`.

  Use it as the `:explain` option of `tilakone.core/explain` or
  `tilakone.core/compile`:

      (tk/explain definition {:explain (explainer my-fsm-schema)})"
  ([] (explainer FSM))
  ([schema]
   (let [checker (s/checker schema)]
     (fn [fsm]
       (when-let [schema-errors (checker fsm)]
         [{:type          :tilakone.core/schema-error
           :message       "FSM does not match schema"
           :schema-errors schema-errors}])))))
