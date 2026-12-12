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


(deftest compile-options-test
  (let [definition {:states [{:name        :draft
                              :transitions [{:on :submit, :to :submitted
                                             :guards [:has-title?], :actions [:mark-submitted]}]}
                             {:name :submitted}]}
        guard?     (fn [_ doc] (some? (:title doc)))
        action!    (fn [_ doc] (assoc doc :submitted? true))]

    (testing "the functions are added to the FSM"
      (let [machine (tk/compile definition {:guard? guard?, :action! action!})]
        (is (u/compiled? machine))
        (is (identical? guard? (:guard? machine)))
        (is (match? {:state :submitted, :value {:title "x", :submitted? true}}
                    (tk/apply-signal (merge machine {:state :draft, :value {:title "x"}}) :submit)))))

    (testing ":validation runs once, after the functions are added"
      (let [calls (atom [])]
        (tk/compile definition {:guard?  guard?
                                :validation (fn [fsm] (swap! calls conj (contains? fsm :guard?)) nil)})
        (is (= [true] @calls))))

    (testing "errors from :validation make compile throw invalid-fsm"
      (is (thrown-match? clojure.lang.ExceptionInfo
                         {:type   ::tk/invalid-fsm
                          :errors [{:type :my/invalid}]}
                         (tk/compile definition
                                     {:validation (constantly [{:type :my/invalid, :message "no"}])}))))

    (testing "an already compiled FSM is not validated again, only the functions are added"
      (let [machine (tk/compile definition)
            calls   (atom 0)
            result  (tk/compile machine {:guard?  guard?
                                         :validation (fn [_] (swap! calls inc) nil)})]
        (is (= 0 @calls))
        (is (identical? guard? (:guard? result)))
        (is (u/compiled? result))))))


(deftest options-argument-test
  (let [definition {:states [{:name        :draft
                              :transitions [{:on :submit, :to :submitted
                                             :guards [:has-title?], :actions [:mark-submitted]}]}
                             {:name :submitted}]
                    :state  :draft
                    :value  {:title "x"}}
        options    {:guard?  (fn [_ doc] (some? (:title doc)))
                    :action! (fn [_ doc] (assoc doc :submitted? true))}]

    (testing "apply-signal, apply-guards and transfers-to give their options to compile"
      (is (match? {:state :submitted, :value {:submitted? true}}
                  (tk/apply-signal definition :submit options)))
      (is (match? [[{:to :submitted} [{:guard :has-title?, :allow? true}]]]
                  (tk/apply-guards definition :submit options)))
      (is (= :submitted (tk/transfers-to definition :submit options))))

    (testing ":validation runs for an uncompiled FSM, not for a compiled one"
      (let [calls    (atom 0)
            options' (assoc options :validation (fn [_] (swap! calls inc) nil))]
        (tk/transfers-to definition :submit options')
        (is (= 1 @calls))
        (tk/transfers-to (tk/compile definition options) :submit options')
        (is (= 1 @calls))))))
