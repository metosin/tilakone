(ns tilakone.malli
  "Malli schemas for tilakone FSMs. `create` returns a validation for the
  `:validation` option of `tilakone.core/compile`, `explain` and `validate`,
  like `reitit.coercion.malli/create`.

  An FSM definition can describe its own data with Malli schemas, stored as data
  with the rest of the definition:

  - `:guard-schema`, `:action-schema`: a guard and an action, checked with the
    shape of the FSM
  - `:signal-schema`: a signal, checked at runtime
  - `:value-schema`: the value, e.g. the entity the FSM controls, checked at
    runtime. Each state can have its own `:value-schema`, merged on top of the
    FSM's: what a value in that state must have."
  (:require [malli.core :as m]
            [malli.error :as me]
            [malli.util :as mu]
            [tilakone.core :as tk]
            [tilakone.registry :as registry]
            [tilakone.util :as u]
            [tilakone.validation :as v]))

(def ^:private schema-keys
  [:guard-schema :action-schema :signal-schema :value-schema])

(defn fsm-schema
  "Returns the Malli schema of an FSM. Options, each a Malli schema, default
  `:any`:

  - `:guard-schema`  a guard (an item of `:guards`)
  - `:action-schema` an action (an item of `:actions`)

  `create` builds it from the FSM's own `:guard-schema` and `:action-schema`."
  ([] (fsm-schema {}))
  ([{:keys [guard-schema action-schema]}]
   (let [guard              (or guard-schema :any)
         action             (or action-schema :any)
         guards-and-actions [:map
                             [:guards {:optional true} [:sequential guard]]
                             [:actions {:optional true} [:sequential action]]]
         transition         [:map
                             [:name {:optional true} :any]
                             [:desc {:optional true} :string]
                             [:to {:optional true} :any]
                             [:on :any]
                             [:guards {:optional true} [:sequential guard]]
                             [:actions {:optional true} [:sequential action]]]
         eventless          [:map
                             [:name {:optional true} :any]
                             [:desc {:optional true} :string]
                             [:to :any]
                             [:guards {:optional true} [:sequential guard]]
                             [:actions {:optional true} [:sequential action]]]
         state-schema       [:map
                             [:name :any]
                             [:desc {:optional true} :string]
                             [:value-schema {:optional true} :any]
                             [:transitions {:optional true} [:sequential transition]]
                             [:always {:optional true} [:sequential eventless]]
                             [:enter {:optional true} guards-and-actions]
                             [:stay {:optional true} guards-and-actions]
                             [:leave {:optional true} guards-and-actions]
                             [:type {:optional true} [:enum :parallel :final]]
                             [:done {:optional true} [:sequential eventless]]
                             [:initial {:optional true} :any]
                             [:states {:optional true} [:sequential [:ref ::state]]]]]
     [:map
      [:states [:sequential [:schema {:registry {::state state-schema}} [:ref ::state]]]]
      [:guard-schema {:optional true} :any]
      [:action-schema {:optional true} :any]
      [:signal-schema {:optional true} :any]
      [:value-schema {:optional true} :any]
      [:state-path {:optional true} :any]
      [:get-state {:optional true} fn?]
      [:set-state {:optional true} fn?]
      [:match? {:optional true} fn?]
      [:unhandled {:optional true} [:enum :throw :ignore]]
      [:guard? {:optional true} fn?]
      [:action! {:optional true} fn?]])))

(def FSM
  "The FSM schema with any guards and actions."
  (fsm-schema))

(defn- schemas
  "The FSM's own schemas, or the `create` options' as defaults."
  [fsm defaults]
  (merge (select-keys defaults schema-keys)
         (select-keys fsm schema-keys)))

(defn- combine
  "The state's value schema on top of the FSM's base."
  [base state-schema]
  (cond
    (nil? state-schema) base
    (nil? base) state-schema
    (and (= :map (m/type base)) (= :map (m/type state-schema))) (mu/merge base state-schema)
    :else [:and base state-schema]))

(defn- state-schema
  "The schema of a value in the state: the `inherited` schema (of the FSM and
  the state's ancestors) with the state's own `:value-schema` merged on top,
  and for a state with substates, a `:multi` on its current substate; for a
  parallel state, one for each region."
  [fsm state-name inherited]
  (let [state  (u/state fsm state-name)
        merged (combine inherited (some-> (:value-schema state) (m/schema)))]
    (cond
      (u/parallel? state)
      (into (if merged [:and merged] [:and])
            (for [region (:states state)]
              (state-schema fsm (:name region) nil)))

      (u/compound? state)
      (into [:multi {:dispatch (fn [value]
                                 (some #(when (= state-name (u/parent fsm %)) %)
                                       (tk/active-states fsm value)))}]
            (for [substate (:states state)]
              [(:name substate) (state-schema fsm (:name substate) merged)]))

      :else
      (or merged :any))))

(defn value-schema
  "Returns the Malli schema of the FSM's values, or `nil` if neither the FSM nor
  its states have a `:value-schema`: a `:multi` on the value's current state
  (read with `tilakone.core/current-state`), where each state's schema is the
  FSM's `:value-schema` with the state's own `:value-schema` merged on top.

      (value-schema {:value-schema [:map [:title :string]]
                     :states       [{:name :draft}
                                    {:name :in-review, :value-schema [:map [:amount pos-int?]]}]})
      ;=> [:multi {:dispatch ...}
      ;    [:draft [:map [:title :string]]]
      ;    [:in-review [:map [:title :string] [:amount pos-int?]]]]

  With substates, a state's schema is a `:multi` on its current substate, with
  the schemas merged from the top: a value in `{:awaiting-approval :pending}`
  matches the FSM's, the `:awaiting-approval` state's and the `:pending`
  state's schemas. A parallel state's schema is an `:and` of its regions'
  schemas, so the schema grows with the number of states, not with their
  combinations.

  Options: `:value-schema`, the base schema if the FSM has none, e.g. from code."
  ([fsm] (value-schema fsm nil))
  ([fsm options]
   (let [base (some-> (or (:value-schema fsm) (:value-schema options)) (m/schema))
         ; Indexes the states, without checking the FSM:
         fsm  (u/compile-fsm fsm)]
     (when (or base (some :value-schema (u/all-states (:states fsm))))
       (into [:multi {:dispatch (fn [value] (first (tk/active-states fsm value)))}]
             (for [state (:states fsm)]
               [(:name state) (state-schema fsm (:name state) base)]))))))

(defn registry-schemas
  "The `:guard-schema` and `:action-schema` of a `tilakone.registry` registry:
  a `:multi` on the registry's dispatch, with each entry's `:schema`, or
  `:any` for an entry without one. For the options of `create`:

      (registry/compile fsm registry {:validation (tkm/create (tkm/registry-schemas registry))})

  The schemas check the shape of known guards and actions only, and accept
  any other name: `tilakone.registry/validation` reports unknown names, with
  where they are. Options:

  - `:closed?`: reject names that aren't in the registry, e.g. to check an
    FSM without the registry's validation. Default `false`."
  ([registry] (registry-schemas registry nil))
  ([registry {:keys [closed?]}]
   (into {}
         (for [[kind k] [[:guards :guard-schema] [:actions :action-schema]]
               :let [entries (get registry kind)]
               :when (seq entries)]
           [k (cond-> (into [:multi {:dispatch (registry/dispatch registry kind)}]
                            (for [[entry-name {:keys [schema]}] entries]
                              [entry-name (or schema :any)]))
                (not closed?) (conj [::m/default :any]))]))))

(defn- schema-error [message explain]
  {:type          :tilakone.core/schema-error
   :message       message
   :schema-errors (me/humanize explain)
   :explain       explain})

(defn- invalid-schemas
  "The schemas stored in the FSM must be valid Malli schemas."
  [fsm]
  (seq
   (for [[where schema] (concat (for [k schema-keys :when (contains? fsm k)] [[k] (get fsm k)])
                                (for [state (u/all-states (:states fsm)) :when (map? state) :when (contains? state :value-schema)]
                                  [[:states (:name state) :value-schema] (:value-schema state)]))
         :let [error (try (m/schema schema) nil
                          (catch #?(:clj Exception :cljs :default) e (ex-message e)))]
         :when error]
     {:type    :tilakone.core/invalid-schema
      :message (str (pr-str where) " is not a valid Malli schema: " error)
      :at      where})))

(defn create
  "Returns a validation for the `:validation` option of `tilakone.core/compile`,
  `explain` and `validate`:

  - Checking the FSM: the schemas it stores must be valid Malli schemas
    (`:tilakone.core/invalid-schema`), and its shape must match `fsm-schema`
    with its own `:guard-schema` and `:action-schema`
    (`:tilakone.core/schema-error`, with the humanized `:schema-errors` and the
    malli `:explain`). Malli's fast validator is used, and the explainer only
    when the FSM is invalid.
  - At runtime, in a compiled FSM: signals must match the FSM's
    `:signal-schema`, and the new value of `apply-signal` its new state's value
    schema (see `value-schema`).

  Options: defaults for the FSM's `:guard-schema`, `:action-schema`,
  `:signal-schema` and `:value-schema`, e.g. from code. The FSM's own schemas
  take precedence."
  ([] (create {}))
  ([options]
   (let [explainer (memoize (fn [s] (m/explainer (fsm-schema s))))
         validator (memoize (fn [s] (m/validator (fsm-schema s))))]
     (reify
       v/Validation
       (-validator [_]
         (fn [fsm]
           (and (not (invalid-schemas fsm))
                ((validator (schemas fsm options)) fsm))))
       (-explainer [_]
         (fn [fsm]
           (or (invalid-schemas fsm)
               (when-let [explain ((explainer (schemas fsm options)) fsm)]
                 [(schema-error "FSM does not match schema" explain)]))))

       v/Checks
       (-checks [_ fsm]
         (let [{:keys [signal-schema]} (schemas fsm options)
               value                   (value-schema fsm options)]
           {:signal (when signal-schema
                      (let [explainer (m/explainer signal-schema)]
                        (fn [signal]
                          (some->> (explainer signal) (schema-error "signal does not match the :signal-schema") (vector)))))
            :value  (when value
                      (let [explainer (m/explainer value)]
                        (fn [value]
                          (some->> (explainer value) (schema-error "value does not match the value schema of its state") (vector)))))}))))))
