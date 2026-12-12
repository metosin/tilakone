(ns tilakone.malli
  "The shape of a tilakone FSM as Malli schemas. `validate-fsm` checks the shape,
  then the structure with `tilakone.core/validate`.

  `fsm-schema` builds the FSM schema with your own schemas for the parts that are
  your data: the value, guards, actions, state names and signals."
  (:require [malli.core :as m]
            [malli.error :as me]
            [tilakone.validation :as v]))


(def ^:private defaults
  {:value  :any
   :guard  :any
   :action :any
   :state  :any
   :signal :any})


(defn fsm-schema
  "Returns the Malli schema of an FSM. Options, each a Malli schema, default `:any`:

  - `:value`  the application value (`:value`)
  - `:guard`  a guard (an item of `:guards`)
  - `:action` an action (an item of `:actions`)
  - `:state`  a state name (`:name`, `:to` and the current `:state`)
  - `:signal` a signal matcher (`:on`); `tilakone.core/_` is always allowed

  For example:

      (fsm-schema {:value  [:map [:title :string]]
                   :guard  [:enum :has-title? :is-reviewer?]
                   :action [:enum :notify-reviewer]
                   :state  [:enum :draft :submitted :approved]})"
  ([] (fsm-schema {}))
  ([options]
   (let [{:keys [value guard action state signal]} (merge defaults options)
         guards-and-actions [:map
                             [:guards {:optional true} [:sequential guard]]
                             [:actions {:optional true} [:sequential action]]]
         transition         [:map
                             [:name {:optional true} :any]
                             [:desc {:optional true} :string]
                             [:to {:optional true} state]
                             [:on [:or [:= :tilakone.core/_] signal]]
                             [:guards {:optional true} [:sequential guard]]
                             [:actions {:optional true} [:sequential action]]]
         state-schema       [:map
                             [:name state]
                             [:desc {:optional true} :string]
                             [:transitions {:optional true} [:sequential transition]]
                             [:enter {:optional true} guards-and-actions]
                             [:stay {:optional true} guards-and-actions]
                             [:leave {:optional true} guards-and-actions]]]
     [:map
      [:states [:sequential state-schema]]
      [:state {:optional true} state]
      [:value {:optional true} value]
      [:match? {:optional true} fn?]
      [:guard? {:optional true} fn?]
      [:action! {:optional true} fn?]])))


(def FSM
  "The FSM schema with the default options: your data can be anything."
  (fsm-schema))


(def ^:private default-explainer (m/explainer FSM))


(defn validate-fsm
  "Checks the shape of the FSM against the FSM schema, then its structure with
  `tilakone.core/validate`. Throws an `ex-info` with `:type`
  `:tilakone.core/schema-error` (with the malli `:explain` and the humanized
  `:schema-errors`) or `:tilakone.core/invalid-fsm` (with the `:errors`).
  Returns the FSM if it's valid.

  Options:
  - `:schema` the FSM schema to use, e.g. from `fsm-schema`. Default `FSM`."
  ([fsm] (validate-fsm fsm {}))
  ([fsm {:keys [schema]}]
   (when-let [explain (if schema
                        (m/explain schema fsm)
                        (default-explainer fsm))]
     (throw (ex-info "FSM does not match schema"
                     {:type          :tilakone.core/schema-error
                      :schema-errors (me/humanize explain)
                      :explain       explain})))
   (v/validate! fsm)))
