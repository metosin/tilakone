(ns tilakone.core-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [tilakone.core :as tk :refer [_]])
  #?(:clj (:import (clojure.lang ExceptionInfo))))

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
  (let [machine {:states  states
                 :guard?  (constantly true)
                 :action! (fn [{:keys [signal action]} value]
                            (update value :trace conj [signal action]))}]
    (let [value {:state :a, :trace []}]
      (is (= {:state :a
              :trace [[\a :a->a]
                      [\a :a]]}
             (tk/apply-signal machine value \a)))

      (is (= {:state :b
              :trace [[\b :a->]
                      [\b :a->b]
                      [\b :->b]]}
             (tk/apply-signal machine value \b)))

      (is (= {:state :c
              :trace [[\x :a->]
                      [\x :a->c]
                      [\x :->c]]}
             (tk/apply-signal machine value \x))))

    (let [value {:state :b, :trace []}]
      (is (= {:state :a
              :trace [[\a :b->]
                      [\a :b->a]
                      [\a :->a]]}
             (tk/apply-signal machine value \a)))

      (is (= {:state :b
              :trace [[\b :b->b]
                      [\b :b]]}
             (tk/apply-signal machine value \b)))

      (is (thrown-match? ExceptionInfo
                         {:type   ::tk/missing-transition
                          :state  :b
                          :signal \x}
                         (tk/apply-signal machine value \x))))))

(deftest unhandled-test
  (let [machine {:states  [{:name        :a
                            :transitions [{:on :go, :to :b, :guards [:allowed?]}]}
                           {:name :b}]
                 :guard?  (fn [_ value] (:allowed? value))
                 :action! (fn [_ value] value)}]
    (testing "by default, a signal without an allowed transition throws"
      (is (thrown-match? ExceptionInfo {:type ::tk/missing-transition}
                         (tk/apply-signal machine {:state :a} :stop)))
      (is (thrown-match? ExceptionInfo {:type ::tk/rejected-by-guard}
                         (tk/apply-signal machine {:state :a} :go)))
      (is (thrown-match? ExceptionInfo {:type ::tk/missing-transition}
                         (tk/apply-signal machine {:state :a} :stop {:unhandled :throw}))))

    (testing "with :unhandled :ignore, the value stays as it is"
      (let [machine (tk/compile machine {:unhandled :ignore})]
        (is (= {:state :a} (tk/apply-signal machine {:state :a} :stop)))
        (is (= {:state :a} (tk/apply-signal machine {:state :a} :go)))
        (is (nil? (tk/transition machine {:state :a} :go)))
        (is (= {:state :b, :allowed? true} (tk/apply-signal machine {:state :a, :allowed? true} :go)))
        (is (= {:from :a, :to :b} (select-keys (tk/transition machine {:state :a, :allowed? true} :go) [:from :to])))))

    (testing "an unknown current state still throws"
      (is (thrown-match? ExceptionInfo {:type ::tk/unknown-state}
                         (tk/apply-signal machine {:state :x} :go {:unhandled :ignore}))))

    (testing "explain checks the option"
      (is (match? [{:type ::tk/invalid-unhandled, :unhandled :skip}]
                  (tk/explain machine {:unhandled :skip}))))))

(deftest apply-guards-test
  (let [with-allow (fn [allow]
                     {:states states
                      :guard? (fn [{:keys [guard]} _value]
                                (allow guard))})]
    (testing "don't allow anything, report all transitions with all guards returning `false`"
      (is (match? [{:transition {:to :a}, :source :a, :allow? false
                    :guard-results [{:guard :a->a, :allow? false}
                                    {:guard :a,,,, :allow? false}]}
                   {:transition {:to :c}, :source :a, :allow? false
                    :guard-results [{:guard :a->,, :allow? false}
                                    {:guard :a->c, :allow? false}
                                    {:guard :->c,, :allow? false}]}]
                  (tk/apply-guards (with-allow #{}) {:state :a} \a))))

    (testing "allow :a->a"
      (is (match? [{:transition {:to :a}, :source :a, :allow? false
                    :guard-results [{:guard :a->a, :allow? true}
                                    {:guard :a,,,, :allow? false}]}
                   {:transition {:to :c}, :source :a, :allow? false
                    :guard-results [{:guard :a->,, :allow? false}
                                    {:guard :a->c, :allow? false}
                                    {:guard :->c,, :allow? false}]}]
                  (tk/apply-guards (with-allow #{:a->a}) {:state :a} \a))))

    (testing "allow :a->a and :a"
      (is (match? [{:transition {:to :a}, :source :a, :allow? true
                    :guard-results [{:guard :a->a, :allow? true}
                                    {:guard :a,,,, :allow? true}]}
                   {:transition {:to :c}, :source :a, :allow? false
                    :guard-results [{:guard :a->,, :allow? false}
                                    {:guard :a->c, :allow? false}
                                    {:guard :->c,, :allow? false}]}]
                  (tk/apply-guards (with-allow #{:a->a :a}) {:state :a} \a))))

    (testing "allow :a->a, :a, :a->, :a->c and :->c"
      (is (match? [{:transition {:to :a}, :source :a, :allow? true
                    :guard-results [{:guard :a->a, :allow? true}
                                    {:guard :a,,,, :allow? true}]}
                   {:transition {:to :c}, :source :a, :allow? true
                    :guard-results [{:guard :a->,, :allow? true}
                                    {:guard :a->c, :allow? true}
                                    {:guard :->c,, :allow? true}]}]
                  (tk/apply-guards (with-allow #{:a->a :a :a-> :a->c :->c}) {:state :a} \a))))))

(deftest transfers-to-test
  (let [with-allow (fn [allow]
                     {:states states
                      :guard? (fn [{:keys [guard]} _value] (allow guard))})]
    (testing "don't allow anything, can't transfer anywhere"
      (is (nil? (tk/transfers-to (with-allow #{}) {:state :a} \a))))

    (testing "allow :a->a and :a"
      (is (= :a (tk/transfers-to (with-allow #{:a->a :a}) {:state :a} \a))))

    (testing "allow :a->, :a->c and :->c"
      (is (= :c (tk/transfers-to (with-allow #{:a-> :a->c :->c}) {:state :a} \a))))

    (testing "allow :a->a, :a, :a->, :a->c and :->c"
      (is (= :a (tk/transfers-to (with-allow #{:a->a :a :a-> :a->c :->c}) {:state :a} \a))))))

(deftest state-in-guards-and-actions
  (let [trace      (atom [])
        transition {:name    :a->b
                    :on      :signal
                    :to      :b
                    :guards  [:transition?]
                    :actions [:transition!]}
        seen       (fn [{:keys [state to-state transition]}]
                     {:state      state
                      :to-state   to-state
                      :transition (:name transition)})
        guard?     (fn [{:keys [guard] :as machine} _value]
                     (swap! trace conj [guard (seen machine)])
                     true)
        action!    (fn [{:keys [action] :as machine} value]
                     (swap! trace conj [action (seen machine)])
                     value)
        states     [{:name        :a
                     :leave       {:guards  [:leave-a?]
                                   :actions [:leave-a!]}
                     :transitions [transition
                                   {:name    :a->a
                                    :on      :stay
                                    :guards  [:stay?]
                                    :actions [:stay!]}]
                     :stay        {:guards  [:stay-a?]
                                   :actions [:stay-a!]}}

                    {:name  :b
                     :enter {:guards  [:enter-b?]
                             :actions [:enter-b!]}}]
        machine    {:states  states
                    :guard?  guard?
                    :action! action!}]

    (testing "the state is changed to :b"
      (is (= {:state :b} (tk/apply-signal machine {:state :a} :signal))))

    (testing "guards and actions run in order, and see the current state, the target state and the transition"
      (let [a->b {:state :a, :to-state :b, :transition :a->b}]
        (is (= [[:leave-a? a->b]
                [:transition? a->b]
                [:enter-b? a->b]
                [:leave-a! a->b]
                [:transition! a->b]
                [:enter-b! a->b]]
               @trace))))

    (testing "a transition that stays in the state has the current state as :to-state"
      (reset! trace [])
      (tk/apply-signal machine {:state :a} :stay)
      (let [a->a {:state :a, :to-state :a, :transition :a->a}]
        (is (= [[:stay? a->a]
                [:stay-a? a->a]
                [:stay! a->a]
                [:stay-a! a->a]]
               @trace))))

    (testing "the transition is the whole transition map"
      (let [seen-transition (atom nil)]
        (tk/apply-signal (assoc machine :guard? (fn [ctx _] (reset! seen-transition (:transition ctx)) true))
                         {:state :a}
                         :signal)
        (is (= transition @seen-transition))))))

(deftest value-test
  (let [machine {:states  [{:name        :draft
                            :transitions [{:on      :submit
                                           :to      :submitted
                                           :guards  [:complete?]
                                           :actions [:mark-submitted]}]}
                           {:name :submitted}]
                 :guard?  (fn [{:keys [guard]} value]
                            (case guard
                              :complete? (:complete? value)))
                 :action! (fn [{:keys [action] :as machine} value]
                            (case action
                              :mark-submitted (assoc value
                                                     :submitted? true
                                                 ; What the callbacks see of the machine:
                                                     :machine-keys (set (keys machine))
                                                     :machine-state (:state machine))))}]

    (testing "guards get the value"
      (is (thrown-match? ExceptionInfo
                         {:type :tilakone.core/rejected-by-guard}
                         (tk/apply-signal machine {:state :draft, :complete? false} :submit)))
      (is (= :submitted (tk/transfers-to machine {:state :draft, :complete? true} :submit))))

    (testing "actions return the new value, and the new state is set in it"
      (is (match? {:state      :submitted
                   :complete?  true
                   :submitted? true}
                  (tk/apply-signal machine {:state :draft, :complete? true} :submit))))

    (testing "callbacks get the machine with the signal, the action and the name of the current state, without the value"
      (let [{:keys [machine-keys machine-state]} (tk/apply-signal machine {:state :draft, :complete? true} :submit)]
        (is (contains? machine-keys :signal))
        (is (contains? machine-keys :action))
        (is (= :draft machine-state))
        (is (not (contains? machine-keys :value)))))

    (testing "the rest of the value is the application's own data"
      (is (match? {:state :submitted, :states [], :guards :mine, :complete? true}
                  (tk/apply-signal machine {:state :draft, :states [], :guards :mine, :complete? true} :submit))))))

(deftest state-location-test
  (let [machine {:states [{:name :draft, :transitions [{:on :submit, :to :submitted}]}
                          {:name :submitted}]}]

    (testing "by default the state is under :state"
      (is (= {:state :submitted, :id 1} (tk/apply-signal machine {:state :draft, :id 1} :submit))))

    (testing ":state-path as a key, in the machine"
      (is (= {:status :submitted, :id 1}
             (tk/apply-signal (assoc machine :state-path :status) {:status :draft, :id 1} :submit))))

    (testing ":state-path as a path, given to compile"
      (is (= {:workflow {:state :submitted}, :id 1}
             (tk/apply-signal (tk/compile machine {:state-path [:workflow :state]})
                              {:workflow {:state :draft}, :id 1} :submit))))

    (testing ":get-state and :set-state for anything else"
      (let [machine (tk/compile machine {:get-state (fn [_machine value] (keyword (:status value)))
                                         :set-state (fn [_machine value state] (assoc value :status (name state)))})]
        (is (= {:status "submitted"} (tk/apply-signal machine {:status "draft"} :submit)))
        (is (= :submitted (tk/transfers-to machine {:status "draft"} :submit)))))

    (testing "tk/current-state reads the state the same way"
      (is (= :draft (tk/current-state (tk/compile machine {:state-path [:workflow :state]})
                                      {:workflow {:state :draft}}))))

    (testing "a value whose current state isn't defined throws"
      (is (thrown-match? ExceptionInfo
                         {:type ::tk/unknown-state, :state :deleted}
                         (tk/apply-signal machine {:state :deleted} :submit)))
      (is (thrown-match? ExceptionInfo
                         {:type ::tk/unknown-state, :state nil}
                         (tk/transfers-to machine {:status :draft} :submit))))))

(deftest missing-callback-test
  (let [machine {:states [{:name        :draft
                           :transitions [{:on :submit, :to :submitted, :guards [:has-title?]}
                                         {:on :touch, :actions [:touch]}]}
                          {:name :submitted}]}]

    (testing "a definition without functions is valid, and can be queried where no guards run"
      (is (tk/validate machine)))

    (testing "running a guard without :guard? throws"
      (is (thrown-match? ExceptionInfo
                         {:type   ::tk/missing-guard-fn
                          :state  :draft
                          :signal :submit
                          :guard  :has-title?}
                         (tk/apply-signal machine {:state :draft} :submit)))
      (is (thrown-with-msg? ExceptionInfo
                            #"guard :has-title\? in state \[:draft\], but the state machine has no :guard\? function"
                            (tk/apply-signal machine {:state :draft} :submit))))

    (testing "running an action without :action! throws"
      (is (thrown-match? ExceptionInfo
                         {:type   ::tk/missing-action-fn
                          :state  :draft
                          :signal :touch
                          :action :touch}
                         (tk/apply-signal machine {:state :draft} :touch))))

    (testing "transfers-to doesn't need :action!"
      (is (= :submitted (tk/transfers-to (assoc machine :guard? (constantly true)) {:state :draft} :submit))))))

(deftest invalid-action-result-test
  (let [machine (tk/compile {:states  [{:name        :draft
                                        :transitions [{:on :submit, :to :submitted, :actions [:notify]}]}
                                       {:name  :submitted
                                        :enter {:actions [:notify]}}]
                             :action! (fn [{:keys [action]} value]
                                        (when-not (= :notify action) value))})]
    (testing "an action that loses the value throws"
      (is (thrown-match? ExceptionInfo
                         {:type       ::tk/invalid-action-result
                          :action     :notify
                          :state      :draft
                          :signal     :submit
                          :transition {:on :submit, :to :submitted}}
                         (tk/apply-signal machine {:state :draft, :title "Report"} :submit)))
      (is (thrown-with-msg? ExceptionInfo
                            #"action :notify in state \[:draft\] returned nil: an action returns the new value"
                            (tk/apply-signal machine {:state :draft, :title "Report"} :submit))))

    (testing "also in the queries that run actions, and in enter actions"
      (is (thrown-match? ExceptionInfo
                         {:type ::tk/invalid-action-result}
                         (tk/explain-signal machine {:state :draft} :submit)))
      (is (thrown-match? ExceptionInfo
                         {:type ::tk/invalid-action-result, :action :notify}
                         (tk/start machine {:title "Report"} :submitted))))

    (testing "an action that gets nil may return nil"
      (is (= {:state :submitted} (tk/start machine nil :submitted))))))

(deftest invalid-set-state-result-test
  (let [machine (tk/compile {:states    [{:name :draft, :transitions [{:on :submit, :to :submitted}]}
                                         {:name :submitted}]
                             :get-state (fn [_ value] (:status value))
                             :set-state (fn [_ _ _] nil)})]
    (is (thrown-match? ExceptionInfo
                       {:type ::tk/invalid-set-state-result, :state :submitted}
                       (tk/apply-signal machine {:status :draft} :submit)))))

(deftest guard-exceptions-test
  (let [machine (tk/compile {:states [{:name        :draft
                                       :transitions [{:on :submit, :to :submitted, :guards [:fails]}
                                                     {:on :submit, :to :rejected}]}
                                      {:name :submitted}
                                      {:name :rejected}]})]
    (doseq [[desc error] [["ex-info" (ex-info "database is down" {:type ::db-down})]
                          ["other errors" #?(:clj (RuntimeException. "database is down")
                                             :cljs (js/Error. "database is down"))]]]
      (testing (str desc " thrown by a guard propagate, and don't reject the transition")
        (let [machine (assoc machine :guard? (fn [_ _] (throw error)))]
          (doseq [[f-name f] [["apply-signal" #(tk/apply-signal machine {:state :draft} :submit)]
                              ["transition" #(tk/transition machine {:state :draft} :submit)]
                              ["transfers-to" #(tk/transfers-to machine {:state :draft} :submit)]
                              ["allowed-signals" #(tk/allowed-signals machine {:state :draft} [:submit])]
                              ["apply-guards" #(tk/apply-guards machine {:state :draft} :submit)]]]
            (testing f-name
              (is (identical? error (try (f) nil (catch #?(:clj Throwable :cljs :default) e e)))))))))))
