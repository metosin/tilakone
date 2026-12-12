(ns tilakone.core-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [tilakone.core :as tk :refer [_]])
  (:import (clojure.lang ExceptionInfo)))


(def states [{::tk/name        :a
              ::tk/enter       {::tk/guards  [:->a]
                                ::tk/actions [:->a]}
              ::tk/stay        {::tk/guards  [:a]
                                ::tk/actions [:a]}
              ::tk/leave       {::tk/guards  [:a->]
                                ::tk/actions [:a->]}
              ::tk/transitions [{::tk/on      \a
                                 ::tk/to      :a
                                 ::tk/guards  [:a->a]
                                 ::tk/actions [:a->a]}

                                {::tk/on      \b
                                 ::tk/to      :b
                                 ::tk/guards  [:a->b]
                                 ::tk/actions [:a->b]}

                                {::tk/on     _
                                 ::tk/to     :c
                                 ::tk/guards [:a->c], ::tk/actions [:a->c]}]}

             {::tk/name        :b
              ::tk/enter       {::tk/guards  [:->b]
                                ::tk/actions [:->b]}
              ::tk/stay        {::tk/guards  [:b]
                                ::tk/actions [:b]}
              ::tk/leave       {::tk/guards  [:b->]
                                ::tk/actions [:b->]}
              ::tk/transitions [{::tk/on      \a
                                 ::tk/to      :a
                                 ::tk/guards  [:b->a]
                                 ::tk/actions [:b->a]}

                                {::tk/on      \b
                                 ::tk/to      :b
                                 ::tk/guards  [:b->b]
                                 ::tk/actions [:b->b]}]}

             {::tk/name  :c
              ::tk/enter {::tk/guards  [:->c]
                          ::tk/actions [:->c]}}])



(deftest apply-signal-test
  (let [process {::tk/states  states
                 ::tk/state   :a
                 ::tk/guard?  (constantly true)
                 ::tk/action! (fn [{::tk/keys [signal action] :as fsm}]
                                (update fsm :trace conj [signal action]))
                 :trace       []}]
    (is (match? {::tk/state :a
                 :trace     [[\a :a->a]
                             [\a :a]]}
                (tk/apply-signal process \a)))

    (is (match? {::tk/state :b
                 :trace     [[\b :a->]
                             [\b :a->b]
                             [\b :->b]]}
                (tk/apply-signal process \b)))

    (is (match? {::tk/state :c
                 :trace     [[\x :a->]
                             [\x :a->c]
                             [\x :->c]]}
                (tk/apply-signal process \x))))

  (let [process {::tk/states  states
                 ::tk/state   :b
                 ::tk/guard?  (constantly true)
                 ::tk/action! (fn [{::tk/keys [signal action] :as fsm}]
                                (update fsm :trace conj [signal action]))
                 :trace       []}]
    (is (match? {::tk/state :a
                 :trace     [[\a :b->]
                             [\a :b->a]
                             [\a :->a]]}
                (tk/apply-signal process \a)))

    (is (match? {::tk/state :b
                 :trace     [[\b :b->b]
                             [\b :b]]}
                (tk/apply-signal process \b)))

    (is (thrown-match? ExceptionInfo
                       {::tk/error  ::tk/missing-transition
                        ::tk/state  :b
                        ::tk/signal \x}
                       (tk/apply-signal process \x)))))


(deftest apply-guards-test
  (let [with-allow (fn [allow]
                     {::tk/states states
                      ::tk/state  :a
                      ::tk/guard? (fn [{::tk/keys [guard]}]
                                    (allow guard))})]
    (testing "don't allow anything, report all transitions with all guards returning `false`"
      (is (match? [[{::tk/to :a} [{::tk/guard :a->a, ::tk/allow? false}
                                  {::tk/guard :a,,,, ::tk/allow? false}]]
                   [{::tk/to :c} [{::tk/guard :a->,, ::tk/allow? false}
                                  {::tk/guard :a->c, ::tk/allow? false}
                                  {::tk/guard :->c,, ::tk/allow? false}]]]
                  (tk/apply-guards (with-allow #{}) \a))))

    (testing "allow :a->a"
      (is (match? [[{::tk/to :a} [{::tk/guard :a->a, ::tk/allow? true}
                                  {::tk/guard :a,,,, ::tk/allow? false}]]
                   [{::tk/to :c} [{::tk/guard :a->,, ::tk/allow? false}
                                  {::tk/guard :a->c, ::tk/allow? false}
                                  {::tk/guard :->c,, ::tk/allow? false}]]]
                  (tk/apply-guards (with-allow #{:a->a}) \a))))

    (testing "allow :a->a and :a"
      (is (match? [[{::tk/to :a} [{::tk/guard :a->a, ::tk/allow? true}
                                  {::tk/guard :a,,,, ::tk/allow? true}]]
                   [{::tk/to :c} [{::tk/guard :a->,, ::tk/allow? false}
                                  {::tk/guard :a->c, ::tk/allow? false}
                                  {::tk/guard :->c,, ::tk/allow? false}]]]
                  (tk/apply-guards (with-allow #{:a->a :a}) \a))))

    (testing "allow :a->a, :a, :a->, :a->c and :->c"
      (is (match? [[{::tk/to :a} [{::tk/guard :a->a, ::tk/allow? true}
                                  {::tk/guard :a,,,, ::tk/allow? true}]]
                   [{::tk/to :c} [{::tk/guard :a->,, ::tk/allow? true}
                                  {::tk/guard :a->c, ::tk/allow? true}
                                  {::tk/guard :->c,, ::tk/allow? true}]]]
                  (tk/apply-guards (with-allow #{:a->a :a :a-> :a->c :->c}) \a))))))


(deftest transfers-to-test
  (let [with-allow (fn [allow]
                     {::tk/states states
                      ::tk/state  :a
                      ::tk/guard? (fn [{::tk/keys [guard]}] (allow guard))})]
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
        guard?  (fn [{::tk/keys [guard state from-state to-state]}]
                  (swap! trace conj [guard {:state      state
                                            :from-state from-state
                                            :to-state   to-state}])
                  true)
        action! (fn [{::tk/keys [action state from-state to-state] :as fsm}]
                  (swap! trace conj [action {:state      state
                                             :from-state from-state
                                             :to-state   to-state}])
                  fsm)
        states  [{::tk/name        :a
                  ::tk/leave       {::tk/guards  [:leave-a?]
                                    ::tk/actions [:leave-a!]}
                  ::tk/transitions [{::tk/on      :signal
                                     ::tk/to      :b
                                     ::tk/guards  [:transition?]
                                     ::tk/actions [:transition!]}]}

                 {::tk/name  :b
                  ::tk/enter {::tk/guards  [:enter-b?]
                              ::tk/actions [:enter-b!]}}]
        fsm     {::tk/states  states
                 ::tk/state   :a
                 ::tk/guard?  guard?
                 ::tk/action! action!}
        fsm'    (tk/apply-signal fsm :signal)]
    (testing "FSM state is changed to :b"
      (is (match? {::tk/state :b} fsm')))
    (testing "Trace shows guards and actions in the order they were executed, and the states they saw"
      (is (match? [[:leave-a? {:state :a}]
                   [:transition? {:state :a}]
                   [:enter-b? {:state :a}]
                   [:leave-a! {:state :a}]
                   [:transition! {:state :a}]
                   [:enter-b! {:state :a}]]
                  @trace)))))
