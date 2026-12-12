(ns tilakone.malli
  "The shape of a tilakone FSM as Malli schemas. `create` returns a validation
  for the `:validation` option of `tilakone.core/compile`, `explain` and
  `validate`, like `reitit.coercion.malli/create`.

  `fsm-schema` builds the FSM schema with your own schemas for the parts that are
  your data: the value, guards, actions, state names and signals."
  (:require [malli.core :as m]
            [malli.error :as me]
            [tilakone.validation :as v]))


(def ^:private defaults
  {:guard  :any
   :action :any
   :state  :any
   :signal :any})


(defn fsm-schema
  "Returns the Malli schema of a machine. Options, each a Malli schema, default
  `:any`:

  - `:guard`  a guard (an item of `:guards`)
  - `:action` an action (an item of `:actions`)
  - `:state`  a state name (`:name` and `:to`)
  - `:signal` a signal matcher (`:on`); `tilakone.core/_` is always allowed

  For example:

      (fsm-schema {:guard  [:enum :has-title? :is-reviewer?]
                   :action [:enum :notify-reviewer]
                   :state  [:enum :draft :submitted :approved]})"
  ([] (fsm-schema {}))
  ([options]
   (let [{:keys [guard action state signal]} (merge defaults options)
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
      [:state-path {:optional true} :any]
      [:get-state {:optional true} fn?]
      [:set-state {:optional true} fn?]
      [:match? {:optional true} fn?]
      [:guard? {:optional true} fn?]
      [:action! {:optional true} fn?]])))


(def FSM
  "The FSM schema with the default options: your data can be anything."
  (fsm-schema))


(defn create
  "Returns a validation for the `:validation` option of `tilakone.core/compile`,
  `explain` and `validate`. It checks the FSM against the schema with Malli's
  fast validator, and explains it only when it's invalid, as one error with
  `:type` `:tilakone.core/schema-error`, the humanized `:schema-errors` and the
  malli `:explain`.

  Options:
  - `:schema` the FSM schema, e.g. from `fsm-schema`. Default: built with
    `fsm-schema` from the other options.
  - the options of `fsm-schema` (`:guard`, `:action`, `:state`,
    `:signal`). As Malli schemas are data, these can be stored together with
    the FSM definition, e.g. in a database:

      (tk/compile definition {:validation (create (:schema stored))})"
  ([] (create {}))
  ([{:keys [schema] :as options}]
   (let [schema    (or schema (fsm-schema (dissoc options :schema)))
         validator (m/validator schema)
         explainer (m/explainer schema)]
     (reify v/Validation
       (-validator [_] validator)
       (-explainer [_]
         (fn [fsm]
           (when-let [explain (explainer fsm)]
             [{:type          :tilakone.core/schema-error
               :message       "FSM does not match schema"
               :schema-errors (me/humanize explain)
               :explain       explain}])))))))
