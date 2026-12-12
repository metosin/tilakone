(ns tilakone.malli
  "The shape of a tilakone FSM as Malli schemas. `explainer` checks an FSM
  against them, for the `:explain` option of `tilakone.core/explain` and
  `tilakone.core/compile`.

  `fsm-schema` builds the FSM schema with your own schemas for the parts that are
  your data: the value, guards, actions, state names and signals."
  (:require [malli.core :as m]
            [malli.error :as me]))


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


(defn explainer
  "Returns a function that checks the shape of an FSM against the schema
  (default `FSM`, e.g. from `fsm-schema`), and returns `nil` if it matches, or
  a seq of one error with `:type` `:tilakone.core/schema-error`, the humanized
  `:schema-errors` and the malli `:explain`.

  Use it as the `:explain` option of `tilakone.core/explain` or
  `tilakone.core/compile`:

      (tk/explain definition {:explain (explainer my-fsm-schema)})"
  ([] (explainer FSM))
  ([schema]
   (let [explainer (m/explainer schema)]
     (fn [fsm]
       (when-let [explain (explainer fsm)]
         [{:type          :tilakone.core/schema-error
           :message       "FSM does not match schema"
           :schema-errors (me/humanize explain)
           :explain       explain}])))))
