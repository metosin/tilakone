(ns tilakone.validation-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [tilakone.core :as tk]
            [tilakone.fixtures :as f]
            [tilakone.validation :as v])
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
    (testing "errors from :validation are returned first, without the core checks"
      (is (= [{:type :my/error, :message "mine"}]
             (tk/explain fsm {:validation (constantly [{:type :my/error, :message "mine"}])}))))
    (testing "if :validation finds nothing, the core checks run"
      (is (match? [{:type ::tk/unknown-target-state}]
                  (tk/explain fsm {:validation (constantly nil)}))))
    (testing ":validation sees the functions from the options"
      (is (tk/validate f/document {:guard?  f/guard?
                                   :validation (fn [fsm]
                                              (when-not (identical? f/guard? (:guard? fsm))
                                                [{:type :my/error, :message "no guard?"}]))})))))


(deftest validation-protocol-test
  (let [calls      (atom {:validator 0, :explainer 0})
        validation (reify v/Validation
                     (-validator [_] (fn [fsm]
                                       (swap! calls update :validator inc)
                                       (not= :bad (:value fsm))))
                     (-explainer [_] (fn [fsm]
                                       (swap! calls update :explainer inc)
                                       (when (= :bad (:value fsm))
                                         [{:type :my/bad-value, :message "bad value"}]))))]

    (testing "validate and compile of a valid FSM use only the fast validator"
      (is (tk/validate f/document {:validation validation}))
      (tk/compile f/document {:validation validation})
      (is (= {:validator 2, :explainer 0} @calls)))

    (testing "compile of an invalid FSM explains it once"
      (reset! calls {:validator 0, :explainer 0})
      (is (thrown-match? ExceptionInfo
                         {:type   ::tk/invalid-fsm
                          :errors [{:type :my/bad-value}]}
                         (tk/compile (assoc f/document :value :bad) {:validation validation})))
      (is (= {:validator 1, :explainer 1} @calls)))

    (testing "explain uses the explainer"
      (is (match? [{:type :my/bad-value}]
                  (tk/explain (assoc f/document :value :bad) {:validation validation}))))))
