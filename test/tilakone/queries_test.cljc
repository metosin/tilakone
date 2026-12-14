(ns tilakone.queries-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [tilakone.core :as tk]
            [tilakone.validation :as v])
  #?(:clj (:import (clojure.lang ExceptionInfo))))

(def machine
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
            :transitions [{:name :submit, :on :submit, :to :in-review, :guards [:has-title?]}]
            :steps       [{:kind        :signal
                           :from        :draft
                           :to          :in-review
                           :transitions [{:name :submit, :on :submit, :to :in-review, :guards [:has-title?]}]}]}
           (tk/transition machine {:state :draft, :title "T"} {:type :submit}))))

  (testing "a transition that stays in the state"
    (is (match? {:value {:state :draft, :edits 1}, :from :draft, :to :draft, :transition {:name :edit}}
                (tk/transition machine {:state :draft} {:type :edit}))))

  (testing "apply-signal returns the :value"
    (is (= {:state :in-review, :title "T"} (tk/apply-signal machine {:state :draft, :title "T"} {:type :submit}))))

  (testing "throws like apply-signal"
    (is (thrown-match? ExceptionInfo {:type ::tk/rejected-by-guard}
                       (tk/transition machine {:state :draft} {:type :submit})))))

(deftest current-transitions-test
  (is (= [:submit :edit] (map :name (tk/current-transitions machine {:state :draft}))))
  (is (= [] (tk/current-transitions machine {:state :approved})))
  (is (thrown-match? ExceptionInfo {:type ::tk/unknown-state}
                     (tk/current-transitions machine {:state :deleted}))))

(deftest transfers-to-stay-test
  (testing "a transition without :to stays in the current state, and is allowed"
    (is (= :draft (tk/transfers-to machine {:state :draft} {:type :edit})))))

(deftest allowed-signals-test
  (let [signals [{:type :submit} {:type :edit} {:type :approve, :role :author}
                 {:type :approve, :role :reviewer} {:type :reject}]]
    (testing "the candidates that would be allowed now"
      (is (= [{:type :submit} {:type :edit}]
             (tk/allowed-signals machine {:state :draft, :title "T"} signals)))
      (is (= [{:type :edit}]
             (tk/allowed-signals machine {:state :draft} signals))
          "the guard rejects :submit without a title")
      (is (= [{:type :approve, :role :reviewer} {:type :reject}]
             (tk/allowed-signals machine {:state :in-review} signals))))))

(deftest variants-test
  (testing "assoc-state replaces a state by name, keeping its position, or adds it last"
    (is (= [:draft :in-review :approved]
           (map :name (:states (tk/assoc-state machine {:name :in-review, :transitions []})))))
    (is (= [] (-> (tk/assoc-state machine {:name :in-review, :transitions []}) :states second :transitions)))
    (is (= [:draft :in-review :approved :archived]
           (map :name (:states (tk/assoc-state machine {:name :archived}))))))

  (testing "update-state"
    (let [machine' (tk/update-state machine :approved assoc :transitions [{:on :archive, :to :archived}])]
      (is (= [{:on :archive, :to :archived}] (-> machine' :states (nth 2) :transitions)))
      (is (= :approved (-> machine' :states (nth 2) :name))))
    (is (thrown-match? ExceptionInfo {:type ::tk/unknown-state, :state :nope}
                       (tk/update-state machine :nope identity))))

  (testing "remove-states and merge-states"
    (is (= [:draft :approved] (map :name (:states (tk/remove-states machine [:in-review])))))
    (is (= [:draft :in-review :approved :archived]
           (map :name (:states (tk/merge-states machine [{:name :draft, :desc "replaced"} {:name :archived}])))))
    (is (= "replaced" (-> (tk/merge-states machine [{:name :draft, :desc "replaced"}]) :states first :desc))))

  (testing "a variant is a new machine: it's compiled again, and checked"
    (let [compiled (tk/compile machine)
          variant  (tk/update-state compiled :in-review update :transitions conj {:on :withdraw, :to :draft})]
      (is (= :draft (tk/transfers-to variant {:state :in-review} {:type :withdraw})))
      (is (thrown-match? ExceptionInfo {:type ::tk/invalid-machine}
                         (tk/compile (tk/assoc-state machine {:name :x, :transitions [{:on :y, :to :nowhere}]})))))))

;;
;; explain-signal
;;

(def checked-machine
  "Two guards on :submit, and runtime checks: a signal needs a :type, and a
  document in :in-review needs a :submitted-by, which the :submit action sets
  from the signal."
  {:states  [{:name        :draft
              :transitions [{:on :submit, :to :in-review, :guards [:has-title? :has-amount?], :actions [:record-submitter]}
                            {:on :save, :to :in-review, :guards [:has-title?]}
                            ; An unguarded fallback: :save is always allowed
                            {:on :save, :actions [:touch]}]}
             {:name :in-review}]
   :match?  (fn [signal on] (= (:type signal) on))
   :guard?  (fn [{:keys [guard]} doc]
              (case guard
                :has-title?  (some? (:title doc))
                :has-amount? (some? (:amount doc))))
   :action! (fn [{:keys [action signal]} doc]
              (case action
                :record-submitter (assoc doc :submitted-by (:by signal))
                :touch            (update doc :edits (fnil inc 0))))})

(def checks
  (reify
    v/Validation
    (-validator [_] (constantly true))
    (-explainer [_] (constantly nil))
    v/Checks
    (-checks [_ _]
      {:signal (fn [signal] (when-not (keyword? (:type signal)) [{:type ::no-type}]))
       :value  (fn [doc] (when (and (= :in-review (:state doc)) (not (string? (:submitted-by doc))))
                           [{:type ::no-submitter}]))})))

(deftest explain-signal-test
  (let [machine (tk/compile checked-machine {:validation checks})
        doc     {:state :draft, :title "T", :amount 1}]
    (testing "nil when the signal would be applied"
      (is (nil? (tk/explain-signal machine doc {:type :submit, :by "ann"}))))

    (testing "an invalid signal"
      (is (match? {:type ::tk/invalid-signal, :errors [{:type ::no-type}]}
                  (tk/explain-signal machine doc {:by "ann"}))))

    (testing "no matching transition"
      (is (match? {:type ::tk/missing-transition, :state :draft}
                  (tk/explain-signal machine doc {:type :approve}))))

    (testing "every guard that rejects a transition, unlike transition"
      (is (match? {:type        ::tk/rejected-by-guard
                   :transitions [{:transition         {:on :submit}
                                  :rejected-by-guards [{:guard :has-title?} {:guard :has-amount?}]}]}
                  (tk/explain-signal machine {:state :draft} {:type :submit, :by "ann"})))
      (is (thrown-match? ExceptionInfo
                         {:type        ::tk/rejected-by-guard
                          :transitions [{:rejected-by-guards [{:guard :has-title?}]}]}
                         (tk/transition machine {:state :draft} {:type :submit, :by "ann"})))
      (is (= 1 (-> (try (tk/transition machine {:state :draft} {:type :submit, :by "ann"})
                        (catch #?(:clj Exception :cljs :default) e (ex-data e)))
                   :transitions first :rejected-by-guards count))
          "transition stops at the first rejecting guard"))

    (testing "follows the selection: a rejected transition with an allowed fallback is allowed"
      (is (nil? (tk/explain-signal machine {:state :draft} {:type :save}))))

    (testing "runs the actions and checks the new value, which transfers-to doesn't"
      (is (= :in-review (tk/transfers-to machine doc {:type :submit})))
      (is (match? {:type ::tk/invalid-value, :state :in-review, :errors [{:type ::no-submitter}]}
                  (tk/explain-signal machine doc {:type :submit})))
      (is (thrown-match? ExceptionInfo {:type ::tk/invalid-value}
                         (tk/transition machine doc {:type :submit}))))

    (testing "with :unhandled :ignore, still explains why"
      (is (match? {:type ::tk/missing-transition}
                  (tk/explain-signal machine doc {:type :approve} {:unhandled :ignore}))))

    (testing "exceptions from guards and actions propagate"
      (is (thrown? #?(:clj Exception :cljs :default)
                   (tk/explain-signal (assoc checked-machine :action! (fn [_ _] (throw (ex-info "boom" {}))))
                                      doc {:type :submit, :by "ann"}))))))

(deftest explain-signal-dry-run-test
  (let [seen    (atom [])
        machine (assoc checked-machine
                       :guard? (fn [{:keys [dry-run?]} _] (swap! seen conj [:guard dry-run?]) true)
                       :action! (fn [{:keys [dry-run?]} doc] (swap! seen conj [:action dry-run?]) doc))]
    (testing "guards and actions get :dry-run? true"
      (is (nil? (tk/explain-signal machine {:state :draft} {:type :submit})))
      (is (= [[:guard true] [:guard true] [:action true]] @seen)))
    (testing "but not when the signal is applied"
      (reset! seen [])
      (tk/apply-signal machine {:state :draft} {:type :submit})
      (is (= [[:guard nil] [:guard nil] [:action nil]] @seen)))))
