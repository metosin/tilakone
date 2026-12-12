(ns tilakone.core-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [tilakone.core :as tk :refer [_]])
  (:import (clojure.lang ExceptionInfo)))


(def states [{:name        :a
              :enter       {:guards  [:->a]
                                :actions [:->a]}
              :stay        {:guards  [:a]
                                :actions [:a]}
              :leave       {:guards  [:a->]
                                :actions [:a->]}
              :transitions [{:on      \a
                                 :to      :a
                                 :guards  [:a->a]
                                 :actions [:a->a]}

                                {:on      \b
                                 :to      :b
                                 :guards  [:a->b]
                                 :actions [:a->b]}

                                {:on     _
                                 :to     :c
                                 :guards [:a->c], :actions [:a->c]}]}

             {:name        :b
              :enter       {:guards  [:->b]
                                :actions [:->b]}
              :stay        {:guards  [:b]
                                :actions [:b]}
              :leave       {:guards  [:b->]
                                :actions [:b->]}
              :transitions [{:on      \a
                                 :to      :a
                                 :guards  [:b->a]
                                 :actions [:b->a]}

                                {:on      \b
                                 :to      :b
                                 :guards  [:b->b]
                                 :actions [:b->b]}]}

             {:name  :c
              :enter {:guards  [:->c]
                          :actions [:->c]}}])



(deftest apply-signal-test
  (let [process {:states  states
                 :state   :a
                 :guard?  (constantly true)
                 :action! (fn [{:keys [signal action]} value]
                                (conj value [signal action]))
                 :value       []}]
    (is (match? {:state :a
                 :value     [[\a :a->a]
                             [\a :a]]}
                (tk/apply-signal process \a)))

    (is (match? {:state :b
                 :value     [[\b :a->]
                             [\b :a->b]
                             [\b :->b]]}
                (tk/apply-signal process \b)))

    (is (match? {:state :c
                 :value     [[\x :a->]
                             [\x :a->c]
                             [\x :->c]]}
                (tk/apply-signal process \x))))

  (let [process {:states  states
                 :state   :b
                 :guard?  (constantly true)
                 :action! (fn [{:keys [signal action]} value]
                                (conj value [signal action]))
                 :value       []}]
    (is (match? {:state :a
                 :value     [[\a :b->]
                             [\a :b->a]
                             [\a :->a]]}
                (tk/apply-signal process \a)))

    (is (match? {:state :b
                 :value     [[\b :b->b]
                             [\b :b]]}
                (tk/apply-signal process \b)))

    (is (thrown-match? ExceptionInfo
                       {:type  ::tk/missing-transition
                        :state  :b
                        :signal \x}
                       (tk/apply-signal process \x)))))


(deftest apply-guards-test
  (let [with-allow (fn [allow]
                     {:states states
                      :state  :a
                      :guard? (fn [{:keys [guard]} _value]
                                (allow guard))})]
    (testing "don't allow anything, report all transitions with all guards returning `false`"
      (is (match? [[{:to :a} [{:guard :a->a, :allow? false}
                                  {:guard :a,,,, :allow? false}]]
                   [{:to :c} [{:guard :a->,, :allow? false}
                                  {:guard :a->c, :allow? false}
                                  {:guard :->c,, :allow? false}]]]
                  (tk/apply-guards (with-allow #{}) \a))))

    (testing "allow :a->a"
      (is (match? [[{:to :a} [{:guard :a->a, :allow? true}
                                  {:guard :a,,,, :allow? false}]]
                   [{:to :c} [{:guard :a->,, :allow? false}
                                  {:guard :a->c, :allow? false}
                                  {:guard :->c,, :allow? false}]]]
                  (tk/apply-guards (with-allow #{:a->a}) \a))))

    (testing "allow :a->a and :a"
      (is (match? [[{:to :a} [{:guard :a->a, :allow? true}
                                  {:guard :a,,,, :allow? true}]]
                   [{:to :c} [{:guard :a->,, :allow? false}
                                  {:guard :a->c, :allow? false}
                                  {:guard :->c,, :allow? false}]]]
                  (tk/apply-guards (with-allow #{:a->a :a}) \a))))

    (testing "allow :a->a, :a, :a->, :a->c and :->c"
      (is (match? [[{:to :a} [{:guard :a->a, :allow? true}
                                  {:guard :a,,,, :allow? true}]]
                   [{:to :c} [{:guard :a->,, :allow? true}
                                  {:guard :a->c, :allow? true}
                                  {:guard :->c,, :allow? true}]]]
                  (tk/apply-guards (with-allow #{:a->a :a :a-> :a->c :->c}) \a))))))


(deftest transfers-to-test
  (let [with-allow (fn [allow]
                     {:states states
                      :state  :a
                      :guard? (fn [{:keys [guard]} _value] (allow guard))})]
    (testing "don't allow anything, can't transfer anywhere"
      (is (nil? (tk/transfers-to (with-allow #{}) \a))))

    (testing "allow :a->a and :a"
      (is (= :a (tk/transfers-to (with-allow #{:a->a :a}) \a))))

    (testing "allow :a->, :a->c and :->c"
      (is (= :c (tk/transfers-to (with-allow #{:a-> :a->c :->c}) \a))))

    (testing "allow :a->a, :a, :a->, :a->c and :->c"
      (is (= :a (tk/transfers-to (with-allow #{:a->a :a :a-> :a->c :->c}) \a))))))


(deftest state-in-guards-and-actions
  (let [trace   (atom [])
        guard?  (fn [{:keys [guard state from-state to-state]} _value]
                  (swap! trace conj [guard {:state      state
                                            :from-state from-state
                                            :to-state   to-state}])
                  true)
        action! (fn [{:keys [action state from-state to-state]} value]
                  (swap! trace conj [action {:state      state
                                             :from-state from-state
                                             :to-state   to-state}])
                  value)
        states  [{:name        :a
                  :leave       {:guards  [:leave-a?]
                                    :actions [:leave-a!]}
                  :transitions [{:on      :signal
                                     :to      :b
                                     :guards  [:transition?]
                                     :actions [:transition!]}]}

                 {:name  :b
                  :enter {:guards  [:enter-b?]
                              :actions [:enter-b!]}}]
        fsm     {:states  states
                 :state   :a
                 :guard?  guard?
                 :action! action!}
        fsm'    (tk/apply-signal fsm :signal)]
    (testing "FSM state is changed to :b"
      (is (match? {:state :b} fsm')))
    (testing "Trace shows guards and actions in the order they were executed, and the states they saw"
      (is (match? [[:leave-a? {:state :a}]
                   [:transition? {:state :a}]
                   [:enter-b? {:state :a}]
                   [:leave-a! {:state :a}]
                   [:transition! {:state :a}]
                   [:enter-b! {:state :a}]]
                  @trace)))))


(deftest value-test
  (let [fsm {:states  [{:name        :draft
                        :transitions [{:on      :submit
                                       :to      :submitted
                                       :guards  [:complete?]
                                       :actions [:mark-submitted]}]}
                       {:name :submitted}]
             :state   :draft
             :guard?  (fn [{:keys [guard]} value]
                        (case guard
                          :complete? (:complete? value)))
             :action! (fn [{:keys [action] :as fsm} value]
                        (case action
                          :mark-submitted (assoc value
                                                 :submitted? true
                                                 ; What the callbacks see of the FSM:
                                                 :fsm-keys (set (keys fsm)))))}]

    (testing "guards get the value"
      (is (thrown-match? ExceptionInfo
                         {:type :tilakone.core/rejected-by-guard}
                         (tk/apply-signal (assoc fsm :value {:complete? false}) :submit)))
      (is (= :submitted (tk/transfers-to (assoc fsm :value {:complete? true}) :submit))))

    (testing "actions return the new value"
      (is (match? {:state :submitted
                   :value {:complete? true, :submitted? true}}
                  (tk/apply-signal (assoc fsm :value {:complete? true}) :submit))))

    (testing "callbacks get the FSM without the value, with the signal and the action"
      (let [{:keys [fsm-keys]} (:value (tk/apply-signal (assoc fsm :value {:complete? true}) :submit))]
        (is (contains? fsm-keys :signal))
        (is (contains? fsm-keys :action))
        (is (not (contains? fsm-keys :value)))))

    (testing "application data can use the same keys as tilakone"
      (is (match? {:state :submitted
                   :value {:state :whatever, :states [], :complete? true}}
                  (tk/apply-signal (assoc fsm :value {:state :whatever, :states [], :complete? true}) :submit))))))


(deftest missing-callback-test
  (let [fsm {:states [{:name        :draft
                       :transitions [{:on :submit, :to :submitted, :guards [:has-title?]}
                                     {:on :touch, :actions [:touch]}]}
                      {:name :submitted}]
             :state  :draft}]

    (testing "a definition without functions is valid, and can be queried where no guards run"
      (is (nil? (tk/validate fsm))))

    (testing "running a guard without :guard? throws"
      (is (thrown-match? ExceptionInfo
                         {:type   ::tk/missing-guard-fn
                          :state  :draft
                          :signal :submit
                          :guard  :has-title?}
                         (tk/apply-signal fsm :submit)))
      (is (thrown-with-msg? ExceptionInfo
                            #"guard :has-title\? in state \[:draft\], but the FSM has no :guard\? function"
                            (tk/apply-signal fsm :submit))))

    (testing "running an action without :action! throws"
      (is (thrown-match? ExceptionInfo
                         {:type   ::tk/missing-action-fn
                          :state  :draft
                          :signal :touch
                          :action :touch}
                         (tk/apply-signal fsm :touch))))

    (testing "transfers-to doesn't need :action!"
      (is (= :submitted (tk/transfers-to (assoc fsm :guard? (constantly true)) :submit))))))
