(ns example.examples-test
  "Runs the examples under examples/, so they can't go stale."
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [matcher-combinators.test]
            [tilakone.core :as tk]
            [tilakone.registry :as registry]
            [tilakone.schema :as tks]
            [example.count-ab-example :as count-ab]
            [example.fn-actions-and-guards :as fn-actions]
            [example.light-machine :as light]
            [example.simple :as simple]
            [example.document-workflow :as wf]
            [example.order-fulfillment :as of]
            [example.insurance-claim :as claim])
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
      (reset! of/orders {})
      (reset! claim/claims {})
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
    (is (match? {:type        ::tk/rejected-by-guard
                 :transitions [{:rejected-by-guards [{:guard [:not-submitter]}]}]}
                (wf/why-not 2 {:type :approve, :by wf/rita})))
    (is (nil? (wf/why-not 2 {:type :reject, :by wf/rita, :comment "No"})))
    (is (thrown-match? ExceptionInfo
                       {:type        ::tk/rejected-by-guard
                        :transitions [{:rejected-by-guards [{:guard [:not-submitter]}]}]}
                       (wf/handle-signal! 2 {:type :approve, :by wf/rita}))))

  (testing "a document can't enter a state whose value schema it doesn't match; nothing is saved"
    (wf/create-document! 4 :acme {:title "No amount"})
    (is (= [:submit] (wf/actions-for 4 wf/ann)) "actions-for only runs the guards")
    (is (match? {:type   ::tk/invalid-value
                 :state  :in-review
                 :errors [{:schema-errors {:amount ["missing required key"]}}]}
                (wf/why-not 4 {:type :submit, :by wf/ann})))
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

(deftest order-fulfillment-test
  (testing "the default process, with signals from other systems"
    (of/create-order! 1 :acme 120)
    (is (= [:payment-received :cancel] (of/next-steps 1)))
    (is (match? {:status :new, :paid 100} (of/handle-signal! 1 {:type :payment-received, :amount 100}))
        "a part payment is recorded")
    (is (match? {:status :paid, :paid 120} (of/handle-signal! 1 {:type :payment-received, :amount 20}))
        "when the payments cover the total, the eventless transition moves the order on")
    (of/handle-signal! 1 {:type :picked})
    (is (= {:id       1, :customer :acme, :status :shipped, :total 120, :paid 120, :tracking "JJ123"
            :history  [{:from :new, :to :new, :signal :payment-received}
                       {:from :new, :to :paid, :signal :payment-received}
                       {:from :paid, :to :picked, :signal :picked}
                       {:from :picked, :to :shipped, :signal :shipped}]}
           (of/handle-signal! 1 {:type :shipped, :tracking "JJ123"}))))

  (testing "signals from other systems are checked"
    (of/create-order! 7 :acme 10)
    (of/handle-signal! 7 {:type :payment-received, :amount 10})
    (of/handle-signal! 7 {:type :picked})
    (is (thrown-match? ExceptionInfo
                       {:type ::tk/invalid-signal, :errors [{:schema-errors {:tracking ["missing required key"]}}]}
                       (of/handle-signal! 7 {:type :shipped}))))

  (testing "bigco's variant: paid large orders need approval before they're fulfilled"
    (of/create-order! 2 :bigco 25000)
    (is (match? {:status :new, :paid 10000} (of/handle-signal! 2 {:type :payment-received, :amount 10000})))
    (is (= :awaiting-approval (:status (of/handle-signal! 2 {:type :payment-received, :amount 15000}))))
    (is (= [{:type :approved}]
           (tk/allowed-signals (of/process-for :bigco) (get @of/orders 2)
                               [{:type :approved} {:type :picked}])))
    (is (match? {:status :paid, :approved? true} (of/handle-signal! 2 {:type :approved})))
    (of/create-order! 6 :bigco 500)
    (is (= :paid (:status (of/handle-signal! 6 {:type :payment-received, :amount 500})))))

  (testing "the approval guard's limit in the diagram"
    (is (str/includes? (of/diagram :bigco)
                       "s0 --> s6 : [paid-in-full, needs-approval (limit 10000)]"))
    (is (str/includes? (of/diagram :megacorp) "[paid-in-full, needs-approval (limit 50000)]")))

  (testing "megacorp's variant: the same flow, with a higher limit"
    (of/create-order! 4 :megacorp 25000)
    (is (= :paid (:status (of/handle-signal! 4 {:type :payment-received, :amount 25000}))))
    (of/create-order! 5 :megacorp 60000)
    (is (= :awaiting-approval (:status (of/handle-signal! 5 {:type :payment-received, :amount 60000}))))
    (is (match? {:status :cancelled, :refunded 60000} (of/handle-signal! 5 {:type :cancel, :reason "Too late"}))))

  (testing "the limit is checked by the guard's schema when a variant is compiled"
    (is (thrown-match? ExceptionInfo
                       {:type   ::tk/invalid-machine
                        :errors [{:type          ::tk/schema-error
                                  :schema-errors {:states [{:always [{:guards [nil [nil ["should be a positive int"]]]}]}]}}]}
                       (registry/compile (of/with-approval of/default-process "10000") of/registry
                                         {:validation of/validation}))))

  (testing "smallshop's variant: no picking"
    (of/create-order! 3 :smallshop 80)
    (of/handle-signal! 3 {:type :payment-received, :amount 80})
    (is (= [:shipped :cancel] (of/next-steps 3)))
    (is (str/includes? (of/diagram :smallshop 3) "s1 --> s2 : shipped / record-tracking"))
    (is (str/includes? (of/diagram :smallshop 3) "class s1 current"))
    (is (not (str/includes? (of/diagram :smallshop) "picked"))))

  (testing "a broken variant is caught when it's checked"
    (is (match? [{:type ::tk/unknown-target-state, :to :picked}]
                (tk/explain (tk/remove-states of/default-process [:picked]))))))

(deftest insurance-claim-test
  (testing "the assessment's regions run side by side, and one signal can move several"
    (claim/report-claim! 1 2000)
    (is (= #{:awaiting-inspection :awaiting-documents :waiting-for-documents}
           (:states (claim/handle-signal! 1 {:type :start-assessment}))))
    (is (= [:open :assessment :inspection :awaiting-inspection :coverage :awaiting-documents
            :fraud-check :waiting-for-documents]
           (tk/active-states claim/process (get @claim/claims 1))))
    (is (match? {:states  #{:awaiting-inspection :checking-policy :screening}
                 :history [{:signal :start-assessment, :transitions 1}
                           {:signal      :documents-received
                            :to          {:open {:assessment {:inspection  :awaiting-inspection
                                                              :coverage    :checking-policy
                                                              :fraud-check :screening}}}
                            :transitions 2}]}
                (claim/handle-signal! 1 {:type :documents-received})))
    (is (= [1] (claim/claims-in :awaiting-inspection)))
    (is (= {:approved [:inspected :policy-checked :cleared :covered]
            :rejected [:inspected :policy-checked :cleared]}
           (claim/why-not 1 {:type :decide}))
        "every check the decision waits for")
    (is (= [:inspection-report :reinspect :new-evidence :decide :withdraw :policy-checked :screening-passed :fraud-suspected]
           (claim/next-steps 1))))

  (testing "the decision waits for all checks, in all regions"
    (claim/handle-signal! 1 {:type :inspection-report, :estimate 1500})
    (claim/handle-signal! 1 {:type :policy-checked, :covered? true})
    (is (= {:approved [:cleared], :rejected [:cleared]} (claim/why-not 1 {:type :decide})))
    (is (thrown-match? ExceptionInfo
                       {:type   ::tk/rejected-by-guard
                        :states [:inspected :covered :screening]}
                       (claim/handle-signal! 1 {:type :decide})))
    (is (= #{:inspected :covered :cleared} (:states (claim/handle-signal! 1 {:type :screening-passed})))
        "all checks have ended, but the claim is too big for the :done transitions")
    (is (nil? (claim/why-not 1 {:type :decide})))
    (is (match? {:states #{:approved}, :payout 1200}
                (claim/handle-signal! 1 {:type :decide})))
    (is (not (tk/done? claim/process (get @claim/claims 1))))
    (is (= #{:closed} (:states (claim/handle-signal! 1 {:type :payment-made}))))
    (is (tk/done? claim/process (get @claim/claims 1))))

  (testing "when the last check ends, :done decides the clear cases"
    (claim/report-claim! 4 600)
    (claim/handle-signal! 4 {:type :start-assessment})
    (claim/handle-signal! 4 {:type :documents-received})
    (claim/handle-signal! 4 {:type :inspection-report, :estimate 500})
    (claim/handle-signal! 4 {:type :policy-checked, :covered? true})
    (let [claim (claim/handle-signal! 4 {:type :screening-passed})]
      (is (match? {:states #{:approved}, :payout 200} claim)
          "a small covered claim is approved")
      (is (= {:signal :screening-passed, :to {:open {:decision :approved}}, :transitions 2}
             (peek (:history claim)))
          "the :done transition is a second step of the same signal"))
    (claim/report-claim! 5 5000)
    (claim/handle-signal! 5 {:type :start-assessment})
    (claim/handle-signal! 5 {:type :documents-received})
    (claim/handle-signal! 5 {:type :inspection-report, :estimate 4000})
    (claim/handle-signal! 5 {:type :screening-passed})
    (is (= #{:rejected} (:states (claim/handle-signal! 5 {:type :policy-checked, :covered? false})))
        "an uncovered claim is rejected"))

  (testing ":reinspect is on the region, so it works after the inspection has ended"
    (claim/report-claim! 6 5000)
    (claim/handle-signal! 6 {:type :start-assessment})
    (claim/handle-signal! 6 {:type :inspection-report, :estimate 4000})
    (is (contains? (:states (claim/handle-signal! 6 {:type :reinspect})) :awaiting-inspection))
    (is (= {:awaiting-inspection [:inspected]} (claim/why-not 6 {:type :reinspect}))
        "but not before"))

  (testing "new evidence restarts every check"
    (claim/report-claim! 2 5000)
    (claim/handle-signal! 2 {:type :start-assessment})
    (claim/handle-signal! 2 {:type :documents-received})
    (claim/handle-signal! 2 {:type :inspection-report, :estimate 4000})
    (is (match? {:states   #{:awaiting-inspection :awaiting-documents :waiting-for-documents}
                 :evidence ["Photos of earlier damage"]}
                (claim/handle-signal! 2 {:type :new-evidence, :note "Photos of earlier damage"}))))

  (testing "a confirmed fraud leaves the whole assessment, an appeal starts it again, and :withdraw works anywhere"
    (claim/handle-signal! 2 {:type :documents-received})
    (claim/handle-signal! 2 {:type :fraud-suspected})
    (is (= [2] (claim/claims-in :investigation)))
    (is (= #{:rejected} (:states (claim/handle-signal! 2 {:type :fraud-confirmed}))))
    (is (= #{:awaiting-inspection :awaiting-documents :waiting-for-documents}
           (:states (claim/handle-signal! 2 {:type :appeal}))))
    (is (= #{:withdrawn} (:states (claim/handle-signal! 2 {:type :withdraw})))))

  (testing "signals and values are checked"
    (claim/report-claim! 3 800)
    (claim/handle-signal! 3 {:type :start-assessment})
    (is (match? {:type ::tk/invalid-signal} (claim/why-not 3 {:type :inspection-report})))
    (is (thrown-match? ExceptionInfo
                       {:type ::tk/invalid-signal}
                       (claim/handle-signal! 3 {:type :inspection-report})))
    (is (= #{:awaiting-inspection :awaiting-documents :waiting-for-documents}
           (:states (get @claim/claims 3)))))

  (testing "the diagram shows the regions, and marks the claim's states"
    (let [diagram (claim/diagram 3)]
      (is (str/includes? diagram "      --\n"))
      (is (str/includes? diagram "s14 --> s20 : fraud-confirmed"))
      (is (str/includes? diagram "class s4 current\n  class s7 current\n  class s12 current")))))
