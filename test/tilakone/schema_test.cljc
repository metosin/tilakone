(ns tilakone.schema-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [schema.core :as s]
            [tilakone.core :as tk]
            [tilakone.fixtures :as f]
            [tilakone.schema :as tks]
            [tilakone.validation :as v])
  #?(:clj (:import (clojure.lang ExceptionInfo))))

(def shape-invalid-in-invalid
  "State machines in f/invalid that don't match the schema already."
  #{"states not a vector" "state without name" "transition without :on" "transitions not a vector"
    "eventless guards not a vector" ":enter not a map"})

(defn- map-keys
  "The specific keys of a Schema map, without the `s/Keyword` of your own keys."
  [schema]
  (set (keep #(when (s/specific-key? %) (s/explicit-schema-key %)) (keys schema))))

(deftest known-keys-test
  (testing "the schemas have the keys the core checks know, so the lists don't drift apart"
    (is (= (set (:machine v/known-keys)) (map-keys tks/Machine)))
    (is (= (set (:state v/known-keys)) (map-keys tks/State)))
    (is (= (set (:transition v/known-keys)) (map-keys tks/Transition)))
    (is (= (set (:eventless v/known-keys)) (map-keys tks/EventlessTransition)))
    (is (= (set (:guards-and-actions v/known-keys)) (map-keys tks/GuardsAndActions)))))

(deftest create-test
  (let [validation (tks/create)]
    (testing "valid machines"
      (doseq [[desc machine] f/valid]
        (testing desc
          (is (nil? ((v/-explainer validation) machine)))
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
          (is (match? [{:type          :tilakone.core/schema-error
                        :message       "state machine does not match schema"
                        :schema-errors some?}]
                      (tk/explain machine {:validation validation}))))))))

(deftest schemas-in-the-machine-test
  (let [described (assoc f/document
                         :guard-schema (s/enum :has-title?)
                         :action-schema (s/enum :mark-submitted :notify))]
    (testing "the document matches its own schemas"
      (is (tk/validate described {:validation (tks/create)})))

    (testing "guards and actions are checked against the machine's own schemas"
      (doseq [machine [(assoc-in described [:states 0 :transitions 0 :guards] [:has-tilte?])
                       (assoc-in described [:states 1 :enter :actions] [:notfy])]]
        (is (tk/validate (dissoc machine :guard-schema :action-schema) {:validation (tks/create)}))
        (is (match? [{:type ::tk/schema-error}]
                    (tk/explain machine {:validation (tks/create)})))))

    (testing "create's options are defaults for a machine without its own schemas"
      (is (not (tk/validate (assoc-in f/document [:states 0 :transitions 0 :guards] [:has-tilte?])
                            {:validation (tks/create {:guard-schema (s/enum :has-title?)})}))))))

(def order
  {:value-schema  {:state s/Keyword, :items [s/Str], s/Keyword s/Any}
   :signal-schema {:type (s/enum :pay :ship), :by s/Str}
   :match?        (fn [signal on] (= (:type signal) on))
   :action!       (fn [{:keys [action signal]} value]
                    (case action
                      :record-payment (assoc value :paid-by (:by signal))
                      :forget-payment (dissoc value :paid-by)))
   :states        [{:name        :new
                    :transitions [{:on :pay, :to :paid, :actions [:record-payment]}]}
                   {:name         :paid
                    :value-schema {:paid-by s/Str}
                    :transitions  [{:on :ship, :to :shipped}
                                   {:on :pay, :to :paid, :actions [:forget-payment]}]}
                   {:name :shipped}]})

(deftest runtime-checks-test
  (let [machine (tk/compile order {:validation (tks/create)})]
    (is (= {:state :paid, :items ["a"], :paid-by "ann"}
           (tk/apply-signal machine {:state :new, :items ["a"]} {:type :pay, :by "ann"})))

    (testing "a signal that doesn't match the :signal-schema"
      (is (thrown-match? ExceptionInfo
                         {:type ::tk/invalid-signal, :errors [{:type ::tk/schema-error}]}
                         (tk/apply-signal machine {:state :new, :items ["a"]} {:type :pay})))
      (is (nil? (tk/transfers-to machine {:state :new, :items ["a"]} {:type :pay}))))

    (testing "a new value that doesn't match its new state's schema: the state's map is merged on the base"
      (is (thrown-match? ExceptionInfo
                         {:type ::tk/invalid-value, :state :paid, :errors [{:type ::tk/schema-error}]}
                         (tk/apply-signal machine {:state :paid, :items ["a"], :paid-by "ann"} {:type :pay, :by "bob"})))))

  (testing "without a base schema, states without their own schema accept any value"
    (let [machine (tk/compile (dissoc order :value-schema) {:validation (tks/create)})]
      (is (= {:state :shipped, :paid-by "ann"}
             (tk/apply-signal machine {:state :paid, :paid-by "ann"} {:type :ship, :by "ann"}))))))

(def closing
  {:value-schema {:items [s/Str], s/Keyword s/Any}
   :states       [{:name        :open
                   :transitions [{:on :close, :to :closed}]}
                  {:name         :closed
                   :value-schema (s/pred #(seq (:items %)) 'has-items?)}]})

(deftest non-map-value-schema-test
  (testing "a state's schema that isn't a map is checked together with the base, not merged"
    (let [machine (tk/compile closing {:validation (tks/create)})]
      (is (= {:state :closed, :items ["a"]}
             (tk/apply-signal machine {:state :open, :items ["a"]} :close)))
      (testing "the state's own schema"
        (is (thrown-match? ExceptionInfo
                           {:type ::tk/invalid-value, :state :closed, :errors [{:type ::tk/schema-error}]}
                           (tk/apply-signal machine {:state :open, :items []} :close))))
      (testing "the base schema, with the error of the failing key"
        (is (thrown-match? ExceptionInfo
                           {:type   ::tk/invalid-value
                            :state  :closed
                            :errors [{:type ::tk/schema-error, :schema-errors {:items some?}}]}
                           (tk/apply-signal machine {:state :open, :items [1]} :close)))))))

(def nested
  {:value-schema {:items [s/Str], s/Keyword s/Any}
   :states       [{:name        :draft
                   :transitions [{:on :submit, :to :approval}]}
                  {:name         :approval
                   :value-schema {:submitted-by s/Str, s/Keyword s/Any}
                   :states       [{:name        :pending
                                   :transitions [{:on :approve, :to :approved, :actions [:approve]}]}
                                  {:name         :approved
                                   :value-schema {:approved-by s/Str, s/Keyword s/Any}}]}]})

(deftest substates-test
  (testing "the machine schema checks substates"
    (is (nil? (tk/explain nested {:validation (tks/create)})))
    (is (match? [{:type :tilakone.core/schema-error}]
                (tk/explain (assoc-in nested [:states 1 :states 0 :desc] 42)
                            {:validation (tks/create)}))))

  (testing "a value matches the schemas of the states it's in, merged from the top"
    (let [machine (tk/compile nested {:validation (tks/create)})]
      (is (thrown-match? ExceptionInfo
                         {:type :tilakone.core/invalid-value, :state {:approval :pending}}
                         (tk/apply-signal machine {:state :draft, :items []} :submit)))
      (is (= {:state {:approval :approved}, :items [], :submitted-by "ann", :approved-by "bob"}
             (tk/apply-signal (assoc machine :action! (fn [_ v] (assoc v :approved-by "bob")))
                              {:state {:approval :pending}, :items [], :submitted-by "ann"}
                              :approve)))
      (is (thrown-match? ExceptionInfo
                         {:type :tilakone.core/invalid-value, :state {:approval :approved}}
                         (tk/apply-signal (assoc machine :action! (fn [_ v] v))
                                          {:state {:approval :pending}, :items [], :submitted-by "ann"}
                                          :approve))))))

(deftest parallel-test
  (let [machine {:states [{:name   :fulfillment
                           :type   :parallel
                           :states [{:name   :payment
                                     :states [{:name :unpaid, :transitions [{:on :pay, :to :paid}]}
                                              {:name :paid, :value-schema {:paid-by s/Str, s/Keyword s/Any}}]}
                                    {:name   :shipping
                                     :states [{:name :packing}]}]}]}]
    (testing "the machine schema accepts parallel states"
      (is (nil? (tk/explain machine {:validation (tks/create)})))
      (is (match? [{:type :tilakone.core/schema-error}]
                  (tk/explain (assoc-in machine [:states 0 :type] :concurrent) {:validation (tks/create)}))))
    (testing "a value matches the schemas of all its active states"
      (is (thrown-match? ExceptionInfo
                         {:type :tilakone.core/invalid-value}
                         (tk/apply-signal (tk/compile machine {:validation (tks/create)})
                                          {:state {:fulfillment {:payment :unpaid, :shipping :packing}}}
                                          :pay))))))
