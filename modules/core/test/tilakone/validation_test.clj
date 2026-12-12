(ns tilakone.validation-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [tilakone.core :as tk]
            [tilakone.fixtures :as f])
  (:import (clojure.lang ExceptionInfo)))


(deftest validate-test
  (testing "valid FSMs have no errors"
    (doseq [[desc fsm] f/valid]
      (testing desc
        (is (nil? (tk/validate fsm))))))

  (testing "invalid FSMs report the expected error types"
    (doseq [[desc {:keys [fsm types]}] f/invalid]
      (testing desc
        (is (= types (set (map :type (tk/validate fsm)))))
        (is (every? (comp string? :message) (tk/validate fsm)))))))


(deftest error-data-test
  (is (match? [{:type       ::tk/unknown-target-state
                :state      :submitted
                :to         :published
                :transition {:on :approve}
                :message    "state [:submitted] has transition [on :approve] to unknown state [:published]"}]
              (tk/validate (get-in f/invalid ["unknown target state" :fsm]))))
  (is (match? [{:type    ::tk/duplicate-state
                :state   :draft
                :message "state [:draft] is defined 2 times"}]
              (tk/validate (get-in f/invalid ["duplicate state" :fsm])))))


(deftest compile-validates-test
  (testing "compile throws with all errors"
    (is (thrown-match? ExceptionInfo
                       {:type   ::tk/invalid-fsm
                        :errors [{:type ::tk/missing-action-fn}
                                 {:type ::tk/unknown-state}]}
                       (tk/compile (get-in f/invalid ["several errors" :fsm])))))

  (testing "functions taking an uncompiled FSM validate it"
    (is (thrown-match? ExceptionInfo
                       {:type ::tk/invalid-fsm}
                       (tk/apply-signal (get-in f/invalid ["unknown target state" :fsm]) :submit))))

  (testing "a compiled FSM is not validated again when :state changes"
    (let [machine (tk/compile (dissoc f/document :state :value))]
      (is (match? {:state :submitted}
                  (tk/apply-signal (merge machine {:state :draft, :value {:title "x"}}) :submit))))))
