(ns tilakone.malli-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [malli.core :as m]
            [tilakone.fixtures :as f]
            [tilakone.malli :as tkm])
  (:import (clojure.lang ExceptionInfo)))


(deftest validate-fsm-test
  (testing "valid FSMs"
    (doseq [[desc fsm] f/valid]
      (testing desc
        (is (= fsm (tkm/validate-fsm fsm)))
        (is (m/validate tkm/FSM fsm)))))

  (testing "FSMs whose parts don't fit together pass the schema, then fail core validation"
    (doseq [[desc {:keys [fsm types]}] f/invalid
            ; These don't match the schema already:
            :when (not (#{"states not a vector" "state without name"} desc))]
      (testing desc
        (is (m/validate tkm/FSM fsm))
        (is (thrown-match? ExceptionInfo
                           {:type   :tilakone.core/invalid-fsm
                            :errors (fn [errors] (= types (set (map :type errors))))}
                           (tkm/validate-fsm fsm))))))

  (testing "FSMs with the wrong shape fail the schema"
    (doseq [[desc fsm] (merge f/invalid-shape
                              (-> f/invalid
                                  (select-keys ["states not a vector" "state without name"])
                                  (update-vals :fsm)))]
      (testing desc
        (is (thrown-match? ExceptionInfo
                           {:type          :tilakone.core/schema-error
                            :schema-errors some?}
                           (tkm/validate-fsm fsm)))))))
