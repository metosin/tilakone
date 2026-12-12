(ns tilakone.validation-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [tilakone.core :as tk]
            [tilakone.fixtures :as f])
  (:import (clojure.lang ExceptionInfo)))


(deftest explain-test
  (testing "valid FSMs have no errors"
    (doseq [[desc fsm] f/valid]
      (testing desc
        (is (nil? (tk/explain fsm)))
        (is (true? (tk/validate fsm))))))

  (testing "invalid FSMs report the expected error types"
    (doseq [[desc {:keys [fsm types]}] f/invalid]
      (testing desc
        (is (false? (tk/validate fsm)))
        (is (= types (set (map :type (tk/explain fsm)))))
        (is (every? (comp string? :message) (tk/explain fsm)))))))


(deftest error-data-test
  (is (match? [{:type       ::tk/unknown-target-state
                :state      :submitted
                :to         :published
                :transition {:on :approve}
                :message    "state [:submitted] has transition [on :approve] to unknown state [:published]"}]
              (tk/explain (get-in f/invalid ["unknown target state" :fsm]))))
  (is (match? [{:type    ::tk/duplicate-state
                :state   :draft
                :message "state [:draft] is defined 2 times"}]
              (tk/explain (get-in f/invalid ["duplicate state" :fsm])))))


(deftest compile-validates-test
  (testing "compile throws with all errors"
    (is (thrown-match? ExceptionInfo
                       {:type   ::tk/invalid-fsm
                        :errors [{:type ::tk/duplicate-state}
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


(deftest explain-option-test
  (let [fsm (get-in f/invalid ["unknown target state" :fsm])]
    (testing "errors from :explain are returned first, without the core checks"
      (is (= [{:type :my/error, :message "mine"}]
             (tk/explain fsm {:explain (constantly [{:type :my/error, :message "mine"}])}))))
    (testing "if :explain finds nothing, the core checks run"
      (is (match? [{:type ::tk/unknown-target-state}]
                  (tk/explain fsm {:explain (constantly nil)}))))
    (testing ":explain sees the functions from the options"
      (is (tk/validate f/document {:guard?  f/guard?
                                   :explain (fn [fsm]
                                              (when-not (identical? f/guard? (:guard? fsm))
                                                [{:type :my/error, :message "no guard?"}]))})))))
