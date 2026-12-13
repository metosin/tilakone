(ns tilakone.compile-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [tilakone.core :as tk :refer [_]]
            [tilakone.util :as u])
  #?(:clj (:import (clojure.lang ExceptionInfo))))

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
                :inc-val (update value :count inc)))})

(defn run [fsm input]
  (reduce #(tk/apply-signal fsm %1 %2) {:state :start, :count 0} input))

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
        (is (= (run count-ab input)
               (run compiled input))))
      (is (= [2 0 1] (map (comp :count (partial run compiled)) ["abaaabc" "aaacb" "bbbcab"]))))

    (testing "adding options keeps the FSM compiled"
      (is (u/compiled? (tk/compile compiled {:state-path :status}))))

    (testing "replacing :states makes the compiled data stale, and the new states are used"
      (let [new-states [{:name        :start
                         :transitions [{:on _, :to :other}]}
                        {:name :other}]
            fsm        (assoc compiled :states new-states)]
        (is (not (u/compiled? fsm)))
        (is (match? {:state :other} (tk/apply-signal fsm {:state :start} \a)))))))

(deftest state-lookup-test
  (testing "with duplicate state names, the lookup finds the first one (tk/compile rejects them)"
    (let [fsm {:states [{:name :a, :desc "first"}
                        {:name :a, :desc "second"}]}]
      (is (= "first" (:desc (u/state fsm :a))))
      (is (= "first" (:desc (u/state (u/compile-fsm fsm) :a))))))

  (testing "unknown state"
    (is (nil? (u/state (tk/compile count-ab) :unknown)))))

(def definition
  {:states [{:name        :draft
             :transitions [{:on :submit, :to :submitted
                            :guards [:has-title?], :actions [:mark-submitted]}]}
            {:name :submitted}]})

(def guard? (fn [_ doc] (some? (:title doc))))
(def action! (fn [_ doc] (assoc doc :submitted? true)))

(deftest compile-options-test
  (testing "the functions are added to the FSM"
    (let [fsm (tk/compile definition {:guard? guard?, :action! action!})]
      (is (u/compiled? fsm))
      (is (identical? guard? (:guard? fsm)))
      (is (= {:state :submitted, :title "x", :submitted? true}
             (tk/apply-signal fsm {:state :draft, :title "x"} :submit)))))

  (testing ":validation runs once, after the functions are added"
    (let [calls (atom [])]
      (tk/compile definition {:guard?     guard?
                              :validation (fn [fsm] (swap! calls conj (contains? fsm :guard?)) nil)})
      (is (= [true] @calls))))

  (testing "errors from :validation make compile throw invalid-fsm"
    (is (thrown-match? ExceptionInfo
                       {:type   ::tk/invalid-fsm
                        :errors [{:type :my/invalid}]}
                       (tk/compile definition
                                   {:validation (constantly [{:type :my/invalid, :message "no"}])}))))

  (testing "an already compiled FSM is not validated again, only the functions are added"
    (let [calls      (atom 0)
          validation (fn [_] (swap! calls inc) nil)
          fsm        (tk/compile definition {:validation validation})
          result     (tk/compile fsm {:guard? guard?})]
      (is (= 1 @calls))
      (is (identical? guard? (:guard? result)))
      (is (u/compiled? result))
      (tk/compile result {:guard? guard?, :validation validation})
      (is (= 1 @calls) "the same validation")))

  (testing "another :validation for a compiled FSM: it's checked and compiled again"
    (let [calls  (atom 0)
          fsm    (tk/compile definition)
          result (tk/compile fsm {:validation (fn [_] (swap! calls inc) nil)})]
      (is (= 1 @calls))
      (is (u/compiled? result))))

  (testing "changing how the state is read compiles it again, with the validation it was compiled with"
    (let [calls      (atom 0)
          validation (fn [_] (swap! calls inc) nil)
          fsm        (tk/compile definition {:validation validation})
          result     (tk/compile fsm {:state-path :status})]
      (is (= 2 @calls))
      (is (identical? validation (u/validation result))))))

(deftest options-argument-test
  (let [options {:guard? guard?, :action! action!}
        value   {:state :draft, :title "x"}]

    (testing "apply-signal, apply-guards and transfers-to give their options to compile"
      (is (match? {:state :submitted, :submitted? true}
                  (tk/apply-signal definition value :submit options)))
      (is (match? [[{:to :submitted} [{:guard :has-title?, :allow? true}]]]
                  (tk/apply-guards definition value :submit options)))
      (is (= :submitted (tk/transfers-to definition value :submit options))))

    (testing ":validation runs for an uncompiled FSM, not for one compiled with it"
      (let [calls    (atom 0)
            options' (assoc options :validation (fn [_] (swap! calls inc) nil))]
        (tk/transfers-to definition value :submit options')
        (is (= 1 @calls))
        (let [fsm (tk/compile definition options')]
          (is (= 2 @calls))
          (tk/transfers-to fsm value :submit options')
          (is (= 2 @calls)))))))
