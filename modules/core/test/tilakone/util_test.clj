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
  (is (match? {:tilakone.core/name :bar}
              (u/state {:tilakone.core/states [{:tilakone.core/name :foo}
                                               {:tilakone.core/name :bar}
                                               {:tilakone.core/name :boz}]}
                       :bar))))


(deftest current-state-test
  (is (match? {:tilakone.core/name :bar}
              (u/current-state {:tilakone.core/states [{:tilakone.core/name :foo}
                                                       {:tilakone.core/name :bar}
                                                       {:tilakone.core/name :boz}]
                                :tilakone.core/state  :bar}))))


;;
;; Test process:
;;


(def states [{:tilakone.core/name        :a
              :tilakone.core/enter       {:tilakone.core/guards [:->a], :tilakone.core/actions [:->a]}
              :tilakone.core/stay        {:tilakone.core/guards [:a], :tilakone.core/actions [:a]}
              :tilakone.core/leave       {:tilakone.core/guards [:a->], :tilakone.core/actions [:a->]}
              :tilakone.core/transitions [{:tilakone.core/on \a, :tilakone.core/to :a, :tilakone.core/guards [:a->a], :tilakone.core/actions [:a->a]}
                                          {:tilakone.core/on \b, :tilakone.core/to :b, :tilakone.core/guards [:a->b], :tilakone.core/actions [:a->b]}
                                          {:tilakone.core/on _,, :tilakone.core/to :c, :tilakone.core/guards [:a->c], :tilakone.core/actions [:a->c]}]}
             {:tilakone.core/name        :b
              :tilakone.core/enter       {:tilakone.core/guards [:->b], :tilakone.core/actions [:->b]}
              :tilakone.core/stay        {:tilakone.core/guards [:b], :tilakone.core/actions [:b]}
              :tilakone.core/leave       {:tilakone.core/guards [:b->], :tilakone.core/actions [:b->]}
              :tilakone.core/transitions [{:tilakone.core/on \a, :tilakone.core/to :a, :tilakone.core/guards [:b->a], :tilakone.core/actions [:b->a]}
                                          {:tilakone.core/on \b, :tilakone.core/to :b, :tilakone.core/guards [:b->b], :tilakone.core/actions [:b->b]}]}
             {:tilakone.core/name  :c
              :tilakone.core/enter {:tilakone.core/guards [:->c], :tilakone.core/actions [:->c]}}])


;;
;; Guards:
;;


(deftest apply-guards!-test
  (let [fsm    {:tilakone.core/states states
                :tilakone.core/state  :a
                :tilakone.core/guard? (fn [_]
                                        false)}]

    (testing "stay in :a"
      (is (match? [{:tilakone.core/guard :a->a, :tilakone.core/result false}
                   {:tilakone.core/guard :a, :tilakone.core/result false}]
                  (u/apply-guards fsm :signal {:tilakone.core/to :a, :tilakone.core/guards [:a->a]}))))

    (testing "to :b"
      (is (match? [{:tilakone.core/guard :a->}
                   {:tilakone.core/guard :a->b}
                   {:tilakone.core/guard :->b}]
                  (u/apply-guards fsm :signal {:tilakone.core/to :b, :tilakone.core/guards [:a->b]}))))))


;;
;; Transitions:
;;


(def get-transition-guards #'u/get-transition-guards)


(deftest get-transition-guards-test
  (let [fsm {:tilakone.core/states states
             :tilakone.core/state  :a}]
    (is (= [:a->a :a] (get-transition-guards fsm {:tilakone.core/to :a, :tilakone.core/guards [:a->a]})))
    (is (= [:a-> :a->b :->b] (get-transition-guards fsm {:tilakone.core/to :b, :tilakone.core/guards [:a->b]})))
    (is (= [:a-> :a->c :->c] (get-transition-guards fsm {:tilakone.core/to :c, :tilakone.core/guards [:a->c]})))))


(deftest get-transition-test
  (let [fsm        {:tilakone.core/states states
                    :tilakone.core/state  :a}
        with-allow (fn [ctx allow]
                     (assoc ctx :tilakone.core/guard?
                                (fn [{:tilakone.core/keys [guard]}]
                                  (allow guard))))]

    (testing "with signal \\a, possible transitions are to :a and to :c"
      (is (match? [{:tilakone.core/to :a}, {:tilakone.core/to :c}] (u/get-transitions fsm \a))))

    (testing "allow stay in a (:a->a and :a) and to c (a->, a->c and ->c), first is to :a"
      (let [ctx (with-allow fsm #{:a->a :a :a-> :a->c :->c})]
        (is (match? {:tilakone.core/to :a} (u/get-transition ctx \a)))))

    (testing "disallowing just :a->a (stay in :a) causes selection to be :c"
      (let [ctx (with-allow fsm #{:a :a-> :a->c :->c})]
        (is (match? {:tilakone.core/to :c} (u/get-transition ctx \a)))))

    (testing "disallowing just :a (stay in :a) causes selection to be :c"
      (let [ctx (with-allow fsm #{:a->a :a-> :a->c :->c})]
        (is (match? {:tilakone.core/to :c} (u/get-transition ctx \a)))))

    (testing "disallowing also :->c (enter :c) causes none to be available"
      (let [ctx (with-allow fsm #{:a->a :a-> :a->c})]
        (is (thrown-match? ExceptionInfo
                           {:tilakone.core/error       :tilakone.core/rejected-by-guard
                            :tilakone.core/state       :a
                            :tilakone.core/signal      \a
                            :tilakone.core/transitions [{:tilakone.core/allow?             false
                                                         :tilakone.core/transition         {:tilakone.core/to :a}
                                                         :tilakone.core/rejected-by-guards [{:tilakone.core/guard  :a
                                                                                             :tilakone.core/allow? false}]}
                                                        {:tilakone.core/allow?             false
                                                         :tilakone.core/transition         {:tilakone.core/to :c}
                                                         :tilakone.core/rejected-by-guards [{:tilakone.core/guard  :->c
                                                                                             :tilakone.core/allow? false}]}]}
                           (u/get-transition ctx \a)))))

    (testing "in state :b signal \\x is not allowed"
      (let [ctx (-> fsm
                    (assoc :tilakone.core/state :b)
                    (assoc :tilakone.core/signal \x))]
        (is (thrown-match? ExceptionInfo
                           {:tilakone.core/error  :tilakone.core/missing-transition
                            :tilakone.core/state  :b
                            :tilakone.core/signal \x}
                           (u/get-transition ctx \x)))))))

(deftest get-transition-runs-guards-test
  (let [trace      (atom [])
        with-allow (fn [allow]
                     {:tilakone.core/states states
                      :tilakone.core/state  :a
                      :tilakone.core/guard? (fn [{:tilakone.core/keys [guard]}]
                                              (swap! trace conj guard)
                                              (allow guard))})]
    (testing "guards of the transitions after the first allowed one are not run"
      (reset! trace [])
      (is (match? {:tilakone.core/to :a} (u/get-transition (with-allow #{:a->a :a}) \a)))
      (is (= [:a->a :a] @trace)))

    (testing "guards of a transition stop at the first one that rejects it"
      (reset! trace [])
      (is (match? {:tilakone.core/to :c} (u/get-transition (with-allow #{:a :a-> :a->c :->c}) \a)))
      (is (= [:a->a :a-> :a->c :->c] @trace)))))


;;
;; Actions:
;;


(deftest apply-actions-test
  (let [fsm {:tilakone.core/states  states
             :tilakone.core/state   :a
             :tilakone.core/action! (fn [{:tilakone.core/keys [signal action] :as fsm}]
                                      (update fsm :trace conj [signal action]))
             :trace                 []}]
    (is (match? {:trace [[:signal :a->a]
                         [:signal :a]]}
                (u/apply-actions fsm :signal {:tilakone.core/to :a, :tilakone.core/actions [:a->a]})))

    (is (match? {:trace [[:signal :a->]
                         [:signal :a->b]
                         [:signal :->b]]}
                (u/apply-actions fsm :signal {:tilakone.core/to :b, :tilakone.core/actions [:a->b]})))))
