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


(defn validator
  "Returns a function that checks the shape of an FSM against the schema
  (default `FSM`, e.g. from `fsm-schema`), and throws an `ex-info` with `:type`
  `:tilakone.core/schema-error` (with the malli `:explain` and the humanized
  `:schema-errors`) if it doesn't match. Returns the FSM if it does.

  Use it as the `:validate` option of `tilakone.core/compile`:

      (tk/compile definition {:validate (validator my-fsm-schema)})"
  ([] (validator FSM))
  ([schema]
   (let [explainer (m/explainer schema)]
     (fn [fsm]
       (when-let [explain (explainer fsm)]
         (throw (ex-info "FSM does not match schema"
                         {:type          :tilakone.core/schema-error
                          :schema-errors (me/humanize explain)
                          :explain       explain})))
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
