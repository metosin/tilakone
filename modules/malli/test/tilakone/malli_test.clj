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
  (:import (clojure.lang ExceptionInfo)))

(def shape-invalid-in-invalid
  "FSMs in f/invalid that don't match the schema already."
  #{"states not a vector" "state without name"})

(deftest create-test
  (let [validation (tkm/create)]
    (testing "valid FSMs"
      (doseq [[desc fsm] f/valid]
        (testing desc
          (is (nil? ((v/-explainer validation) fsm)))
          (is ((v/-validator validation) fsm))
          (is (nil? (tk/explain fsm {:validation validation}))))))

    (testing "FSMs whose parts don't fit together match the schema; tk/explain then reports the core errors"
      (doseq [[desc {:keys [fsm types]}] f/invalid
              :when (not (shape-invalid-in-invalid desc))]
        (testing desc
          (is (nil? ((v/-explainer validation) fsm)))
          (is (= types (set (map :type (tk/explain fsm {:validation validation}))))))))

    (testing "FSMs with the wrong shape: only the schema error is reported"
      (doseq [[desc fsm] (merge f/invalid-shape
                                (-> f/invalid
                                    (select-keys shape-invalid-in-invalid)
                                    (update-vals :fsm)))]
        (testing desc
          (is (not ((v/-validator validation) fsm)))
          (is (match? [{:type          :tilakone.core/schema-error
                        :message       "FSM does not match schema"
                        :schema-errors some?}]
                      (tk/explain fsm {:validation validation}))))))))

(def described
  "The document FSM describing its own guards, actions and signals."
  (assoc f/document
         :guard-schema [:enum :has-title?]
         :action-schema [:enum :mark-submitted :notify]))

(deftest schemas-in-the-fsm-test
  (testing "the document matches its own schemas; they are data, so the FSM can be stored"
    (is (tk/validate described {:validation (tkm/create)}))
    ;; the functions can't be stored, the rest can:
    (let [stored (dissoc described :guard? :action!)]
      (is (= stored (edn/read-string (pr-str stored))))
      (is (tk/validate stored {:validation (tkm/create)}))))

  (testing "guards and actions are checked against the FSM's own schemas"
    (doseq [[desc fsm path] [["unknown guard" (assoc-in described [:states 0 :transitions 0 :guards] [:has-tilte?])
                              [:states 0 :transitions 0 :guards 0]]
                             ["unknown action" (assoc-in described [:states 1 :enter :actions] [:notfy])
                              [:states 1 :enter :actions 0]]]]
      (testing desc
        (is (tk/validate (dissoc fsm :guard-schema :action-schema) {:validation (tkm/create)})
            "without the FSM's schemas, any guards and actions are fine")
        (is (match? [{:type          :tilakone.core/schema-error
                      :schema-errors #(some? (get-in % path))}]
                    (tk/explain fsm {:validation (tkm/create)}))))))

  (testing "create's options are defaults for an FSM without its own schemas"
    (let [validation (tkm/create {:guard-schema [:enum :has-title?]})]
      (is (not (tk/validate (assoc-in f/document [:states 0 :transitions 0 :guards] [:has-tilte?])
                            {:validation validation})))
      (is (tk/validate (assoc described :guard-schema :any) {:validation validation})
          "the FSM's own schema takes precedence")))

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
                       {:type   :tilakone.core/invalid-fsm
                        :errors [{:type :tilakone.core/schema-error}]}
                       (tk/compile (assoc-in described [:states 0 :transitions 0 :guards] [:has-tilte?])
                                   {:validation (tkm/create)})))
    (is (thrown-match? ExceptionInfo
                       {:type   :tilakone.core/invalid-fsm
                        :errors [{:type :tilakone.core/duplicate-state}]}
                       (tk/compile (get-in f/invalid ["duplicate state" :fsm])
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
    (testing "a :multi on the current state, each state's schema merged on top of the FSM's"
      (is (m/validate schema {:state :new, :items ["a"]}))
      (is (not (m/validate schema {:state :paid, :items ["a"]})) ":paid requires :paid-by")
      (is (m/validate schema {:state :paid, :items ["a"], :paid-by "ann"}))
      (is (not (m/validate schema {:state :new})) "the base requires :items")
      (is (not (m/validate schema {:state :unknown, :items []})))))

  (testing "the FSM's :state-path is used"
    (is (m/validate (tkm/value-schema (assoc order :state-path :status :value-schema [:map [:items [:vector :string]]]))
                    {:status :new, :items []})))

  (testing "no value schema, if neither the FSM nor its states have one"
    (is (nil? (tkm/value-schema f/document))))

  (testing "the base can come from the options"
    (is (not (m/validate (tkm/value-schema (dissoc order :value-schema) {:value-schema [:map [:id :int]]})
                         {:state :new})))))

(deftest runtime-checks-test
  (let [fsm (tk/compile order {:validation (tkm/create)})]
    (testing "a valid signal and a valid new value"
      (is (= {:state :paid, :items ["a"], :paid-by "ann"}
             (tk/apply-signal fsm {:state :new, :items ["a"]} {:type :pay, :by "ann"}))))

    (testing "a signal that doesn't match the :signal-schema throws, and isn't allowed"
      (is (thrown-match? ExceptionInfo
                         {:type   ::tk/invalid-signal
                          :signal {:type :pay}
                          :errors [{:type          ::tk/schema-error
                                    :schema-errors {:by ["missing required key"]}}]}
                         (tk/apply-signal fsm {:state :new, :items ["a"]} {:type :pay})))
      (is (nil? (tk/transfers-to fsm {:state :new, :items ["a"]} {:type :pay})))
      (is (= [{:type :pay, :by "ann"}]
             (tk/allowed-signals fsm {:state :new, :items ["a"]} [{:type :pay} {:type :pay, :by "ann"} {:type :ship, :by "ann"}]))))

    (testing "a new value that doesn't match its new state's schema throws"
      (is (thrown-match? ExceptionInfo
                         {:type   ::tk/invalid-value
                          :state  :paid
                          :errors [{:type          ::tk/schema-error
                                    :schema-errors {:paid-by ["missing required key"]}}]}
                         (tk/apply-signal fsm {:state :paid, :items ["a"], :paid-by "ann"} {:type :pay, :by "bob"}))))

    (testing "options for the compiled FSM are used by the checks"
      (is (thrown-match? ExceptionInfo
                         {:type ::tk/invalid-signal}
                         (tk/apply-signal (tk/compile (tk/compile order) {:validation (tkm/create)})
                                          {:state :new, :items ["a"]} {:type :pay}))
          "a :validation given later to compile")
      (is (match? {:state :paid}
                  (tk/apply-signal (tk/compile order) {:state :new, :items ["a"]} {:type :pay}
                                   {:validation (tkm/create)}))
          "a :validation given to apply-signal is ignored for a compiled FSM")
      (is (thrown-match? ExceptionInfo
                         {:type ::tk/invalid-signal}
                         (tk/apply-signal order {:state :new, :items ["a"]} {:type :pay}
                                          {:validation (tkm/create)}))
          "but used for an uncompiled one")
      (is (= {:status :paid, :items ["a"], :paid-by "ann"}
             (tk/apply-signal (assoc fsm :value-schema [:map [:items [:vector :string]]])
                              {:status :new, :items ["a"]} {:type :pay, :by "ann"}
                              {:state-path :status}))
          "another :state-path and :value-schema")
      (is (thrown-match? ExceptionInfo
                         {:type ::tk/invalid-signal}
                         (tk/apply-signal (assoc fsm :signal-schema [:map [:type [:enum :pay]] [:by :int]])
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
        fsm     {:states [{:name        :draft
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
      (is (registry/compile fsm registry {:validation (tkm/create schemas)}))
      (is (thrown-match? ExceptionInfo
                         {:type   ::tk/invalid-fsm
                          :errors [{:type ::tk/schema-error}]}
                         (registry/compile (assoc-in fsm [:states 1 :enter :actions 0 :to] "reviewer")
                                           registry {:validation (tkm/create schemas)})))
      (is (thrown-match? ExceptionInfo
                         {:type   ::tk/invalid-fsm
                          :errors [{:type ::registry/unknown-guard, :at [:transitions 0 :guards 0]}]}
                         (registry/compile (assoc-in fsm [:states 1 :transitions 0 :guards 0] [:has-roel :reviewer])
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
  (testing "the FSM schema checks substates"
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
    (let [fsm (tk/compile nested {:validation (tkm/create)})]
      (is (thrown-match? ExceptionInfo
                         {:type :tilakone.core/invalid-value, :state {:approval :pending}}
                         (tk/apply-signal fsm {:state :draft, :items []} :submit))))))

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
  (testing "the FSM schema accepts parallel states"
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
    (let [region (fn [r] {:name   r
                          :states (vec (for [i (range 5)]
                                         {:name         (keyword (str (name r) i))
                                          :value-schema [:map [(keyword (str (name r) i)) :int]]}))})
          fsm    {:states [{:name :p, :type :parallel, :states (mapv region [:a :b :c])}]}
          schema (tkm/value-schema fsm)]
      (is (= 15 (count (filter #(and (keyword? %) (re-matches #"[abc]\d" (name %))) (flatten schema))))
          "each state once, in its region's :multi")
      (is (m/validate schema {:state {:p {:a :a1, :b :b2, :c :c3}}, :a1 1, :b2 2, :c3 3}))
      (is (not (m/validate schema {:state {:p {:a :a1, :b :b2, :c :c3}}, :a1 1, :b2 2}))))))
