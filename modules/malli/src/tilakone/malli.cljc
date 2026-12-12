(ns tilakone.malli
  "The shape of a tilakone FSM as Malli schemas. `validate-fsm` checks the shape,
  then the structure with `tilakone.core/validate`."
  (:require [malli.core :as m]
            [malli.error :as me]
            [tilakone.validation :as v]))


(def GuardsAndActions
  [:map
   [:guards {:optional true} [:sequential :any]]
   [:actions {:optional true} [:sequential :any]]])


(def Transition
  [:map
   [:name {:optional true} :any]
   [:desc {:optional true} :string]
   [:to {:optional true} :any]
   [:on :any]
   [:guards {:optional true} [:sequential :any]]
   [:actions {:optional true} [:sequential :any]]])


(def State
  [:map
   [:name :any]
   [:desc {:optional true} :string]
   [:transitions {:optional true} [:sequential Transition]]
   [:enter {:optional true} GuardsAndActions]
   [:stay {:optional true} GuardsAndActions]
   [:leave {:optional true} GuardsAndActions]])


(def FSM
  [:map
   [:states [:sequential State]]
   [:state {:optional true} :any]
   [:value {:optional true} :any]
   [:match? {:optional true} fn?]
   [:guard? {:optional true} fn?]
   [:action! {:optional true} fn?]])


(def ^:private explainer (m/explainer FSM))


(defn validate-fsm
  "Checks the shape of the FSM against the `FSM` schema, then its structure with
  `tilakone.core/validate`. Throws an `ex-info` with `:type`
  `:tilakone.core/schema-error` (with the malli `:explain` and the humanized
  `:schema-errors`) or `:tilakone.core/invalid-fsm` (with the `:errors`).
  Returns the FSM if it's valid."
  [fsm]
  (when-let [explain (explainer fsm)]
    (throw (ex-info "FSM does not match schema"
                    {:type          :tilakone.core/schema-error
                     :schema-errors (me/humanize explain)
                     :explain       explain})))
  (v/validate! fsm))
