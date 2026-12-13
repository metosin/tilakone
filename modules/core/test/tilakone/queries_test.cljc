(ns tilakone.queries-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [tilakone.core :as tk])
  #?(:clj (:import (clojure.lang ExceptionInfo))))

(def fsm
  {:states  [{:name        :draft
              :transitions [{:name :submit, :on :submit, :to :in-review, :guards [:has-title?]}
                            {:name :edit, :on :edit, :actions [:touch]}]}
             {:name        :in-review
              :transitions [{:on :approve, :to :approved, :guards [:reviewer?]}
                            {:on :reject, :to :draft}]}
             {:name :approved}]
   :match?  (fn [signal on] (= (:type signal) on))
   :guard?  (fn [{:keys [guard signal]} doc]
              (case guard
                :has-title? (some? (:title doc))
                :reviewer?  (= :reviewer (:role signal))))
   :action! (fn [{:keys [action]} doc]
              (case action
                :touch (update doc :edits (fnil inc 0))))})

(deftest transition-test
  (testing "returns the new value, and what happened"
    (is (= {:value      {:state :in-review, :title "T"}
            :signal     {:type :submit}
            :from       :draft
            :to         :in-review
            :transition  {:name :submit, :on :submit, :to :in-review, :guards [:has-title?]}
            :transitions [{:name :submit, :on :submit, :to :in-review, :guards [:has-title?]}]}
           (tk/transition fsm {:state :draft, :title "T"} {:type :submit}))))

  (testing "a transition that stays in the state"
    (is (match? {:value {:state :draft, :edits 1}, :from :draft, :to :draft, :transition {:name :edit}}
                (tk/transition fsm {:state :draft} {:type :edit}))))

  (testing "apply-signal returns the :value"
    (is (= {:state :in-review, :title "T"} (tk/apply-signal fsm {:state :draft, :title "T"} {:type :submit}))))

  (testing "throws like apply-signal"
    (is (thrown-match? ExceptionInfo {:type ::tk/rejected-by-guard}
                       (tk/transition fsm {:state :draft} {:type :submit})))))

(deftest transitions-test
  (is (= [:submit :edit] (map :name (tk/transitions fsm {:state :draft}))))
  (is (= [] (tk/transitions fsm {:state :approved})))
  (is (thrown-match? ExceptionInfo {:type ::tk/unknown-state}
                     (tk/transitions fsm {:state :deleted}))))

(deftest transfers-to-stay-test
  (testing "a transition without :to stays in the current state, and is allowed"
    (is (= :draft (tk/transfers-to fsm {:state :draft} {:type :edit})))))

(deftest allowed-signals-test
  (let [signals [{:type :submit} {:type :edit} {:type :approve, :role :author}
                 {:type :approve, :role :reviewer} {:type :reject}]]
    (testing "the candidates that would be allowed now"
      (is (= [{:type :submit} {:type :edit}]
             (tk/allowed-signals fsm {:state :draft, :title "T"} signals)))
      (is (= [{:type :edit}]
             (tk/allowed-signals fsm {:state :draft} signals))
          "the guard rejects :submit without a title")
      (is (= [{:type :approve, :role :reviewer} {:type :reject}]
             (tk/allowed-signals fsm {:state :in-review} signals))))))

(deftest variants-test
  (testing "assoc-state replaces a state by name, keeping its position, or adds it last"
    (is (= [:draft :in-review :approved]
           (map :name (:states (tk/assoc-state fsm {:name :in-review, :transitions []})))))
    (is (= [] (-> (tk/assoc-state fsm {:name :in-review, :transitions []}) :states second :transitions)))
    (is (= [:draft :in-review :approved :archived]
           (map :name (:states (tk/assoc-state fsm {:name :archived}))))))

  (testing "update-state"
    (let [fsm' (tk/update-state fsm :approved assoc :transitions [{:on :archive, :to :archived}])]
      (is (= [{:on :archive, :to :archived}] (-> fsm' :states (nth 2) :transitions)))
      (is (= :approved (-> fsm' :states (nth 2) :name))))
    (is (thrown-match? ExceptionInfo {:type ::tk/unknown-state, :state :nope}
                       (tk/update-state fsm :nope identity))))

  (testing "remove-states and merge-states"
    (is (= [:draft :approved] (map :name (:states (tk/remove-states fsm [:in-review])))))
    (is (= [:draft :in-review :approved :archived]
           (map :name (:states (tk/merge-states fsm [{:name :draft, :desc "replaced"} {:name :archived}])))))
    (is (= "replaced" (-> (tk/merge-states fsm [{:name :draft, :desc "replaced"}]) :states first :desc))))

  (testing "a variant is a new FSM: it's compiled again, and checked"
    (let [compiled (tk/compile fsm)
          variant  (tk/update-state compiled :in-review update :transitions conj {:on :withdraw, :to :draft})]
      (is (= :draft (tk/transfers-to variant {:state :in-review} {:type :withdraw})))
      (is (thrown-match? ExceptionInfo {:type ::tk/invalid-fsm}
                         (tk/compile (tk/assoc-state fsm {:name :x, :transitions [{:on :y, :to :nowhere}]})))))))
