(ns tilakone.malli
  "Malli schemas for tilakone state machines. `create` returns a validation for
  the `:validation` option of `tilakone.core/compile`, `explain` and `validate`,
  like `reitit.coercion.malli/create`.

  A machine definition can describe its own data with Malli schemas, stored as
  data with the rest of the definition:

  - `:guard-schema`, `:action-schema`: a guard and an action, checked with the
    shape of the machine
  - `:signal-schema`: a signal, checked at runtime
  - `:value-schema`: the value, e.g. the entity the machine controls, checked at
    runtime. Each state can have its own `:value-schema`, merged on top of the
    machine's: what a value in that state must have.

  Needs `metosin/malli` (tested with 0.20.4), which tilakone doesn't depend on:
  add it to your project."
  (:require [malli.core :as m]
            [malli.error :as me]
            [malli.util :as mu]
            [tilakone.core :as tk]
            [tilakone.registry :as registry]
            [tilakone.util :as u]
            [tilakone.validation :as v]))

(def ^:private schema-keys
  [:guard-schema :action-schema :signal-schema :value-schema])

(defn machine-schema
  "Returns the Malli schema of a machine. Options, each a Malli schema, default
  `:any`:

  - `:guard-schema`  a guard (an item of `:guards`)
  - `:action-schema` an action (an item of `:actions`)

  `create` builds it from the machine's own `:guard-schema` and
  `:action-schema`."
  ([] (machine-schema {}))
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
      [:initial {:optional true} :any]
      [:validation {:optional true} :any]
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

(def Machine
  "The machine schema with any guards and actions."
  (machine-schema))

(defn- schemas
  "The machine's own schemas, or the `create` options' as defaults."
  [machine defaults]
  (merge (select-keys defaults schema-keys)
         (select-keys machine schema-keys)))

(defn- combine
  "The state's value schema on top of the machine's base."
  [base state-schema]
  (cond
    (nil? state-schema) base
    (nil? base) state-schema
    (and (= :map (m/type base)) (= :map (m/type state-schema))) (mu/merge base state-schema)
    :else [:and base state-schema]))

(defn- state-schema
  "The schema of a value in the state: the `inherited` schema (of the machine
  and the state's ancestors) with the state's own `:value-schema` merged on top,
  and for a state with substates, a `:multi` on its current substate; for a
  parallel state, one for each region."
  [machine state-name inherited]
  (let [state  (u/state machine state-name)
        merged (combine inherited (some-> (:value-schema state) (m/schema)))]
    (cond
      (u/parallel? state)
      (into (if merged [:and merged] [:and])
            (for [region (:states state)]
              (state-schema machine (:name region) nil)))

      (u/compound? state)
      (into [:multi {:dispatch (fn [value]
                                 (some #(when (= state-name (u/parent machine %)) %)
                                       (tk/active-states machine value)))}]
            (for [substate (:states state)]
              [(:name substate) (state-schema machine (:name substate) merged)]))

      :else
      (or merged :any))))

(defn value-schema
  "Returns the Malli schema of the machine's values, or `nil` if neither the
  machine nor its states have a `:value-schema`: a `:multi` on the value's
  current state (read with `tilakone.core/current-state`), where each state's
  schema is the machine's `:value-schema` with the state's own `:value-schema`
  merged on top.

      (value-schema {:value-schema [:map [:title :string]]
                     :states       [{:name :draft}
                                    {:name :in-review, :value-schema [:map [:amount pos-int?]]}]})
      ;=> [:multi {:dispatch ...}
      ;    [:draft [:map [:title :string]]]
      ;    [:in-review [:map [:title :string] [:amount pos-int?]]]]

  With substates, a state's schema is a `:multi` on its current substate, with
  the schemas merged from the top: a value in `{:awaiting-approval :pending}`
  matches the machine's, the `:awaiting-approval` state's and the `:pending`
  state's schemas. A parallel state's schema is an `:and` of its regions'
  schemas, so the schema grows with the number of states, not with their
  combinations.

  Options: `:value-schema`, the base schema if the machine has none, e.g. from
  code."
  ([machine] (value-schema machine nil))
  ([machine options]
   (let [base (some-> (or (:value-schema machine) (:value-schema options)) (m/schema))
         ; Indexes the states, without checking the machine:
         machine (u/compile-machine machine)]
     (when (or base (some :value-schema (u/all-states (:states machine))))
       (into [:multi {:dispatch (fn [value] (first (tk/active-states machine value)))}]
             (for [state (:states machine)]
               [(:name state) (state-schema machine (:name state) base)]))))))

(defn registry-schemas
  "The `:guard-schema` and `:action-schema` of a `tilakone.registry` registry:
  a `:multi` on the registry's dispatch, with each entry's `:schema`, or
  `:any` for an entry without one. For the options of `create`:

      (registry/compile machine registry {:validation (tkm/create (tkm/registry-schemas registry))})

  The schemas check the shape of known guards and actions only, and accept
  any other name: `tilakone.registry/validation` reports unknown names, with
  where they are. Options:

  - `:closed?`: reject names that aren't in the registry, e.g. to check an
    machine without the registry's validation. Default `false`."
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
  "The schemas stored in the machine must be valid Malli schemas."
  [machine]
  (seq
   (for [[where schema] (concat (for [k schema-keys :when (contains? machine k)] [[k] (get machine k)])
                                (for [state (u/all-states (:states machine)) :when (map? state) :when (contains? state :value-schema)]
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

  - Checking the machine: the schemas it stores must be valid Malli schemas
    (`:tilakone.core/invalid-schema`), and its shape must match `machine-schema`
    with its own `:guard-schema` and `:action-schema`
    (`:tilakone.core/schema-error`, with the humanized `:schema-errors` and the
    malli `:explain`). Malli's fast validator is used, and the explainer only
    when the machine is invalid.
  - At runtime, in a compiled machine: signals must match the machine's
    `:signal-schema`, and the new value of `apply-signal` its new state's value
    schema (see `value-schema`).

  Options: defaults for the machine's `:guard-schema`, `:action-schema`,
  `:signal-schema` and `:value-schema`, e.g. from code. The machine's own
  schemas take precedence."
  ([] (create {}))
  ([options]
   (let [explainer (memoize (fn [s] (m/explainer (machine-schema s))))
         validator (memoize (fn [s] (m/validator (machine-schema s))))]
     (reify
       v/Validation
       (-validator [_]
         (fn [machine]
           (and (not (invalid-schemas machine))
                ((validator (schemas machine options)) machine))))
       (-explainer [_]
         (fn [machine]
           (or (invalid-schemas machine)
               (when-let [explain ((explainer (schemas machine options)) machine)]
                 [(schema-error "state machine does not match schema" explain)]))))

       v/Checks
       (-checks [_ machine]
         (let [{:keys [signal-schema]} (schemas machine options)
               value                   (value-schema machine options)]
           {:signal (when signal-schema
                      (let [explainer (m/explainer signal-schema)]
                        (fn [signal]
                          (some->> (explainer signal) (schema-error "signal does not match the :signal-schema") (vector)))))
            :value  (when value
                      (let [explainer (m/explainer value)]
                        (fn [value]
                          (some->> (explainer value) (schema-error "value does not match the value schema of its state") (vector)))))}))))))
