(ns tilakone.util-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [tilakone.util :as u])
  (:import (clojure.lang ExceptionInfo)))


; can't require tilakone.core, that would be circular dependency:
(def _ :tilakone.core/_)


;;
;; Generic utils:
;;


(def find-first #'u/find-first)


(deftest find-first-test
  (is (= 42 (find-first some? [nil 42 nil])))
  (is (nil? (find-first some? [nil nil]))))


;;
;; State:
;;


(deftest get-state-test
  (is (match? {:name :bar}
              (u/state {:states [{:name :foo}
                                               {:name :bar}
                                               {:name :boz}]}
                       :bar))))


(deftest current-state-test
  (is (match? {:name :bar}
              (u/current-state {:states [{:name :foo}
                                                       {:name :bar}
                                                       {:name :boz}]
                                :state  :bar}))))


;;
;; Test process:
;;


(def states [{:name        :a
              :enter       {:guards [:->a], :actions [:->a]}
              :stay        {:guards [:a], :actions [:a]}
              :leave       {:guards [:a->], :actions [:a->]}
              :transitions [{:on \a, :to :a, :guards [:a->a], :actions [:a->a]}
                                          {:on \b, :to :b, :guards [:a->b], :actions [:a->b]}
                                          {:on _,, :to :c, :guards [:a->c], :actions [:a->c]}]}
             {:name        :b
              :enter       {:guards [:->b], :actions [:->b]}
              :stay        {:guards [:b], :actions [:b]}
              :leave       {:guards [:b->], :actions [:b->]}
              :transitions [{:on \a, :to :a, :guards [:b->a], :actions [:b->a]}
                                          {:on \b, :to :b, :guards [:b->b], :actions [:b->b]}]}
             {:name  :c
              :enter {:guards [:->c], :actions [:->c]}}])


;;
;; Guards:
;;


(deftest apply-guards!-test
  (let [fsm    {:states states
                :state  :a
                :guard? (constantly false)}]

    (testing "stay in :a"
      (is (match? [{:guard :a->a, :result false}
                   {:guard :a, :result false}]
                  (u/apply-guards fsm :signal {:to :a, :guards [:a->a]}))))

    (testing "to :b"
      (is (match? [{:guard :a->}
                   {:guard :a->b}
                   {:guard :->b}]
                  (u/apply-guards fsm :signal {:to :b, :guards [:a->b]}))))))


;;
;; Transitions:
;;


(def get-transition-guards #'u/get-transition-guards)


(deftest get-transition-guards-test
  (let [fsm {:states states
             :state  :a}]
    (is (= [:a->a :a] (get-transition-guards fsm {:to :a, :guards [:a->a]})))
    (is (= [:a-> :a->b :->b] (get-transition-guards fsm {:to :b, :guards [:a->b]})))
    (is (= [:a-> :a->c :->c] (get-transition-guards fsm {:to :c, :guards [:a->c]})))))


(deftest get-transition-test
  (let [fsm        {:states states
                    :state  :a}
        with-allow (fn [ctx allow]
                     (assoc ctx :guard?
                                (fn [{:keys [guard]} _value]
                                  (allow guard))))]

    (testing "with signal \\a, possible transitions are to :a and to :c"
      (is (match? [{:to :a}, {:to :c}] (u/get-transitions fsm \a))))

    (testing "allow stay in a (:a->a and :a) and to c (a->, a->c and ->c), first is to :a"
      (let [ctx (with-allow fsm #{:a->a :a :a-> :a->c :->c})]
        (is (match? {:to :a} (u/get-transition ctx \a)))))

    (testing "disallowing just :a->a (stay in :a) causes selection to be :c"
      (let [ctx (with-allow fsm #{:a :a-> :a->c :->c})]
        (is (match? {:to :c} (u/get-transition ctx \a)))))

    (testing "disallowing just :a (stay in :a) causes selection to be :c"
      (let [ctx (with-allow fsm #{:a->a :a-> :a->c :->c})]
        (is (match? {:to :c} (u/get-transition ctx \a)))))

    (testing "disallowing also :->c (enter :c) causes none to be available"
      (let [ctx (with-allow fsm #{:a->a :a-> :a->c})]
        (is (thrown-match? ExceptionInfo
                           {:type       :tilakone.core/rejected-by-guard
                            :state       :a
                            :signal      \a
                            :transitions [{:allow?             false
                                                         :transition         {:to :a}
                                                         :rejected-by-guards [{:guard  :a
                                                                                             :allow? false}]}
                                                        {:allow?             false
                                                         :transition         {:to :c}
                                                         :rejected-by-guards [{:guard  :->c
                                                                                             :allow? false}]}]}
                           (u/get-transition ctx \a)))))

    (testing "in state :b signal \\x is not allowed"
      (let [ctx (-> fsm
                    (assoc :state :b)
                    (assoc :signal \x))]
        (is (thrown-match? ExceptionInfo
                           {:type  :tilakone.core/missing-transition
                            :state  :b
                            :signal \x}
                           (u/get-transition ctx \x)))))))

(deftest get-transition-runs-guards-test
  (let [trace      (atom [])
        with-allow (fn [allow]
                     {:states states
                      :state  :a
                      :guard? (fn [{:keys [guard]} _value]
                                              (swap! trace conj guard)
                                              (allow guard))})]
    (testing "guards of the transitions after the first allowed one are not run"
      (reset! trace [])
      (is (match? {:to :a} (u/get-transition (with-allow #{:a->a :a}) \a)))
      (is (= [:a->a :a] @trace)))

    (testing "guards of a transition stop at the first one that rejects it"
      (reset! trace [])
      (is (match? {:to :c} (u/get-transition (with-allow #{:a :a-> :a->c :->c}) \a)))
      (is (= [:a->a :a-> :a->c :->c] @trace)))))


;;
;; Actions:
;;


(deftest apply-actions-test
  (let [fsm {:states  states
             :state   :a
             :action! (fn [{:keys [signal action]} value]
                        (conj value [signal action]))
             :value   []}]
    (testing "returns the value updated by the actions"
      (is (= [[:signal :a->a]
              [:signal :a]]
             (u/apply-actions fsm :signal {:to :a, :actions [:a->a]})))

      (is (= [[:signal :a->]
              [:signal :a->b]
              [:signal :->b]]
             (u/apply-actions fsm :signal {:to :b, :actions [:a->b]}))))))
