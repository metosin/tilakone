(ns tilakone.schema-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [schema.core :as s]
            [tilakone.fixtures :as f]
            [tilakone.schema :as tks])
  (:import (clojure.lang ExceptionInfo)))


(deftest validate-fsm-test
  (testing "valid FSMs"
    (doseq [[desc fsm] f/valid]
      (testing desc
        (is (= fsm (tks/validate-fsm fsm)))
        (is (nil? (s/check tks/FSM fsm))))))

  (testing "FSMs whose parts don't fit together pass the schema, then fail core validation"
    (doseq [[desc {:keys [fsm types]}] f/invalid
            ; These don't match the schema already:
            :when (not (#{"states not a vector" "state without name"} desc))]
      (testing desc
        (is (nil? (s/check tks/FSM fsm)))
        (is (thrown-match? ExceptionInfo
                           {:type   :tilakone.core/invalid-fsm
                            :errors (fn [errors] (= types (set (map :type errors))))}
                           (tks/validate-fsm fsm))))))

  (testing "FSMs with the wrong shape fail the schema"
    (doseq [[desc fsm] (merge f/invalid-shape
                              (-> f/invalid
                                  (select-keys ["states not a vector" "state without name"])
                                  (update-vals :fsm)))]
      (testing desc
        (is (thrown-match? ExceptionInfo
                           {:type          :tilakone.core/schema-error
                            :schema-errors some?}
                           (tks/validate-fsm fsm)))))))
