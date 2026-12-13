(ns tilakone.eventless-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [tilakone.core :as tk]
            [tilakone.mermaid :as mermaid]
            [tilakone.validation :as v])
  #?(:clj (:import (clojure.lang ExceptionInfo))))

;; Guards are `[:small?]`, `[:in state]` or `[:flag? k]`; actions log
;; themselves, `[:set k]` also sets a flag in the value.

(defn- guard? [{:keys [guard active]} value]
  (case (first guard)
    :small? (< (:amount value) 1000)
    :in (contains? active (second guard))
    :flag? (get value (second guard))))

(defn- action! [{:keys [action]} value]
  (cond-> (update value :log (fnil conj []) action)
    (= :set (first action)) (assoc (second action) true)))

(defn- state [state-name & {:as more}]
  (merge {:name  state-name
          :enter {:actions [[:enter state-name]]}
          :leave {:actions [[:leave state-name]]}}
         more))

(def claim-machine
  (tk/compile
   {:states  [(state :submitted
                     :transitions [{:on :check, :to :checking, :actions [[:check]]}])
              (state :checking
                     :always [{:to :approved, :guards [[:small?]], :actions [[:approve]]}
                              {:to :manual-review}])
              (state :approved)
              (state :manual-review)]
    :guard?  guard?
    :action! action!}))

(deftest eventless-transitions-test
  (testing "taken after the signal's transition, the first one the guards allow"
    (is (= {:state :approved, :amount 10
            :log   [[:leave :submitted] [:check] [:enter :checking]
                    [:leave :checking] [:approve] [:enter :approved]]}
           (tk/apply-signal claim-machine {:state :submitted, :amount 10} :check)))
    (is (= :manual-review
           (:state (tk/apply-signal claim-machine {:state :submitted, :amount 5000} :check)))))

  (testing "transition returns the state after them all, and each step"
    (is (match? {:from        :submitted
                 :to          :approved
                 :transition  {:on :check}
                 :transitions [{:on :check} {:to :approved}]
                 :steps       [{:kind :signal, :from :submitted, :to :checking, :transitions [{:on :check}]}
                               {:kind :eventless, :from :checking, :to :approved, :transitions [{:to :approved}]}]}
                (tk/transition claim-machine {:state :submitted, :amount 10} :check))))

  (testing "without eventless steps, :steps has the signal's"
    (is (match? {:to    :checking
                 :steps [{:kind :signal, :from :submitted, :to :checking}]}
                (tk/transition (tk/update-state claim-machine :checking dissoc :always)
                               {:state :submitted, :amount 10}
                               :check))))

  (testing "transfers-to and allowed-signals follow them"
    (is (= :approved (tk/transfers-to claim-machine {:state :submitted, :amount 10} :check)))
    (is (= :manual-review (tk/transfers-to claim-machine {:state :submitted, :amount 5000} :check)))
    (is (= [:check] (tk/allowed-signals claim-machine {:state :submitted, :amount 10} [:check :other])))))

(deftest chained-steps-test
  (let [machine (tk/compile
                 {:states  [(state :a :transitions [{:on :go, :to :b, :actions [[:set :ready]]}])
                            (state :b :always [{:to :c, :guards [[:flag? :ready]], :actions [[:set :done]]}])
                            (state :c :always [{:to :d, :guards [[:flag? :done]]}])
                            (state :d)]
                  :guard?  guard?
                  :action! action!})]
    (testing "repeated until none is allowed; guards see what the earlier actions wrote"
      (is (match? {:value {:state :d, :ready true, :done true}
                   :steps [{:to :b} {:to :c} {:to :d}]}
                  (tk/transition machine {:state :a} :go))))

    (testing "transfers-to runs no actions, so guards that read their writes see the value as it is"
      (is (= :b (tk/transfers-to machine {:state :a} :go)))
      (is (= :d (tk/transfers-to machine {:state :a, :ready true, :done true} :go))))

    (testing "explain-signal runs the actions"
      (is (nil? (tk/explain-signal machine {:state :a} :go))))))

(deftest guards-and-actions-get-the-signal-test
  (let [seen    (atom [])
        machine (tk/compile
                 {:states  [{:name :a, :transitions [{:on tk/_, :to :b}]}
                            {:name :b, :always [{:to :c, :guards [:g], :actions [:x]}]}
                            {:name :c}]
                  :guard?  (fn [{:keys [signal]} _] (swap! seen conj [:guard signal]) true)
                  :action! (fn [{:keys [signal]} value] (swap! seen conj [:action signal]) value)})]
    (tk/apply-signal machine {:state :a} {:type :go, :id 1})
    (is (= [[:guard {:type :go, :id 1}] [:action {:type :go, :id 1}]] @seen))))

(deftest substates-test
  (testing "entering a state with substates checks its initial substate's :always"
    (let [machine (tk/compile
                   {:states  [(state :idle :transitions [{:on :start, :to :work}])
                              (state :work
                                     :states [(state :route
                                                     :always [{:to :big, :guards [[:in :never]]}
                                                              {:to :small}])
                                              (state :big)
                                              (state :small)])]
                    :guard?  guard?
                    :action! action!})]
      (is (= {:state {:work :small}
              :log   [[:leave :idle] [:enter :work] [:enter :route] [:leave :route] [:enter :small]]}
             (tk/apply-signal machine {:state :idle} :start)))))

  (testing "a parent's :always is taken from its substates, after theirs"
    (let [machine (tk/compile
                   {:states  [(state :open
                                     :always [{:to :closed, :guards [[:flag? :expired]]}]
                                     :states [(state :draft :transitions [{:on :edit, :actions [[:set :expired]]}])])
                              (state :closed)]
                    :guard?  guard?
                    :action! action!})]
      (is (= :closed (:state (tk/apply-signal machine {:state {:open :draft}} :edit)))))))

(deftest parallel-test
  (let [machine (tk/compile
                 {:states  [{:name   :fulfillment
                             :type   :parallel
                             :states [{:name   :payment
                                       :states [{:name :unpaid, :transitions [{:on :pay, :to :paid}]}
                                                {:name :paid}]}
                                      {:name   :shipping
                                       :states [{:name :waiting, :always [{:to :packing, :guards [[:in :paid]]}]}
                                                {:name :packing}]}]}]
                  :guard?  guard?
                  :action! action!})]
    (testing "a region's :always can wait for another region"
      (is (= {:fulfillment {:payment :paid, :shipping :packing}}
             (:state (tk/apply-signal machine {:state {:fulfillment {:payment :unpaid, :shipping :waiting}}} :pay)))))))

(deftest loop-test
  (let [machine (tk/compile {:states [{:name :a, :transitions [{:on :go, :to :b}]}
                                      {:name :b, :always [{:to :c}]}
                                      {:name :c, :always [{:to :b}]}]})]
    (is (thrown-match? ExceptionInfo
                       {:type   ::tk/eventless-loop
                        :signal :go
                        :states #(and (= 101 (count %)) (= [:b :c :b] (take 3 %)))}
                       (tk/apply-signal machine {:state :a} :go)))
    (testing "also from the queries: the definition is wrong"
      (is (thrown-match? ExceptionInfo
                         {:type ::tk/eventless-loop}
                         (tk/transfers-to machine {:state :a} :go))))))

(defn- checking-rejected
  "A validation whose runtime check rejects any value in `:checking`."
  []
  (reify
    v/Validation
    (-validator [_] (constantly true))
    (-explainer [_] (constantly nil))
    v/Checks
    (-checks [_ _]
      {:value (fn [value]
                (when (= :checking (:state value))
                  [{:type :checking, :message "stored :checking"}]))})))

(deftest only-the-settled-state-is-stored-test
  (testing "the state is written and checked once, after the last step"
    (let [writes  (atom [])
          machine (tk/compile claim-machine {:validation (checking-rejected)
                                             :set-state  (fn [_ value state]
                                                           (swap! writes conj state)
                                                           (assoc value :state state))})]
      (is (= :approved (:state (tk/apply-signal machine {:state :submitted, :amount 10} :check))))
      (is (= [:approved] @writes))))

  (testing "without eventless transitions, the stored :checking is checked"
    (let [machine (tk/compile (tk/update-state claim-machine :checking dissoc :always)
                              {:validation (checking-rejected)})]
      (is (thrown-match? ExceptionInfo
                         {:type ::tk/invalid-value}
                         (tk/apply-signal machine {:state :submitted, :amount 10} :check))))))

(deftest unhandled-test
  (testing ":unhandled :ignore is about the signal; no eventless step is no error"
    (let [machine (tk/compile claim-machine {:unhandled :ignore})]
      (is (nil? (tk/transition machine {:state :approved, :amount 10} :check)))
      (is (= :approved (:state (tk/apply-signal machine {:state :submitted, :amount 10} :check)))))))

(deftest validation-test
  (is (match? [{:type ::tk/unknown-target-state, :state :a, :to :nope}]
              (tk/explain {:states [{:name :a, :always [{:to :nope}]}]})))
  (is (match? [{:type ::tk/eventless-without-target, :state :a}]
              (tk/explain {:states [{:name :a, :always [{:guards [:g]}]}]})))
  (is (match? [{:type ::tk/eventless-loop, :state :a}]
              (tk/explain {:states [{:name :a, :always [{:to :a}]}]})))
  (is (match? [{:type ::tk/invalid-always, :state :a}]
              (tk/explain {:states [{:name :a, :always {:to :a}}]})))
  (testing "to itself with guards is fine"
    (is (nil? (tk/explain {:states [{:name :a, :always [{:to :a, :guards [:g]}]}]})))))

(deftest diagram-test
  (let [lines (set (str/split-lines (mermaid/transform claim-machine {:actions? false})))]
    (testing "an eventless edge is labelled with its guards, or not at all"
      (is (contains? lines "  s1 --> s2 : [[#58;small?]]"))
      (is (contains? lines "  s1 --> s3")))))
