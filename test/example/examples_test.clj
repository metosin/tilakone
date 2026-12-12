(ns example.examples-test
  "Runs the examples under examples/, so they can't go stale."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [matcher-combinators.test]
            [tilakone.core :as tk]
            [tilakone.schema :as tks]
            [example.count-ab-example :as count-ab]
            [example.fn-actions-and-guards :as fn-actions]
            [example.light-machine :as light]
            [example.simple :as simple]
            [example.document-workflow :as wf])
  (:import (clojure.lang ExceptionInfo)))

(deftest small-examples-test
  (is (= [2 0 1]
         (->> ["abaaabc" "aaacb" "bbbcab"]
              (map (partial reduce #(tk/apply-signal count-ab/count-ab %1 %2) count-ab/start))
              (map :count))))
  (is (= {:state :start, :count 2}
         (reduce #(tk/apply-signal fn-actions/count-ab-process %1 %2) {:state :start, :count 0} "abaaabc")))
  (is (= "red"
         (->> (repeat 5 "TIMER")
              (reduce #(tk/apply-signal light/light-machine %1 %2) {:state "green"})
              :state)))
  (is (nil? (tk/explain simple/count-ab-process {:validation (tks/create)})))
  (is (= {:state :start, :count 2}
         (reduce #(tk/apply-signal simple/count-ab-process %1 %2) {:state :start, :count 0} "abaaabc"))))

(use-fixtures :each
  (fn [test]
    (let [definitions @wf/definitions]
      (reset! wf/documents {})
      (test)
      (reset! wf/definitions definitions))))

(deftest document-workflow-test
  (testing "submit and reject"
    (wf/create-document! 1 :acme {:title "Q3 budget", :amount 1200})
    (is (not (wf/allowed? 1 {:type :approve, :by wf/rita})))
    (is (match? {:workflow      {:customer :acme, :version 1, :state :in-review}
                 :submitted-by  "ann"
                 :notifications [{:to :reviewer, :about :submit, :by "ann"}]}
                (wf/handle-signal! 1 {:type :submit, :by wf/ann})))
    (is (not (wf/allowed? 1 {:type :approve, :by wf/ann})))
    (is (match? {:workflow {:state :draft}
                 :comment  "Split the costs by quarter"}
                (wf/handle-signal! 1 {:type :reject, :by wf/rita, :comment "Split the costs by quarter"})))
    (is (match? {:workflow {:state :draft}} (get @wf/documents 1))))

  (testing "the submitter can't approve their own document"
    (wf/create-document! 2 :acme {:title "Travel", :amount 300})
    (wf/handle-signal! 2 {:type :submit, :by wf/rita})
    (is (thrown-match? ExceptionInfo
                       {:type        ::tk/rejected-by-guard
                        :transitions [{:rejected-by-guards [{:guard [:not-submitter]}]}]}
                       (wf/handle-signal! 2 {:type :approve, :by wf/rita}))))

  (testing "a document can't enter a state whose schema it doesn't match: the guard sees the target state"
    (wf/create-document! 4 :acme {:title "No amount"})
    (is (not (wf/allowed? 4 {:type :submit, :by wf/ann})))
    (is (thrown-match? ExceptionInfo
                       {:type        ::tk/rejected-by-guard
                        :transitions [{:rejected-by-guards [{:guard [:matches-state-schema]}]}]}
                       (wf/handle-signal! 4 {:type :submit, :by wf/ann})))
    (is (match? {:workflow {:state :draft}} (get @wf/documents 4)))
    (swap! wf/documents assoc-in [4 :amount] 10)
    (is (wf/allowed? 4 {:type :submit, :by wf/ann}))
    (is (match? {:workflow {:state :in-review}} (wf/handle-signal! 4 {:type :submit, :by wf/ann}))))

  (testing "documents are checked against the Document schema"
    (is (thrown-match? ExceptionInfo
                       {:type   ::wf/invalid-document
                        :errors {:amount ["should be a positive int"]}}
                       (wf/create-document! 5 :acme {:title "Lots", :amount "lots"})))
    (is (not (contains? @wf/documents 5))))

  (testing "a new version with an invalid state schema is rejected"
    (is (match? {:errors [{:type ::wf/invalid-state-schema}
                          {:type ::wf/invalid-state-schema}]}
                (wf/save-definition! :acme 3 (str/replace wf/definition-v2 "pos-int?" "no-such-schema?")))))

  (testing "a new version with a typo is rejected before it's stored"
    (is (match? {:errors [{:type          ::tk/schema-error
                           :schema-errors #(some? (get-in % [:states 1 :transitions 0 :guards]))}]}
                (wf/save-definition! :acme 2 (str/replace wf/definition-v2 ":has-role" ":has-rol"))))
    (is (not (contains? @wf/definitions [:acme 2]))))

  (testing "new documents follow the new version, existing ones stay on theirs"
    (is (= {:saved [:acme 2]} (wf/save-definition! :acme 2 wf/definition-v2)))
    (wf/create-document! 3 :acme {:title "Laptops", :amount 4000})
    (wf/handle-signal! 3 {:type :submit, :by wf/ann})
    (is (match? {:workflow {:customer :acme, :version 2, :state :draft}}
                (wf/handle-signal! 3 {:type :withdraw, :by wf/ann})))
    (is (not (wf/allowed? 2 {:type :withdraw, :by wf/rita})))))
