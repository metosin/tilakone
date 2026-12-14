(ns tilakone.final-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [tilakone.core :as tk]
            [tilakone.dot :as dot]
            [tilakone.mermaid :as mermaid]
            [tilakone.plantuml :as plantuml])
  #?(:clj (:import (clojure.lang ExceptionInfo))))

(defn- state [state-name & {:as more}]
  (merge {:name  state-name
          :enter {:actions [[:enter state-name]]}
          :leave {:actions [[:leave state-name]]}}
         more))

(defn- guard? [{:keys [guard]} value]
  (case (first guard)
    :flag? (get value (second guard))))

(defn- action! [{:keys [action]} value]
  (update value :log (fnil conj []) action))

(def order-machine
  (tk/compile
   {:states  [(state :new :transitions [{:on :place, :to :fulfillment}])
              (state :fulfillment
                     :type :parallel
                     :done [{:to :completed, :actions [[:complete]]}]
                     :states [(state :payment
                                     :states [(state :unpaid :transitions [{:on :pay, :to :paid}])
                                              (state :paid :type :final)])
                              (state :shipping
                                     :states [(state :packing :transitions [{:on :ship, :to :shipped}])
                                              (state :shipped :type :final)])])
              (state :completed :type :final)]
    :guard?  guard?
    :action! action!}))

(def placed {:state {:fulfillment {:payment :unpaid, :shipping :packing}}})

(deftest parallel-state-done-test
  (testing "one region done isn't enough"
    (is (= {:fulfillment {:payment :paid, :shipping :packing}}
           (:state (tk/apply-signal order-machine placed :pay)))))

  (testing "when every region is done, the :done transition is taken, after the final state's :enter actions"
    (let [paid (dissoc (tk/apply-signal order-machine placed :pay) :log)]
      (is (match? {:value {:state :completed
                           :log   [[:leave :packing] [:enter :shipped]
                                   [:leave :shipped] [:leave :shipping] [:leave :paid] [:leave :payment] [:leave :fulfillment]
                                   [:complete]
                                   [:enter :completed]]}
                   :to    :completed
                   :steps [{:kind :signal, :to {:fulfillment {:payment :paid, :shipping :shipped}}}
                           {:kind :eventless, :to :completed, :transitions [{:to :completed}]}]}
                  (tk/transition order-machine paid :ship)))))

  (testing "transfers-to reports the state after the :done transition"
    (is (= :completed (tk/transfers-to order-machine {:state {:fulfillment {:payment :paid, :shipping :packing}}} :ship)))))

(deftest done?-test
  (testing "a value in a top-level final state is done"
    (is (not (tk/done? order-machine placed)))
    (is (not (tk/done? order-machine {:state {:fulfillment {:payment :paid, :shipping :shipped}}})))
    (is (tk/done? order-machine {:state :completed})))

  (testing "the state is read as the machine was compiled to read it"
    (is (tk/done? (tk/compile order-machine {:state-path :status}) {:status :completed})))

  (testing "a done value has no transitions"
    (is (thrown-match? ExceptionInfo
                       {:type ::tk/missing-transition}
                       (tk/apply-signal order-machine {:state :completed} :place)))
    (is (= {:state :completed}
           (tk/apply-signal order-machine {:state :completed} :place {:unhandled :ignore}))))

  (testing "an invalid state isn't done"
    (is (not (tk/done? order-machine {:state :nope})))))

(deftest compound-state-done-test
  (let [machine (tk/compile
                 {:states  [(state :review
                                   :done [{:to :approved, :guards [[:flag? :ok]]}
                                          {:to :rejected}]
                                   :states [(state :pending :transitions [{:on :finish, :to :finished}])
                                            (state :finished :type :final)])
                            (state :approved :type :final)
                            (state :rejected :type :final)]
                  :guard?  guard?
                  :action! action!})]
    (testing "a state is done when its active substate is final; :done is selected like :always"
      (is (= :approved (:state (tk/apply-signal machine {:state {:review :pending}, :ok true} :finish))))
      (is (= :rejected (:state (tk/apply-signal machine {:state {:review :pending}} :finish)))))))

(deftest guard-rejected-done-fires-once-test
  (let [machine (tk/compile
                 {:states  [(state :review
                                   :transitions [{:on :approve, :actions [[:approve]]}]
                                   :done [{:to :approved, :guards [[:flag? :approved]]}]
                                   :states [(state :pending :transitions [{:on :finish, :to :finished}])
                                            (state :finished :type :final)])
                            (state :approved :type :final)]
                  :guard?  guard?
                  :action! (fn [{:keys [action]} value]
                             (cond-> (action! {:action action} value)
                               (= [:approve] action) (assoc :approved true)))})
        finished (tk/apply-signal machine {:state {:review :pending}} :finish)]
    (is (= {:review :finished} (:state finished)) "its guards reject it, so the state stays")
    (is (= {:review :finished} (:state (tk/apply-signal machine finished :approve)))
        "after a later signal, the guards would allow it, but :done is checked once, when the state becomes done")))

(deftest done-checked-again-when-done-again-test
  (let [machine (tk/compile
                 {:states  [(state :review
                                   :transitions [{:on :approve, :to :finished, :actions [[:approve]]}]
                                   :done [{:to :approved, :guards [[:flag? :approved]]}]
                                   :states [(state :pending :transitions [{:on :finish, :to :finished}])
                                            (state :finished :type :final)])
                            (state :approved :type :final)]
                  :guard?  guard?
                  :action! (fn [{:keys [action]} value]
                             (cond-> (action! {:action action} value)
                               (= [:approve] action) (assoc :approved true)))})
        finished (tk/apply-signal machine {:state {:review :pending}} :finish)]
    (testing "entering the final state again makes the state done again, so :done is checked again"
      (is (= {:review :finished} (:state finished)))
      (is (= :approved (:state (tk/apply-signal machine finished :approve)))))))

(deftest validation-test
  (is (match? [{:type ::tk/invalid-final-state, :state :end, :keys [:transitions]}]
              (tk/explain {:states [{:name :a, :transitions [{:on :x, :to :end}]}
                                    {:name :end, :type :final, :transitions [{:on :x, :to :a}]}]})))
  (is (match? [{:type ::tk/invalid-final-state, :state :end, :keys [:states]}]
              (tk/explain {:states [{:name :end, :type :final, :states [{:name :x}]}]})))
  (is (match? [{:type ::tk/done-without-substates, :state :a}]
              (tk/explain {:states [{:name :a, :done [{:to :b}]} {:name :b}]})))
  (is (match? [{:type ::tk/eventless-without-target, :state :a}]
              (tk/explain {:states [{:name :a, :done [{}], :states [{:name :b, :type :final}]}]})))
  (is (match? [{:type ::tk/unknown-target-state, :state :a, :to :nope}]
              (tk/explain {:states [{:name :a, :done [{:to :nope}], :states [{:name :b, :type :final}]}]})))
  (is (match? [{:type ::tk/unknown-state-type}]
              (tk/explain {:states [{:name :a, :type :finale}]}))))

(deftest diagram-test
  (testing "Mermaid and PlantUML: a final state has a transition to [*], in its parent"
    (let [mermaid (mermaid/transform order-machine {:actions? false})]
      (is (str/includes? mermaid "      state \"paid\" as s4\n      s4 --> [*]"))
      (is (str/includes? mermaid "  state \"completed\" as s8\n  s8 --> [*]"))
      (is (str/includes? mermaid "  s1 --> s8 : done\n")))
    (let [plantuml (plantuml/transform order-machine {:actions? false})]
      (is (str/includes? plantuml "    s4 --> [*]"))
      (is (str/includes? plantuml "s1 --> s8 : done\n"))))

  (testing "dot: a final state has a double border"
    (is (str/includes? (dot/transform order-machine {:actions? false}) "s8 [label=\"completed\", peripheries=\"2\"]"))))
