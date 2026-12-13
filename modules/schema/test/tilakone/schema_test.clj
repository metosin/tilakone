(ns tilakone.schema-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [schema.core :as s]
            [tilakone.core :as tk]
            [tilakone.fixtures :as f]
            [tilakone.schema :as tks]
            [tilakone.validation :as v])
  (:import (clojure.lang ExceptionInfo)))

(def shape-invalid-in-invalid
  "FSMs in f/invalid that don't match the schema already."
  #{"states not a vector" "state without name"})

(deftest create-test
  (let [validation (tks/create)]
    (testing "valid FSMs"
      (doseq [[desc fsm] f/valid]
        (testing desc
          (is (nil? ((v/-explainer validation) fsm)))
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
          (is (match? [{:type          :tilakone.core/schema-error
                        :message       "FSM does not match schema"
                        :schema-errors some?}]
                      (tk/explain fsm {:validation validation}))))))))

(deftest schemas-in-the-fsm-test
  (let [described (assoc f/document
                         :guard-schema (s/enum :has-title?)
                         :action-schema (s/enum :mark-submitted :notify))]
    (testing "the document matches its own schemas"
      (is (tk/validate described {:validation (tks/create)})))

    (testing "guards and actions are checked against the FSM's own schemas"
      (doseq [fsm [(assoc-in described [:states 0 :transitions 0 :guards] [:has-tilte?])
                   (assoc-in described [:states 1 :enter :actions] [:notfy])]]
        (is (tk/validate (dissoc fsm :guard-schema :action-schema) {:validation (tks/create)}))
        (is (match? [{:type ::tk/schema-error}]
                    (tk/explain fsm {:validation (tks/create)})))))

    (testing "create's options are defaults for an FSM without its own schemas"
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
  (let [fsm (tk/compile order {:validation (tks/create)})]
    (is (= {:state :paid, :items ["a"], :paid-by "ann"}
           (tk/apply-signal fsm {:state :new, :items ["a"]} {:type :pay, :by "ann"})))

    (testing "a signal that doesn't match the :signal-schema"
      (is (thrown-match? ExceptionInfo
                         {:type ::tk/invalid-signal, :errors [{:type ::tk/schema-error}]}
                         (tk/apply-signal fsm {:state :new, :items ["a"]} {:type :pay})))
      (is (nil? (tk/transfers-to fsm {:state :new, :items ["a"]} {:type :pay}))))

    (testing "a new value that doesn't match its new state's schema: the state's map is merged on the base"
      (is (thrown-match? ExceptionInfo
                         {:type ::tk/invalid-value, :state :paid, :errors [{:type ::tk/schema-error}]}
                         (tk/apply-signal fsm {:state :paid, :items ["a"], :paid-by "ann"} {:type :pay, :by "bob"})))))

  (testing "without a base schema, states without their own schema accept any value"
    (let [fsm (tk/compile (dissoc order :value-schema) {:validation (tks/create)})]
      (is (= {:state :shipped, :paid-by "ann"}
             (tk/apply-signal fsm {:state :paid, :paid-by "ann"} {:type :ship, :by "ann"}))))))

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
  (testing "the FSM schema checks substates"
    (is (nil? (tk/explain nested {:validation (tks/create)})))
    (is (match? [{:type :tilakone.core/schema-error}]
                (tk/explain (assoc-in nested [:states 1 :states 0 :desc] 42)
                            {:validation (tks/create)}))))

  (testing "a value matches the schemas of the states it's in, merged from the top"
    (let [fsm (tk/compile nested {:validation (tks/create)})]
      (is (thrown-match? ExceptionInfo
                         {:type :tilakone.core/invalid-value, :state {:approval :pending}}
                         (tk/apply-signal fsm {:state :draft, :items []} :submit)))
      (is (= {:state {:approval :approved}, :items [], :submitted-by "ann", :approved-by "bob"}
             (tk/apply-signal (assoc fsm :action! (fn [_ v] (assoc v :approved-by "bob")))
                              {:state {:approval :pending}, :items [], :submitted-by "ann"}
                              :approve)))
      (is (thrown-match? ExceptionInfo
                         {:type :tilakone.core/invalid-value, :state {:approval :approved}}
                         (tk/apply-signal (assoc fsm :action! (fn [_ v] v))
                                          {:state {:approval :pending}, :items [], :submitted-by "ann"}
                                          :approve))))))

(deftest parallel-test
  (let [fsm {:states [{:name   :fulfillment
                       :type   :parallel
                       :states [{:name   :payment
                                 :states [{:name :unpaid, :transitions [{:on :pay, :to :paid}]}
                                          {:name :paid, :value-schema {:paid-by s/Str, s/Keyword s/Any}}]}
                                {:name   :shipping
                                 :states [{:name :packing}]}]}]}]
    (testing "the FSM schema accepts parallel states"
      (is (nil? (tk/explain fsm {:validation (tks/create)})))
      (is (match? [{:type :tilakone.core/schema-error}]
                  (tk/explain (assoc-in fsm [:states 0 :type] :concurrent) {:validation (tks/create)}))))
    (testing "a value matches the schemas of all its active states"
      (is (thrown-match? ExceptionInfo
                         {:type :tilakone.core/invalid-value}
                         (tk/apply-signal (tk/compile fsm {:validation (tks/create)})
                                          {:state {:fulfillment {:payment :unpaid, :shipping :packing}}}
                                          :pay))))))
