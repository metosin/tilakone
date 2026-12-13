(ns tilakone.hierarchy-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [tilakone.core :as tk])
  #?(:clj (:import (clojure.lang ExceptionInfo))))

;; Each state logs its :enter, :leave and :stay actions, and transitions their
;; own, so the tests can check what ran, in which order.

(defn- state [state-name & {:as more}]
  (merge {:name  state-name
          :enter {:actions [[:enter state-name]]}
          :leave {:actions [[:leave state-name]]}
          :stay  {:actions [[:stay state-name]]}}
         more))

(def machine
  (tk/compile
   {:states  [(state :draft
                     :transitions [{:on :submit, :to :awaiting-approval, :actions [:submit]}])
              (state :awaiting-approval
                     :transitions [{:on :cancel, :to :cancelled, :actions [:cancel]}
                                   {:on :comment, :actions [:comment]}
                                   {:on :restart, :to :awaiting-approval}]
                     :states [(state :pending
                                     :transitions [{:on :approve, :to :approved, :actions [:approve]}
                                                   {:on :reject, :to :rejected}
                                                   ; Rejected by its guard, so :cancel goes to the parent:
                                                   {:on :cancel, :to :rejected, :guards [:never]}])
                              (state :approved
                                     :transitions [{:on :ship, :to :shipped}
                                                   {:on :reconsider, :to :awaiting-approval}])
                              (state :rejected
                                     :transitions [{:on :revise, :to :pending}])])
              (state :shipped)
              (state :cancelled)]
    :guard?  (fn [{:keys [guard]} _] (not= guard :never))
    :action! (fn [{:keys [action]} value] (update value :log (fnil conj []) action))}))

(defn- apply-signals [value & signals]
  (reduce #(tk/apply-signal machine %1 %2) value signals))

(deftest enter-a-state-with-substates-test
  (testing "entering a state with substates enters its first substate"
    (is (= {:state {:awaiting-approval :pending}
            :log   [[:leave :draft] :submit [:enter :awaiting-approval] [:enter :pending]]}
           (apply-signals {:state :draft} :submit)))))

(deftest transitions-between-substates-test
  (testing "the parent stays when moving between its substates"
    (is (= {:state {:awaiting-approval :approved}
            :log   [[:leave :pending] :approve [:enter :approved]]}
           (apply-signals {:state {:awaiting-approval :pending}} :approve))))

  (testing "a transition to a sibling substate by name"
    (is (= {:awaiting-approval :pending}
           (:state (apply-signals {:state {:awaiting-approval :pending}} :reject :revise))))))

(deftest signals-go-to-the-parent-test
  (testing "a signal the substate doesn't handle goes to its parent, leaving the substate first"
    (is (= {:state :cancelled
            :log   [[:leave :approved] [:leave :awaiting-approval] :cancel [:enter :cancelled]]}
           (apply-signals {:state {:awaiting-approval :approved}} :cancel))))

  (testing "a signal whose substate transitions the guards reject goes to the parent"
    (is (= :cancelled
           (:state (apply-signals {:state {:awaiting-approval :pending}} :cancel)))))

  (testing "a transition from a substate out of its parent"
    (is (= {:state :shipped
            :log   [[:leave :approved] [:leave :awaiting-approval] [:enter :shipped]]}
           (apply-signals {:state {:awaiting-approval :approved}} :ship))))

  (testing "no transition in the substate or its parents"
    (is (thrown-match? ExceptionInfo
                       {:type   ::tk/missing-transition
                        :state  :pending
                        :signal :ship}
                       (apply-signals {:state {:awaiting-approval :pending}} :ship)))))

(deftest stay-test
  (testing "a parent's transition without :to stays, and runs the :stay actions from the substate up"
    (is (= {:state {:awaiting-approval :approved}
            :log   [:comment [:stay :approved] [:stay :awaiting-approval]]}
           (apply-signals {:state {:awaiting-approval :approved}} :comment)))))

(deftest transition-to-a-parent-test
  (testing "a transition of a substate to its parent leaves and enters the parent, and its first substate"
    (is (= {:state {:awaiting-approval :pending}
            :log   [[:leave :approved] [:leave :awaiting-approval] [:enter :awaiting-approval] [:enter :pending]]}
           (apply-signals {:state {:awaiting-approval :approved}} :reconsider))))

  (testing "a parent's transition to itself enters its first substate again, without leaving the parent"
    (is (= {:state {:awaiting-approval :pending}
            :log   [[:leave :approved] [:enter :pending]]}
           (apply-signals {:state {:awaiting-approval :approved}} :restart)))))

(deftest initial-test
  (let [machine {:states [{:name        :off
                           :transitions [{:on :toggle, :to :on}]}
                          {:name        :on
                           :initial     :bright
                           :transitions [{:on :toggle, :to :off}]
                           :states      [{:name :dim, :transitions [{:on :up, :to :bright}]}
                                         {:name :bright, :transitions [{:on :down, :to :dim}]}]}]}]
    (testing ":initial is the substate entered"
      (is (= {:state {:on :bright}} (tk/apply-signal machine {:state :off} :toggle))))
    (testing "initial-state builds the state entered"
      (is (= {:on :bright} (tk/initial-state machine :on)))
      (is (= {:on :dim} (tk/initial-state machine :dim)))
      (is (= :off (tk/initial-state machine :off))))))

(deftest initial-state-test
  (testing "a state without substates is just its name"
    (is (= :draft (tk/initial-state machine :draft))))
  (testing "a state with substates enters its first substate"
    (is (= {:awaiting-approval :pending} (tk/initial-state machine :awaiting-approval))))
  (testing "a substate enters its parents"
    (is (= {:awaiting-approval :rejected} (tk/initial-state machine :rejected))))
  (testing "no :enter actions run for the initial state, only the later signal's"
    (is (= {:state {:awaiting-approval :approved}, :log [[:leave :pending] :approve [:enter :approved]]}
           (tk/apply-signal machine {:state (tk/initial-state machine :awaiting-approval)} :approve))))
  (testing "an undefined state"
    (is (thrown-match? ExceptionInfo
                       {:type ::tk/unknown-state, :state :nope}
                       (tk/initial-state machine :nope)))
    (is (thrown-match? ExceptionInfo
                       {:type ::tk/unknown-state, :state :nope}
                       (tk/initial-value machine {} :nope)))))

(deftest initial-value-test
  (testing "the state is written at the default :state"
    (is (= {:id 1, :state {:awaiting-approval :pending}}
           (tk/initial-value machine {:id 1} :awaiting-approval))))
  (testing "at the machine's :state-path"
    (is (= {:id 1, :workflow {:state {:awaiting-approval :pending}}}
           (tk/initial-value (assoc machine :state-path [:workflow :state]) {:id 1} :awaiting-approval))))
  (testing "with the :state-path given to compile"
    (is (= {:id 1, :status :draft}
           (tk/initial-value (tk/compile machine {:state-path :status}) {:id 1} :draft))))
  (testing "with the machine's :set-state, here as innermost states"
    (let [machine (tk/compile machine {:get-state (fn [machine value] (tk/leaves->state machine (:leaves value)))
                                       :set-state (fn [machine value state] (assoc value :leaves (tk/state->leaves machine state)))})
          value   (tk/initial-value machine {:id 1} :awaiting-approval)]
      (is (= {:id 1, :leaves #{:pending}} value))
      (is (= {:awaiting-approval :pending} (tk/current-state machine value)))))
  (testing "no :enter actions run"
    (is (nil? (:log (tk/initial-value machine {} :awaiting-approval))))))

(deftest deeper-test
  (let [machine {:states [{:name        :a
                           :transitions [{:on :x, :to :c}]
                           :states      [{:name   :b
                                          :states [{:name :c, :transitions [{:on :y, :to :e}]}
                                                   {:name :d}]}
                                         {:name :e}]}
                          {:name :f, :transitions [{:on :x, :to :a}]}]}]
    (testing "a transition to a state with substates enters down to a state without them"
      (is (= {:state {:a {:b :c}}} (tk/apply-signal machine {:state :f} :x))))
    (testing "a transition to a state deeper inside"
      (is (= {:state {:a :e}} (tk/apply-signal machine {:state {:a {:b :c}}} :y)))
      (is (= {:state {:a {:b :c}}} (tk/apply-signal machine {:state {:a :e}} :x))))
    (testing "active-states"
      (is (= [:a :b :c] (tk/active-states machine {:state {:a {:b :c}}})))
      (is (= [:f] (tk/active-states machine {:state :f})))
      (is (nil? (tk/active-states machine {:state {:a :c}}))))))

(deftest current-state-test
  (testing "a state with substates isn't a current state on its own"
    (is (thrown-match? ExceptionInfo
                       {:type ::tk/compound-state, :state :awaiting-approval}
                       (apply-signals {:state :awaiting-approval} :approve))))

  (testing "the substates must be in their parents"
    (is (thrown-match? ExceptionInfo
                       {:type ::tk/unknown-state, :state {:draft :pending}}
                       (apply-signals {:state {:draft :pending}} :approve)))
    (is (thrown-match? ExceptionInfo
                       {:type ::tk/unknown-state, :state :pending}
                       (apply-signals {:state :pending} :approve)))))

(deftest queries-test
  (let [value {:state {:awaiting-approval :pending}}]
    (testing "in-state?"
      (is (tk/in-state? machine value :pending))
      (is (tk/in-state? machine value :awaiting-approval))
      (is (not (tk/in-state? machine value :approved)))
      (is (not (tk/in-state? machine {:state :nonexistent} :pending))))

    (testing "transfers-to returns the new current state"
      (is (= {:awaiting-approval :approved} (tk/transfers-to machine value :approve)))
      (is (= :cancelled (tk/transfers-to machine value :cancel)))
      (is (= {:awaiting-approval :pending} (tk/transfers-to machine value :comment)))
      (is (nil? (tk/transfers-to machine value :ship))))

    (testing "transitions of the substate first, then of its parents"
      (is (= [:approve :reject :cancel :cancel :comment :restart]
             (map :on (tk/transitions machine value)))))

    (testing "apply-guards reports the substate's and the parent's matching transitions"
      (is (match? [[{:on :cancel, :to :rejected} [{:allow? false, :guard :never}]]
                   [{:on :cancel, :to :cancelled} nil]]
                  (tk/apply-guards machine value :cancel))))

    (testing "allowed-signals"
      (is (= [:approve :cancel] (tk/allowed-signals machine value [:approve :ship :cancel]))))

    (testing "transition reports the states before and after"
      (is (match? {:from {:awaiting-approval :pending}
                   :to   :cancelled}
                  (tk/transition machine value :cancel))))))

(deftest callbacks-test
  (let [seen    (atom [])
        machine (assoc machine :action! (fn [{:keys [state source to-state]} value]
                                          (swap! seen conj [state source to-state])
                                          value))]
    (tk/apply-signal machine {:state {:awaiting-approval :approved}} :cancel)
    (testing "callbacks get the innermost current and target states, and the state whose transition it is"
      (is (every? #{[:approved :awaiting-approval :cancelled]} @seen)))))

(deftest leaves-test
  (testing "state->leaves and leaves->state convert between the current state and its innermost states"
    (is (= #{:pending} (tk/state->leaves machine {:awaiting-approval :pending})))
    (is (= #{:draft} (tk/state->leaves machine :draft)))
    (is (= {:awaiting-approval :pending} (tk/leaves->state machine #{:pending})))
    (is (= :draft (tk/leaves->state machine #{:draft}))))

  (testing "storing the innermost states with :get-state and :set-state"
    (let [machine (tk/compile machine {:get-state (fn [machine value] (tk/leaves->state machine (:leaves value)))
                                       :set-state (fn [machine value state] (assoc value :leaves (tk/state->leaves machine state)))})]
      (is (= #{:approved}
             (:leaves (tk/apply-signal machine {:leaves #{:pending}} :approve)))))))

(deftest validation-test
  (testing "valid"
    (is (nil? (tk/explain machine))))

  (testing "names are unique in the whole machine"
    (is (match? [{:type ::tk/duplicate-state, :state :a}]
                (tk/explain {:states [{:name :a}
                                      {:name :b, :states [{:name :a}]}]}))))

  (testing "transitions can go to substates, and unknown ones are reported anywhere"
    (is (nil? (tk/explain {:states [{:name :a, :transitions [{:on :x, :to :c}]}
                                    {:name :b, :states [{:name :c}]}]})))
    (is (match? [{:type ::tk/unknown-target-state, :state :c, :to :nope}]
                (tk/explain {:states [{:name :a}
                                      {:name :b, :states [{:name :c, :transitions [{:on :x, :to :nope}]}]}]}))))

  (testing ":initial is one of the substates"
    (is (match? [{:type ::tk/unknown-initial-state, :state :b, :initial :a}]
                (tk/explain {:states [{:name :a}
                                      {:name :b, :initial :a, :states [{:name :c}]}]}))))

  (testing "substates are maps with names"
    (is (match? [{:type ::tk/invalid-state, :parent :b, :index 1}]
                (tk/explain {:states [{:name :a}
                                      {:name :b, :states [{:name :c} {:desc "no name"}]}]})))
    (is (match? [{:type ::tk/invalid-states, :state :b}]
                (tk/explain {:states [{:name :b, :states :c}]})))))

(deftest variants-test
  (let [plain {:states [{:name :draft}
                        {:name   :approval
                         :states [{:name :pending}
                                  {:name :approved}]}]}]
    (testing "assoc-state replaces a substate in its position"
      (is (= {:states [{:name :draft}
                       {:name   :approval
                        :states [{:name :pending, :desc "waiting"}
                                 {:name :approved}]}]}
             (tk/assoc-state plain {:name :pending, :desc "waiting"}))))

    (testing "a new state is added at the top"
      (is (= [:draft :approval :archived]
             (map :name (:states (tk/assoc-state plain {:name :archived}))))))

    (testing "update-state updates a substate, e.g. to add a substate to it"
      (is (= [:pending :approved :rejected]
             (map :name (-> (tk/update-state plain :approval update :states conj {:name :rejected})
                            :states second :states))))
      (is (= {:name :approved, :desc "ok"}
             (-> (tk/update-state plain :approved assoc :desc "ok") :states second :states second))))

    (testing "remove-states removes substates"
      (is (= {:states [{:name :draft}
                       {:name :approval, :states [{:name :pending}]}]}
             (tk/remove-states plain [:approved]))))

    (testing "merge-states replaces substates"
      (is (= [{:name :pending, :desc "a"} {:name :approved, :desc "b"}]
             (-> (tk/merge-states plain [{:name :pending, :desc "a"} {:name :approved, :desc "b"}])
                 :states second :states))))))
