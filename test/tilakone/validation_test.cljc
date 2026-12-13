(ns tilakone.validation-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [tilakone.core :as tk]
            [tilakone.fixtures :as f]
            [tilakone.validation :as v])
  #?(:clj (:import (clojure.lang ExceptionInfo))))

(deftest explain-test
  (testing "valid machines have no errors"
    (doseq [[desc machine] f/valid]
      (testing desc
        (is (nil? (tk/explain machine)))
        (is (true? (tk/validate machine))))))

  (testing "invalid machines report the expected error types"
    (doseq [[desc {:keys [machine types]}] f/invalid]
      (testing desc
        (is (false? (tk/validate machine)))
        (is (= types (set (map :type (tk/explain machine)))))
        (is (every? (comp string? :message) (tk/explain machine)))))))

(deftest error-data-test
  (is (match? [{:type       ::tk/unknown-target-state
                :state      :submitted
                :to         :published
                :transition {:on :approve}
                :message    "state [:submitted] has transition [on :approve] to unknown state [:published]"}]
              (tk/explain (get-in f/invalid ["unknown target state" :machine]))))
  (is (match? [{:type    ::tk/duplicate-state
                :state   :draft
                :message "state [:draft] is defined 2 times"}]
              (tk/explain (get-in f/invalid ["duplicate state" :machine])))))

(deftest compile-validates-test
  (testing "compile throws with all errors"
    (is (thrown-match? ExceptionInfo
                       {:type   ::tk/invalid-machine
                        :errors [{:type ::tk/duplicate-state}
                                 {:type ::tk/instance-in-machine}]}
                       (tk/compile (get-in f/invalid ["several errors" :machine])))))

  (testing "functions taking an uncompiled machine validate it"
    (is (thrown-match? ExceptionInfo
                       {:type ::tk/invalid-machine}
                       (tk/apply-signal (get-in f/invalid ["unknown target state" :machine]) f/document-value :submit))))

  (testing "a compiled machine is used for any value"
    (let [machine (tk/compile f/document)]
      (is (match? {:state :submitted, :title "Report"}
                  (tk/apply-signal machine f/document-value :submit)))
      (is (match? {:state :submitted, :title "Other"}
                  (tk/apply-signal machine {:state :draft, :title "Other"} :submit))))))

(deftest explain-option-test
  (let [machine (get-in f/invalid ["unknown target state" :machine])]
    (testing "errors from :validation are returned first, without the core checks"
      (is (= [{:type :my/error, :message "mine"}]
             (tk/explain machine {:validation (constantly [{:type :my/error, :message "mine"}])}))))
    (testing "if :validation finds nothing, the core checks run"
      (is (match? [{:type ::tk/unknown-target-state}]
                  (tk/explain machine {:validation (constantly nil)}))))
    (testing ":validation sees the functions from the options"
      (is (tk/validate f/document {:guard?  f/guard?
                                   :validation (fn [machine]
                                                 (when-not (identical? f/guard? (:guard? machine))
                                                   [{:type :my/error, :message "no guard?"}]))})))))

(deftest validation-protocol-test
  (let [calls      (atom {:validator 0, :explainer 0})
        validation (reify v/Validation
                     (-validator [_] (fn [machine]
                                       (swap! calls update :validator inc)
                                       (not= :bad (:tag machine))))
                     (-explainer [_] (fn [machine]
                                       (swap! calls update :explainer inc)
                                       (when (= :bad (:tag machine))
                                         [{:type :my/bad-tag, :message "bad tag"}]))))]

    (testing "validate and compile of a valid machine use only the fast validator"
      (is (tk/validate f/document {:validation validation}))
      (tk/compile f/document {:validation validation})
      (is (= {:validator 2, :explainer 0} @calls)))

    (testing "compile of an invalid machine explains it once"
      (reset! calls {:validator 0, :explainer 0})
      (is (thrown-match? ExceptionInfo
                         {:type   ::tk/invalid-machine
                          :errors [{:type :my/bad-tag}]}
                         (tk/compile (assoc f/document :tag :bad) {:validation validation})))
      (is (= {:validator 1, :explainer 1} @calls)))

    (testing "explain uses the explainer"
      (is (match? [{:type :my/bad-tag}]
                  (tk/explain (assoc f/document :tag :bad) {:validation validation}))))))
