(ns tilakone.start-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [tilakone.core :as tk])
  #?(:clj (:import (clojure.lang ExceptionInfo))))

;; The actions log what they got, so the tests can check what ran, in which
;; order, and with which context.

(defn- log [{:keys [action signal state source active]} value]
  (update value :log (fnil conj []) {:action action, :signal signal, :state state, :source source, :active active}))

(def claim-machine
  "A new claim starts in :route, which decides with :always where it goes."
  (tk/compile
   {:states  [{:name   :route
               :enter  {:actions [:created]}
               :always [{:to :manual-review, :guards [:big?]}
                        {:to :approved}]}
              {:name        :manual-review
               :enter       {:actions [:notify-handler]}
               :transitions [{:on :approve, :to :approved}]
               :states      [{:name :queued}
                             {:name :assigned}]}
              {:name :approved}]
    :guard?  (fn [{:keys [guard]} claim]
               (case guard
                 :big? (< 1000 (:amount claim))))
    :action! (fn [ctx claim] (log ctx claim))}))

(deftest routing-test
  (testing "the :always transitions of the first state decide where a new value goes"
    (is (= :approved (:state (tk/start claim-machine {:amount 200} :route))))
    (is (= {:manual-review :queued} (:state (tk/start claim-machine {:amount 5000} :route)))))

  (testing "the :enter actions run, outermost first, also of the states the :always transitions enter"
    (is (= [:created :notify-handler]
           (mapv :action (:log (tk/start claim-machine {:amount 5000} :route))))))

  (testing "the machine's first state is the default"
    (is (= :approved (:state (tk/start claim-machine {:amount 200}))))))

(deftest start-transition-test
  (is (= {:value       {:amount 200
                        :state  :approved
                        :log    [{:action :created, :signal nil, :state nil, :source nil, :active #{}}]}
          :signal      nil
          :from        nil
          :to          :approved
          :transition  {:to :route}
          :transitions [{:to :route} {:to :approved}]
          :steps       [{:kind :start, :from nil, :to :route, :transitions [{:to :route}]}
                        {:kind :eventless, :from :route, :to :approved, :transitions [{:to :approved}]}]}
         (tk/start-transition claim-machine {:amount 200} :route))))

(deftest substates-test
  (let [machine (tk/compile
                 {:states  [{:name   :order
                             :enter  {:actions [:enter-order]}
                             :type   :parallel
                             :states [{:name   :payment
                                       :enter  {:actions [:enter-payment]}
                                       :states [{:name :unpaid, :enter {:actions [:enter-unpaid]}}
                                                {:name :paid, :enter {:actions [:enter-paid]}}]}
                                      {:name   :shipping
                                       :enter  {:actions [:enter-shipping]}
                                       :states [{:name :packing, :enter {:actions [:enter-packing]}}]}]}]
                  :action! (fn [ctx value] (log ctx value))})]
    (testing "a parallel state enters its regions, and their :enter actions run outermost first"
      (let [value (tk/start machine {} :order)]
        (is (= {:order {:payment :unpaid, :shipping :packing}} (:state value)))
        (is (= [:enter-order :enter-payment :enter-unpaid :enter-shipping :enter-packing]
               (mapv :action (:log value))))))
    (testing "a substate enters its parents, and the other regions"
      (let [value (tk/start machine {} :paid)]
        (is (= {:order {:payment :paid, :shipping :packing}} (:state value)))
        (is (= [:enter-order :enter-payment :enter-paid :enter-shipping :enter-packing]
               (mapv :action (:log value))))))))

(deftest done-test
  (testing "a start in a final substate takes the parent's :done transitions"
    (let [machine {:states [{:name   :work
                             :done   [{:to :finished}]
                             :states [{:name :doing}
                                      {:name :did, :type :final}]}
                            {:name :finished}]}]
      (is (= {:state :finished} (tk/start machine {} :did)))
      (is (= {:state {:work :doing}} (tk/start machine {} :work))))))

(deftest without-actions-test
  (testing "without :enter actions or eventless transitions, start only writes the state"
    (let [machine {:states [{:name :draft, :transitions [{:on :submit, :to :sent}]}
                            {:name :sent}]}]
      (is (= {:id 1, :state :draft} (tk/start machine {:id 1} :draft))))))

(deftest state-storage-test
  (testing "the state is written as the machine writes it"
    (is (= {:status :approved}
           (dissoc (tk/start (tk/compile claim-machine {:state-path :status}) {:amount 200} :route) :amount :log))))
  (testing "the value's state before isn't read"
    (is (= :approved (:state (tk/start claim-machine {:amount 200, :state :nonsense} :route))))))

(deftest guards-test
  (let [machine {:states [{:name   :secret
                           :enter  {:guards [:cleared?]}
                           :states [{:name :briefing}]}
                          {:name :public}]
                 :guard? (fn [{:keys [guard signal]} value]
                           (case guard
                             :cleared? (and (nil? signal) (:cleared? value))))}]
    (testing "the :enter guards of the states entered allow the start"
      (is (= {:cleared? true, :state {:secret :briefing}} (tk/start machine {:cleared? true} :briefing))))
    (testing "or reject it, also with :unhandled :ignore"
      (is (thrown-match? ExceptionInfo
                         {:type        ::tk/rejected-by-guard
                          :signal      nil
                          :transitions [{:allow?             false
                                         :transition         {:to :briefing}
                                         :rejected-by-guards [{:guard :cleared?}]}]}
                         (tk/start machine {} :briefing)))
      (is (thrown-match? ExceptionInfo
                         {:type ::tk/rejected-by-guard}
                         (tk/start machine {} :briefing {:unhandled :ignore}))))))

(deftest errors-test
  (testing "an undefined state"
    (is (thrown-match? ExceptionInfo
                       {:type ::tk/unknown-state, :state :nope}
                       (tk/start claim-machine {} :nope))))
  (testing "eventless transitions that loop"
    (is (thrown-match? ExceptionInfo
                       {:type ::tk/eventless-loop}
                       (tk/start {:states [{:name :a, :always [{:to :b}]}
                                           {:name :b, :always [{:to :a}]}]}
                                 {}
                                 :a))))
  (testing "compile-only options"
    (is (thrown-match? ExceptionInfo
                       {:type ::tk/compile-only-option}
                       (tk/start claim-machine {} :route {:state-path :status})))))
