(ns tilakone.malli-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is testing]]
            [malli.core :as m]
            [matcher-combinators.test]
            [tilakone.core :as tk]
            [tilakone.fixtures :as f]
            [tilakone.malli :as tkm]
            [tilakone.registry :as registry]
            [tilakone.validation :as v])
  #?(:clj (:import (clojure.lang ExceptionInfo))))

(def shape-invalid-in-invalid
  "State machines in f/invalid that don't match the schema already."
  #{"states not a vector" "state without name" "transition without :on" "transitions not a vector"
    "eventless guards not a vector" ":enter not a map"})

(defn- map-keys
  "The keys of a `:map` schema form, and its entries' schemas by key."
  [form]
  [(mapv first (rest form)) (into {} (map (juxt first peek)) (rest form))])

(deftest known-keys-test
  (testing "the schemas have the keys the core checks know, so the lists don't drift apart"
    (let [[machine-keys machine] (map-keys (tkm/machine-schema))
          state                  (-> machine :states second second :registry ::tkm/state)
          [state-keys state]     (map-keys state)]
      (is (= (set (:machine v/known-keys)) (set machine-keys)))
      (is (= (set (:state v/known-keys)) (set state-keys)))
      (is (= (set (:transition v/known-keys)) (set (first (map-keys (peek (:transitions state)))))))
      (is (= (set (:eventless v/known-keys)) (set (first (map-keys (peek (:always state)))))))
      (is (= (set (:eventless v/known-keys)) (set (first (map-keys (peek (:done state)))))))
      (doseq [k [:enter :leave :stay]]
        (is (= (set (:guards-and-actions v/known-keys)) (set (first (map-keys (get state k))))))))))

(deftest create-test
  (let [validation (tkm/create)]
    (testing "valid machines"
      (doseq [[desc machine] f/valid]
        (testing desc
          (is (nil? ((v/-explainer validation) machine)))
          (is ((v/-validator validation) machine))
          (is (nil? (tk/explain machine {:validation validation}))))))

    (testing "State machines whose parts don't fit together match the schema; tk/explain then reports the core errors"
      (doseq [[desc {:keys [machine types]}] f/invalid
              :when (not (shape-invalid-in-invalid desc))]
        (testing desc
          (is (nil? ((v/-explainer validation) machine)))
          (is (= types (set (map :type (tk/explain machine {:validation validation}))))))))

    (testing "State machines with the wrong shape: only the schema error is reported"
      (doseq [[desc machine] (merge f/invalid-shape
                                    (-> f/invalid
                                        (select-keys shape-invalid-in-invalid)
                                        (update-vals :machine)))]
        (testing desc
          (is (not ((v/-validator validation) machine)))
          (is (match? [{:type          :tilakone.core/schema-error
                        :message       "state machine does not match schema"
                        :schema-errors some?}]
                      (tk/explain machine {:validation validation}))))))))

(def described
  "The document machine describing its own guards, actions and signals."
  (assoc f/document
         :guard-schema [:enum :has-title?]
         :action-schema [:enum :mark-submitted :notify]))

(deftest unknown-keys-with-schema-errors-test
  (testing "tk/explain reports the unknown keys with the schema errors, as the schema doesn't report them"
    (is (match? [{:type ::tk/schema-error}
                 {:type ::tk/unknown-key, :keys [:too]}]
                (tk/explain (-> f/document
                                (assoc-in [:states 0 :desc] 42)
                                (assoc-in [:states 0 :transitions 0 :too] :submitted))
                            {:validation (tkm/create)})))))

(deftest schemas-in-the-machine-test
  (testing "the document matches its own schemas; they are data, so the machine can be stored"
    (is (tk/validate described {:validation (tkm/create)}))
    ;; the functions can't be stored, the rest can:
    (let [stored (dissoc described :guard? :action!)]
      (is (= stored (edn/read-string (pr-str stored))))
      (is (tk/validate stored {:validation (tkm/create)}))))

  (testing "guards and actions are checked against the machine's own schemas"
    (doseq [[desc machine path] [["unknown guard" (assoc-in described [:states 0 :transitions 0 :guards] [:has-tilte?])
                                  [:states 0 :transitions 0 :guards 0]]
                                 ["unknown action" (assoc-in described [:states 1 :enter :actions] [:notfy])
                                  [:states 1 :enter :actions 0]]]]
      (testing desc
        (is (tk/validate (dissoc machine :guard-schema :action-schema) {:validation (tkm/create)})
            "without the machine's schemas, any guards and actions are fine")
        (is (match? [{:type          :tilakone.core/schema-error
                      :schema-errors #(some? (get-in % path))}]
                    (tk/explain machine {:validation (tkm/create)}))))))

  (testing "create's options are defaults for a machine without its own schemas"
    (let [validation (tkm/create {:guard-schema [:enum :has-title?]})]
      (is (not (tk/validate (assoc-in f/document [:states 0 :transitions 0 :guards] [:has-tilte?])
                            {:validation validation})))
      (is (tk/validate (assoc described :guard-schema :any) {:validation validation})
          "the machine's own schema takes precedence")))

  (testing "the stored schemas must be valid Malli schemas"
    (is (match? [{:type :tilakone.core/invalid-schema, :at [:guard-schema]}
                 {:type :tilakone.core/invalid-schema, :at [:states :submitted :value-schema]}]
                (tk/explain (-> described
                                (assoc :guard-schema [:no-such-schema])
                                (assoc-in [:states 1 :value-schema] [:map [:x :no-such-schema]]))
                            {:validation (tkm/create)})))))

(deftest validation-with-compile-test
  (testing "compile with the validation checks the shape, your own data and the structure"
    (is (tk/compile (dissoc described :guard? :action!)
                    {:guard? f/guard?, :action! f/action!, :validation (tkm/create)}))
    (is (thrown-match? ExceptionInfo
                       {:type   :tilakone.core/invalid-machine
                        :errors [{:type :tilakone.core/schema-error}]}
                       (tk/compile (assoc-in described [:states 0 :transitions 0 :guards] [:has-tilte?])
                                   {:validation (tkm/create)})))
    (is (thrown-match? ExceptionInfo
                       {:type   :tilakone.core/invalid-machine
                        :errors [{:type :tilakone.core/duplicate-state}]}
                       (tk/compile (get-in f/invalid ["duplicate state" :machine])
                                   {:validation (tkm/create)})))))

(def order
  {:value-schema  [:map [:state :keyword] [:items [:vector :string]]]
   :signal-schema [:map [:type [:enum :pay :ship]] [:by :string]]
   :match?        (fn [signal on] (= (:type signal) on))
   :action!       (fn [{:keys [action signal]} value]
                    (case action
                      :record-payment (assoc value :paid-by (:by signal))
                      :forget-payment (dissoc value :paid-by)))
   :states        [{:name        :new
                    :transitions [{:on :pay, :to :paid, :actions [:record-payment]}]}
                   {:name         :paid
                    :value-schema [:map [:paid-by :string]]
                    :transitions  [{:on :ship, :to :shipped}
                                   {:on :pay, :to :paid, :actions [:forget-payment]}]}
                   {:name :shipped}]})

(deftest value-schema-test
  (let [schema (tkm/value-schema order)]
    (testing "a :multi on the current state, each state's schema merged on top of the machine's"
      (is (m/validate schema {:state :new, :items ["a"]}))
      (is (not (m/validate schema {:state :paid, :items ["a"]})) ":paid requires :paid-by")
      (is (m/validate schema {:state :paid, :items ["a"], :paid-by "ann"}))
      (is (not (m/validate schema {:state :new})) "the base requires :items")
      (is (not (m/validate schema {:state :unknown, :items []})))))

  (testing "the machine's :state-path is used"
    (is (m/validate (tkm/value-schema (assoc order :state-path :status :value-schema [:map [:items [:vector :string]]]))
                    {:status :new, :items []})))

  (testing "no value schema, if neither the machine nor its states have one"
    (is (nil? (tkm/value-schema f/document))))

  (testing "the base can come from the options"
    (is (not (m/validate (tkm/value-schema (dissoc order :value-schema) {:value-schema [:map [:id :int]]})
                         {:state :new})))))

(deftest runtime-checks-test
  (let [machine (tk/compile order {:validation (tkm/create)})]
    (testing "a valid signal and a valid new value"
      (is (= {:state :paid, :items ["a"], :paid-by "ann"}
             (tk/apply-signal machine {:state :new, :items ["a"]} {:type :pay, :by "ann"}))))

    (testing "a signal that doesn't match the :signal-schema throws, and isn't allowed"
      (is (thrown-match? ExceptionInfo
                         {:type   ::tk/invalid-signal
                          :signal {:type :pay}
                          :errors [{:type          ::tk/schema-error
                                    :schema-errors {:by ["missing required key"]}}]}
                         (tk/apply-signal machine {:state :new, :items ["a"]} {:type :pay})))
      (is (nil? (tk/transfers-to machine {:state :new, :items ["a"]} {:type :pay})))
      (is (= [{:type :pay, :by "ann"}]
             (tk/allowed-signals machine {:state :new, :items ["a"]} [{:type :pay} {:type :pay, :by "ann"} {:type :ship, :by "ann"}]))))

    (testing "a new value that doesn't match its new state's schema throws"
      (is (thrown-match? ExceptionInfo
                         {:type   ::tk/invalid-value
                          :state  :paid
                          :errors [{:type          ::tk/schema-error
                                    :schema-errors {:paid-by ["missing required key"]}}]}
                         (tk/apply-signal machine {:state :paid, :items ["a"], :paid-by "ann"} {:type :pay, :by "bob"}))))

    (testing "the checks survive losing the metadata: the :validation is in the machine"
      (doseq [m [(merge {:my/extra 1} machine) (into {} machine) (with-meta machine nil)]]
        (is (thrown-match? ExceptionInfo
                           {:type ::tk/invalid-value}
                           (tk/apply-signal m {:state :paid, :items ["a"], :paid-by "ann"} {:type :pay, :by "bob"})))))

    (testing "a started value that doesn't match its state's schema throws"
      (is (= {:state :new, :items ["a"]} (tk/start machine {:items ["a"]} :new)))
      (is (thrown-match? ExceptionInfo
                         {:type ::tk/invalid-value, :state :paid}
                         (tk/start machine {:items ["a"]} :paid))))

    (testing "options for the compiled machine are used by the checks"
      (is (thrown-match? ExceptionInfo
                         {:type ::tk/invalid-signal}
                         (tk/apply-signal (tk/compile (tk/compile order) {:validation (tkm/create)})
                                          {:state :new, :items ["a"]} {:type :pay}))
          "a :validation given later to compile")
      (is (thrown-match? ExceptionInfo
                         {:type ::tk/compile-only-option, :keys [:validation]}
                         (tk/apply-signal (tk/compile order) {:state :new, :items ["a"]} {:type :pay}
                                          {:validation (tkm/create)}))
          "a :validation given to apply-signal throws")
      (is (= {:status :paid, :items ["a"], :paid-by "ann"}
             (tk/apply-signal (assoc machine
                                     :value-schema [:map [:items [:vector :string]]]
                                     :state-path :status)
                              {:status :new, :items ["a"]} {:type :pay, :by "ann"}))
          "another :state-path and :value-schema")
      (is (thrown-match? ExceptionInfo
                         {:type ::tk/invalid-signal}
                         (tk/apply-signal (assoc machine :signal-schema [:map [:type [:enum :pay]] [:by :int]])
                                          {:state :new, :items ["a"]} {:type :pay, :by "ann"}))
          "a changed :signal-schema"))

    (testing "without :validation, there are no runtime checks"
      (is (= {:state :paid, :items ["a"]}
             (tk/apply-signal (tk/compile (dissoc order :signal-schema :value-schema))
                              {:state :new, :items ["a"]} {:type :pay}
                              {:action! (fn [_ v] v)})))
      (is (= {:state :paid, :items ["a"]}
             (tk/apply-signal (tk/compile order {:action! (fn [_ v] v)}) {:state :new, :items ["a"]} {:type :pay}))))))

(def registry
  {:guards  {:has-role {:schema [:tuple [:= :has-role] [:enum :author :reviewer]]
                        :fn     (fn [{[_ role] :guard, :keys [signal]} _] (= role (:role signal)))}
             :ready?   {:fn (fn [_ value] (:ready? value))}}
   :actions {:notify {:schema [:map [:type [:= :notify]] [:to :keyword]]
                      :fn     (fn [_ value] value)}}})

(deftest registry-schemas-test
  (let [schemas (tkm/registry-schemas registry)
        machine {:states [{:name        :draft
                           :transitions [{:on :submit, :to :in-review, :guards [:ready?]}]}
                          {:name        :in-review
                           :enter       {:actions [{:type :notify, :to :reviewer}]}
                           :transitions [{:on :approve, :to :approved, :guards [[:has-role :reviewer]]}]}
                          {:name :approved}]}]
    (testing "a :multi on the registry's dispatch, with each entry's schema"
      (is (m/validate (:guard-schema schemas) [:has-role :reviewer]))
      (is (m/validate (:guard-schema schemas) :ready?) "an entry without :schema accepts any value with its name")
      (is (not (m/validate (:guard-schema schemas) [:has-role :admin]))))

    (testing "unknown names are left to registry/validation, unless :closed?"
      (is (m/validate (:guard-schema schemas) [:no-such-guard]))
      (is (not (m/validate (:guard-schema (tkm/registry-schemas registry {:closed? true})) [:no-such-guard]))))

    (testing "with registry/compile, the shapes are checked by the schemas and the names by the registry"
      (is (registry/compile machine registry {:validation (tkm/create schemas)}))
      (is (thrown-match? ExceptionInfo
                         {:type   ::tk/invalid-machine
                          :errors [{:type ::tk/schema-error}]}
                         (registry/compile (assoc-in machine [:states 1 :enter :actions 0 :to] "reviewer")
                                           registry {:validation (tkm/create schemas)})))
      (is (thrown-match? ExceptionInfo
                         {:type   ::tk/invalid-machine
                          :errors [{:type ::registry/unknown-guard, :at [:transitions 0 :guards 0]}]}
                         (registry/compile (assoc-in machine [:states 1 :transitions 0 :guards 0] [:has-roel :reviewer])
                                           registry {:validation (tkm/create schemas)}))))))

(def nested
  {:value-schema [:map [:items [:vector :string]]]
   :states       [{:name        :draft
                   :transitions [{:on :submit, :to :approval}]}
                  {:name         :approval
                   :value-schema [:map [:submitted-by :string]]
                   :states       [{:name        :pending
                                   :transitions [{:on :approve, :to :approved}]}
                                  {:name         :approved
                                   :value-schema [:map [:approved-by :string]]}]}]})

(deftest substates-test
  (testing "the machine schema checks substates"
    (is (nil? (tk/explain nested {:validation (tkm/create)})))
    (is (match? [{:type :tilakone.core/schema-error}]
                (tk/explain (assoc-in nested [:states 1 :states 0 :transitions 0 :guards] [:not-allowed])
                            {:validation (tkm/create {:guard-schema [:enum :allowed]})})))
    (is (match? [{:type :tilakone.core/schema-error}]
                (tk/explain (assoc-in nested [:states 1 :states 0 :desc] 42)
                            {:validation (tkm/create)}))))

  (testing "the value schemas of substates are checked"
    (is (match? [{:type :tilakone.core/invalid-schema, :at [:states :approved :value-schema]}]
                (tk/explain (assoc-in nested [:states 1 :states 1 :value-schema] [:map [:x :no-such-schema]])
                            {:validation (tkm/create)}))))

  (testing "a value matches the schemas of the states it's in, merged from the top"
    (let [schema (tkm/value-schema nested)]
      (is (m/validate schema {:state {:approval :pending}, :items [], :submitted-by "ann"}))
      (is (not (m/validate schema {:state {:approval :pending}, :items []})))
      (is (not (m/validate schema {:state {:approval :approved}, :items [], :submitted-by "ann"})))
      (is (m/validate schema {:state {:approval :approved}, :items [], :submitted-by "ann", :approved-by "bob"}))
      (is (m/validate schema {:state :draft, :items []}))
      (is (not (m/validate schema {:state :approval, :items [], :submitted-by "ann"}))
          "a state with substates isn't a current state on its own")))

  (testing "at runtime"
    (let [machine (tk/compile nested {:validation (tkm/create)})]
      (is (thrown-match? ExceptionInfo
                         {:type :tilakone.core/invalid-value, :state {:approval :pending}}
                         (tk/apply-signal machine {:state :draft, :items []} :submit))))))

(def with-regions
  {:states [{:name        :new
             :transitions [{:on :start, :to :fulfillment}]}
            {:name   :fulfillment
             :type   :parallel
             :states [{:name   :payment
                       :states [{:name :unpaid}
                                {:name :paid, :value-schema [:map [:paid-by :string]]}]}
                      {:name   :shipping
                       :states [{:name :packing}
                                {:name :shipped, :value-schema [:map [:tracking :string]]}]}]}]})

(deftest parallel-test
  (testing "the machine schema accepts parallel states"
    (is (nil? (tk/explain with-regions {:validation (tkm/create)})))
    (is (match? [{:type :tilakone.core/schema-error}]
                (tk/explain (assoc-in with-regions [:states 1 :type] :concurrent) {:validation (tkm/create)}))))

  (testing "a value matches the schemas of all its active states"
    (let [schema (tkm/value-schema with-regions)]
      (is (m/validate schema {:state {:fulfillment {:payment :unpaid, :shipping :packing}}}))
      (is (not (m/validate schema {:state {:fulfillment {:payment :paid, :shipping :shipped}}, :paid-by "ann"})))
      (is (m/validate schema {:state {:fulfillment {:payment :paid, :shipping :shipped}}, :paid-by "ann", :tracking "x"}))
      (is (not (m/validate schema {:state {:fulfillment {:payment :paid}}, :paid-by "ann"}))))))

(deftest value-schema-shape-test
  (testing "without substates, a :multi on the state name, as before"
    (is (= [:new :paid :shipped] (map first (drop 2 (tkm/value-schema order))))))

  (testing "a parallel state's schema grows with its states, not with their combinations"
    (let [region  (fn [r] {:name   r
                           :states (vec (for [i (range 5)]
                                          {:name         (keyword (str (name r) i))
                                           :value-schema [:map [(keyword (str (name r) i)) :int]]}))})
          machine {:states [{:name :p, :type :parallel, :states (mapv region [:a :b :c])}]}
          schema  (tkm/value-schema machine)]
      (is (= 15 (count (filter #(and (keyword? %) (re-matches #"[abc]\d" (name %))) (flatten schema))))
          "each state once, in its region's :multi")
      (is (m/validate schema {:state {:p {:a :a1, :b :b2, :c :c3}}, :a1 1, :b2 2, :c3 3}))
      (is (not (m/validate schema {:state {:p {:a :a1, :b :b2, :c :c3}}, :a1 1, :b2 2}))))))
