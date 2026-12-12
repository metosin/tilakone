(ns tilakone.compile-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [tilakone.core :as tk :refer [_]]
            [tilakone.util :as u]))


(def count-ab
  {:states  [{:name        :start
              :transitions [{:on \a, :to :found-a}
                            {:on _}]}
             {:name        :found-a
              :transitions [{:on \a}
                            {:on \b, :to :start, :actions [:inc-val]}
                            {:on _, :to :start}]}]
   :action! (fn [{:keys [action]} value]
              (case action
                :inc-val (inc value)))
   :state   :start
   :value   0})


(deftest compile-test
  (let [compiled (tk/compile count-ab)]

    (testing "the compiled FSM is the same map, with the compiled data in the metadata"
      (is (= count-ab compiled))
      (is (not (u/compiled? count-ab)))
      (is (u/compiled? compiled)))

    (testing "compiling a compiled FSM returns it as is"
      (is (identical? compiled (tk/compile compiled))))

    (testing "compiled and uncompiled FSMs give the same results"
      (doseq [input ["abaaabc" "aaacb" "bbbcab"]]
        (is (= (reduce tk/apply-signal count-ab input)
               (reduce tk/apply-signal compiled input)))))

    (testing "apply-signal returns a compiled FSM, so a reduce over signals compiles once"
      (is (u/compiled? (tk/apply-signal count-ab \a)))
      (let [result (reduce tk/apply-signal compiled "abaaabc")]
        (is (= 2 (:value result)))
        (is (identical? (-> compiled meta ::u/compiled)
                        (-> result meta ::u/compiled)))))

    (testing "changing :state or :value keeps the FSM compiled"
      (is (u/compiled? (assoc compiled :state :found-a, :value 10))))

    (testing "merge keeps the compiled data of the machine, e.g. to add an entity's state"
      (let [fsm (merge compiled {:state :found-a, :value 1})]
        (is (u/compiled? fsm))
        (is (match? {:state :start, :value 2} (tk/apply-signal fsm \b)))))

    (testing "replacing :states makes the compiled data stale, and the new states are used"
      (let [new-states [{:name        :start
                         :transitions [{:on _, :to :other}]}
                        {:name :other}]
            fsm        (assoc compiled :states new-states)]
        (is (not (u/compiled? fsm)))
        (is (match? {:state :other} (tk/apply-signal fsm \a)))))))


(deftest state-lookup-test
  (testing "with duplicate state names, the lookup finds the first one (tk/compile rejects them)"
    (let [fsm {:states [{:name :a, :desc "first"}
                        {:name :a, :desc "second"}]
               :state  :a}]
      (is (= "first" (:desc (u/state fsm :a))))
      (is (= "first" (:desc (u/state (u/compile-fsm fsm) :a))))))

  (testing "unknown state"
    (is (nil? (u/state (tk/compile count-ab) :unknown)))))
