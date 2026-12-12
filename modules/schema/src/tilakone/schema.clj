(ns tilakone.schema
  "The shape of a tilakone FSM as Prismatic Schema schemas. `validate-fsm` checks
  the shape, then the structure with `tilakone.core/validate`."
  (:require [schema.core :as s :refer [defschema]]
            [tilakone.validation :as v]))


(def StateName s/Any)
(def TransitionName s/Any)
(def Action s/Any)
(def Matcher s/Any)
(def Guard s/Any)
(def Fn (s/pred fn? 'fn?))


(defschema GuardsAndActions {(s/optional-key :guards)  [Guard]
                             (s/optional-key :actions) [Action]
                             s/Keyword                 s/Any})


(defschema Transition {(s/optional-key :name)    TransitionName
                       (s/optional-key :desc)    s/Str
                       (s/optional-key :to)      StateName
                       :on                       Matcher
                       (s/optional-key :guards)  [Guard]
                       (s/optional-key :actions) [Action]
                       s/Keyword                 s/Any})


(defschema State {:name                         StateName
                  (s/optional-key :desc)        s/Str
                  (s/optional-key :transitions) [Transition]
                  (s/optional-key :enter)       GuardsAndActions
                  (s/optional-key :stay)        GuardsAndActions
                  (s/optional-key :leave)       GuardsAndActions
                  s/Keyword                     s/Any})


(defschema FSM {:states                   [State]
                (s/optional-key :state)   StateName
                (s/optional-key :value)   s/Any
                (s/optional-key :match?)  Fn
                (s/optional-key :guard?)  Fn
                (s/optional-key :action!) Fn
                s/Keyword                 s/Any})


(def ^:private fsm-checker (s/checker FSM))


(defn validate-fsm
  "Checks the shape of the FSM against the `FSM` schema, then its structure with
  `tilakone.core/validate`. Throws an `ex-info` with `:type`
  `:tilakone.core/schema-error` (and the `:schema-errors`) or
  `:tilakone.core/invalid-fsm` (and the `:errors`). Returns the FSM if it's
  valid."
  [fsm]
  (when-let [schema-errors (fsm-checker fsm)]
    (throw (ex-info "FSM does not match schema"
                    {:type          :tilakone.core/schema-error
                     :schema-errors schema-errors})))
  (v/validate! fsm))
