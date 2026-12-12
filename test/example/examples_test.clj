(ns example.examples-test
  "Runs the examples under examples/, so they can't go stale."
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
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
  (testing "submit and reject, with the actions offered to each user"
    (wf/create-document! 1 :acme {:title "Q3 budget", :amount 1200})
    (is (= [:submit] (wf/actions-for 1 wf/ann)))
    (is (match? {:workflow      {:customer :acme, :version 1, :state :in-review}
                 :submitted-by  "ann"
                 :notifications [{:to :reviewer, :about :submit, :by "ann"}]
                 :history       [{:from :draft, :to :in-review, :signal :submit, :by "ann"}]}
                (wf/handle-signal! 1 {:type :submit, :by wf/ann})))
    (is (= [] (wf/actions-for 1 wf/ann)))
    (is (= [:approve :reject] (wf/actions-for 1 wf/rita)))
    (is (match? {:workflow {:state :draft}
                 :comment  "Split the costs by quarter"
                 :history  [{:to :in-review} {:from :in-review, :to :draft, :signal :reject, :by "rita"}]}
                (wf/handle-signal! 1 {:type :reject, :by wf/rita, :comment "Split the costs by quarter"})))
    (is (match? {:workflow {:state :draft}} (get @wf/documents 1))))

  (testing "the diagram marks the document's state"
    (is (str/includes? (wf/diagram 1) "s1 --> s2 : approve [has-role reviewer, not-submitter] / record approved-by, notify submitter"))
    (is (str/includes? (wf/diagram 1) "class s0 current")))

  (testing "the submitter can't approve their own document"
    (wf/create-document! 2 :acme {:title "Travel", :amount 300})
    (wf/handle-signal! 2 {:type :submit, :by wf/rita})
    (is (= [:reject] (wf/actions-for 2 wf/rita)))
    (is (thrown-match? ExceptionInfo
                       {:type        ::tk/rejected-by-guard
                        :transitions [{:rejected-by-guards [{:guard [:not-submitter]}]}]}
                       (wf/handle-signal! 2 {:type :approve, :by wf/rita}))))

  (testing "a document can't enter a state whose value schema it doesn't match; nothing is saved"
    (wf/create-document! 4 :acme {:title "No amount"})
    (is (thrown-match? ExceptionInfo
                       {:type   ::tk/invalid-value
                        :state  :in-review
                        :errors [{:schema-errors {:amount ["missing required key"]}}]}
                       (wf/handle-signal! 4 {:type :submit, :by wf/ann})))
    (is (match? {:workflow {:state :draft}} (get @wf/documents 4))))

  (testing "signals are checked"
    (is (thrown-match? ExceptionInfo
                       {:type   ::tk/invalid-signal
                        :errors [{:schema-errors {:by {:roles ["missing required key"]}}}]}
                       (wf/handle-signal! 1 {:type :submit, :by {:id "ann"}}))))

  (testing "documents are checked against the Document schema when created"
    (is (thrown-match? ExceptionInfo
                       {:type   ::wf/invalid-document
                        :errors {:amount ["should be a positive int"]}}
                       (wf/create-document! 5 :acme {:title "Lots", :amount "lots"})))
    (is (not (contains? @wf/documents 5))))

  (testing "a new version with a typo is rejected before it's stored"
    (is (match? {:errors [{:type          ::tk/schema-error
                           :schema-errors {:states [nil {:transitions [{:guards [["invalid dispatch value"]]}]}]}}]}
                (wf/save-definition! :acme 2 (-> wf/definition-v2
                                                 (edn/read-string)
                                                 (assoc-in [:states 1 :transitions 0 :guards 0] [:has-rol :reviewer])
                                                 (pr-str)))))
    (is (not (contains? @wf/definitions [:acme 2]))))

  (testing "a new version with an invalid value schema is rejected"
    (is (match? {:errors [{:type ::tk/invalid-schema} {:type ::tk/invalid-schema}]}
                (wf/save-definition! :acme 3 (str/replace wf/definition-v2 "pos-int?" "no-such-schema?")))))

  (testing "new documents follow the new version, existing ones stay on theirs"
    (is (= {:saved [:acme 2]} (wf/save-definition! :acme 2 wf/definition-v2)))
    (wf/create-document! 3 :acme {:title "Laptops", :amount 4000})
    (wf/handle-signal! 3 {:type :submit, :by wf/ann})
    (is (= [:withdraw] (wf/actions-for 3 wf/ann)))
    (is (match? {:workflow {:customer :acme, :version 2, :state :draft}}
                (wf/handle-signal! 3 {:type :withdraw, :by wf/ann})))
    (is (= [] (wf/actions-for 2 wf/ann)))))
