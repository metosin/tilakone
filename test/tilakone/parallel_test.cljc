(ns tilakone.parallel-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [tilakone.core :as tk])
  #?(:clj (:import (clojure.lang ExceptionInfo))))

;; Each state logs its :enter and :leave actions, and transitions their own,
;; so the tests can check what ran, in which order.

(defn- state [state-name & {:as more}]
  (merge {:name  state-name
          :enter {:actions [[:enter state-name]]}
          :leave {:actions [[:leave state-name]]}}
         more))

(def machine
  (tk/compile
   {:states  [(state :new
                     :transitions [{:on :start, :to :fulfillment}
                                   {:on :prepaid, :to :paid}])
              (state :fulfillment
                     :type :parallel
                     :transitions [{:on :cancel, :to :cancelled, :actions [:cancel]}]
                     :states [(state :payment
                                     :states [(state :unpaid
                                                     :transitions [{:on :pay, :to :paid}
                                                                   {:on :tick, :actions [:tick-payment]}])
                                              (state :paid
                                                     :transitions [{:on :rush, :to :express}])])
                              (state :shipping
                                     :states [(state :packing
                                                     :transitions [{:on :ship, :to :shipped, :guards [[:in :paid]]}
                                                                   {:on :tick, :actions [:tick-shipping]}])
                                              (state :shipped
                                                     :transitions [{:on :cancel, :to :returned}])
                                              (state :express)
                                              (state :returned)])])
              (state :cancelled)]
    :guard?  (fn [{:keys [guard active]} _]
               (let [[kind state-name] guard]
                 (case kind
                   :in (contains? active state-name))))
    :action! (fn [{:keys [action]} value] (update value :log (fnil conj []) action))}))

(defn- apply-signals [value & signals]
  (reduce #(tk/apply-signal machine %1 %2) value signals))

(def started {:state {:fulfillment {:payment :unpaid, :shipping :packing}}})

(deftest enter-a-parallel-state-test
  (testing "entering a parallel state enters all its regions"
    (is (= {:state {:fulfillment {:payment :unpaid, :shipping :packing}}
            :log   [[:leave :new]
                    [:enter :fulfillment] [:enter :payment] [:enter :unpaid] [:enter :shipping] [:enter :packing]]}
           (apply-signals {:state :new} :start))))

  (testing "a transition to a state in a region enters the other regions' initial states"
    (is (= {:state {:fulfillment {:payment :paid, :shipping :packing}}
            :log   [[:leave :new]
                    [:enter :fulfillment] [:enter :payment] [:enter :paid] [:enter :shipping] [:enter :packing]]}
           (apply-signals {:state :new} :prepaid)))))

(deftest regions-test
  (testing "a signal one region handles changes only that region"
    (is (= {:state {:fulfillment {:payment :paid, :shipping :packing}}
            :log   [[:leave :unpaid] [:enter :paid]]}
           (apply-signals started :pay))))

  (testing "a signal both regions handle is handled by both, in order"
    (is (= {:state {:fulfillment {:payment :unpaid, :shipping :packing}}
            :log   [:tick-payment :tick-shipping]}
           (apply-signals started :tick))))

  (testing "a guard can check another region's state"
    (is (thrown-match? ExceptionInfo
                       {:type ::tk/rejected-by-guard}
                       (apply-signals started :ship)))
    (is (= {:fulfillment {:payment :paid, :shipping :shipped}}
           (:state (apply-signals started :pay :ship))))))

(deftest leave-a-parallel-state-test
  (testing "the parallel state's transition leaves all regions, innermost and last first, once"
    (is (= {:state :cancelled
            :log   [[:leave :packing] [:leave :shipping] [:leave :unpaid] [:leave :payment] [:leave :fulfillment]
                    :cancel [:enter :cancelled]]}
           (apply-signals started :cancel))))

  (testing "a region's own transition takes precedence over the parallel state's"
    (is (= {:fulfillment {:payment :paid, :shipping :returned}}
           (:state (apply-signals started :pay :ship :cancel)))))

  (testing "a transition from one region to another leaves and enters the whole parallel state"
    (is (= {:state {:fulfillment {:payment :unpaid, :shipping :express}}
            :log   [[:leave :packing] [:leave :shipping] [:leave :paid] [:leave :payment] [:leave :fulfillment]
                    [:enter :fulfillment] [:enter :payment] [:enter :unpaid] [:enter :shipping] [:enter :express]]}
           (apply-signals {:state {:fulfillment {:payment :paid, :shipping :packing}}} :rush)))))

(deftest current-state-test
  (testing "every region must have its current state"
    (is (thrown-match? ExceptionInfo
                       {:type ::tk/unknown-state}
                       (apply-signals {:state {:fulfillment {:payment :unpaid}}} :pay)))
    (is (thrown-match? ExceptionInfo
                       {:type ::tk/unknown-state}
                       (apply-signals {:state {:fulfillment {:payment :unpaid, :shipping :paid}}} :pay)))
    (is (thrown-match? ExceptionInfo
                       {:type ::tk/compound-state}
                       (apply-signals {:state :fulfillment} :pay)))))

(deftest queries-test
  (testing "active-states in document order"
    (is (= [:fulfillment :payment :unpaid :shipping :packing] (tk/active-states machine started))))

  (testing "in-state?"
    (is (tk/in-state? machine started :unpaid))
    (is (tk/in-state? machine started :shipping))
    (is (not (tk/in-state? machine started :paid))))

  (testing "transfers-to"
    (is (= {:fulfillment {:payment :paid, :shipping :packing}} (tk/transfers-to machine started :pay)))
    (is (= :cancelled (tk/transfers-to machine started :cancel)))
    (is (nil? (tk/transfers-to machine started :ship))))

  (testing "allowed-signals"
    (is (= [:pay :tick :cancel] (tk/allowed-signals machine started [:pay :ship :tick :cancel :rush]))))

  (testing "transitions of every region, each once"
    (is (= [:pay :tick :cancel :ship :tick]
           (map :on (tk/current-transitions machine started)))))

  (testing "transition reports every transition taken"
    (is (match? {:to          {:fulfillment {:payment :unpaid, :shipping :packing}}
                 :transitions [{:actions [:tick-payment]} {:actions [:tick-shipping]}]}
                (tk/transition machine started :tick)))))

(deftest leaves-test
  (is (= #{:unpaid :packing} (tk/state->leaves machine (:state started))))
  (is (= (:state started) (tk/leaves->state machine #{:unpaid :packing})))
  (testing "not a valid state"
    (is (nil? (tk/leaves->state machine #{:unpaid})))
    (is (nil? (tk/leaves->state machine #{:unpaid :paid :packing})))))

(deftest state-names-test
  (testing "all states, and the innermost ones, in document order"
    (is (= [:new :fulfillment :payment :unpaid :paid :shipping :packing :shipped :express :returned :cancelled]
           (tk/state-names machine)))
    (is (= [:new :unpaid :paid :packing :shipped :express :returned :cancelled]
           (tk/leaf-names machine))))

  (testing "the active states of a state, not of a value"
    (is (= [:fulfillment :payment :unpaid :shipping :packing]
           (tk/state->active machine (:state started))))
    (is (= [:new] (tk/state->active machine :new)))
    (is (nil? (tk/state->active machine :payment)))))

(deftest flags-test
  (testing "the state stored as a flag per state, parents included"
    (let [flag   (fn [state-name] (keyword (str (name state-name) "?")))
          stored (tk/compile machine
                             {:get-state (fn [machine value]
                                           (tk/leaves->state machine (set (filter (comp value flag) (tk/leaf-names machine)))))
                              :set-state (fn [machine value state]
                                           (let [active (set (tk/state->active machine state))]
                                             (reduce #(assoc %1 (flag %2) (contains? active %2))
                                                     value
                                                     (tk/state-names machine))))})]
      (is (= {:new?      false, :fulfillment? true, :payment? true, :unpaid? false, :paid? true
              :shipping? true, :packing? true, :shipped? false, :express? false, :returned? false
              :cancelled? false}
             (as-> {:new? true} value
               (tk/apply-signal stored value :start)
               (tk/apply-signal stored value :pay)
               (dissoc value :log)))))))

(deftest nested-parallel-test
  (let [machine {:states [{:name        :off
                           :transitions [{:on :on, :to :on}]}
                          {:name        :on
                           :initial     :both
                           :transitions [{:on :off, :to :off}]
                           :states      [{:name :idle}
                                         {:name   :both
                                          :type   :parallel
                                          :states [{:name   :a
                                                    :states [{:name :a1, :transitions [{:on :next, :to :a2}]}
                                                             {:name :a2}]}
                                                   {:name   :b
                                                    :states [{:name :b1}
                                                             {:name :b2}]}]}]}]}]
    (is (= {:state {:on {:both {:a :a1, :b :b1}}}} (tk/apply-signal machine {:state :off} :on)))
    (is (= {:state {:on {:both {:a :a2, :b :b1}}}} (tk/apply-signal machine {:state {:on {:both {:a :a1, :b :b1}}}} :next)))
    (is (= {:state :off} (tk/apply-signal machine {:state {:on {:both {:a :a1, :b :b1}}}} :off)))
    (testing "start"
      (is (= {:on {:both {:a :a1, :b :b1}}} (:state (tk/start machine {} :on))))
      (is (= {:on {:both {:a :a2, :b :b1}}} (:state (tk/start machine {} :a2))))
      (is (= {:on :idle} (:state (tk/start machine {} :idle)))))))

(deftest start-state-test
  (testing "a parallel state enters all its regions"
    (is (= (:state started) (:state (tk/start machine {} :fulfillment)))))
  (testing "a state in a region enters the other regions' initial states"
    (is (= {:fulfillment {:payment :paid, :shipping :packing}} (:state (tk/start machine {} :paid))))
    (is (= {:fulfillment {:payment :unpaid, :shipping :shipped}} (:state (tk/start machine {} :shipped)))))
  (testing "a region enters its initial substate and the other regions"
    (is (= (:state started) (:state (tk/start machine {} :shipping))))))

(deftest validation-test
  (is (nil? (tk/explain machine)))
  (testing "regions have substates"
    (is (match? [{:type ::tk/region-without-substates, :state :p, :region :a}]
                (tk/explain {:states [{:name :p, :type :parallel, :states [{:name :a}
                                                                           {:name :b, :states [{:name :b1}]}]}]}))))
  (testing "a parallel state has no :initial"
    (is (match? [{:type ::tk/initial-in-parallel-state, :state :p}]
                (tk/explain {:states [{:name :p, :type :parallel, :initial :b, :states [{:name :b, :states [{:name :b1}]}]}]}))))
  (testing "a parallel state has substates"
    (is (match? [{:type ::tk/parallel-without-substates, :state :p}]
                (tk/explain {:states [{:name :p, :type :parallel}]})))
    (is (match? [{:type ::tk/parallel-without-substates, :state :p}]
                (tk/explain {:states [{:name :p, :type :parallel, :states []}]}))))
  (testing "unknown :type"
    (is (match? [{:type ::tk/unknown-state-type, :state :p, :state-type :concurrent}]
                (tk/explain {:states [{:name :p, :type :concurrent}]})))))

(deftest several-transitions-test
  (let [machine {:states  [(state :p
                                  :type :parallel
                                  :states [(state :ra
                                                  :states [(state :a1 :transitions [{:on :go, :to :done, :actions [:t-a]}
                                                                                    {:on :both, :to :a2, :actions [:t-a]}])
                                                           (state :a2)])
                                           (state :rb
                                                  :states [(state :b1 :transitions [{:on :go, :actions [:t-b]}
                                                                                    {:on :both, :to :b2, :actions [:t-b]}])
                                                           (state :b2)])])
                           (state :done)]
                 :action! (fn [{:keys [action]} value] (update value :log (fnil conj []) action))}
        start {:state {:p {:ra :a1, :rb :b1}}}]
    (testing "all states are left first, innermost and last first, then the transitions' own actions, then states are entered"
      (is (= {:state {:p {:ra :a2, :rb :b2}}
              :log   [[:leave :b1] [:leave :a1] :t-a :t-b [:enter :a2] [:enter :b2]]}
             (tk/apply-signal machine start :both))))

    (testing "a transition without :to runs after the states are left, but not the :stay actions of the states left"
      (is (= {:state :done
              :log   [[:leave :b1] [:leave :rb] [:leave :a1] [:leave :ra] [:leave :p] :t-a :t-b [:enter :done]]}
             (tk/apply-signal machine start :go))))

    (testing "the same with the regions in the other order"
      (let [machine (update-in machine [:states 0 :states] (comp vec reverse))]
        (is (= {:state :done
                :log   [[:leave :a1] [:leave :ra] [:leave :b1] [:leave :rb] [:leave :p] :t-b :t-a [:enter :done]]}
               (tk/apply-signal machine start :go)))))))

(deftest guards-once-test
  (let [calls   (atom [])
        machine {:states [{:name        :p
                           :type        :parallel
                           :transitions [{:on :cancel, :to :cancelled, :guards [:allow]}
                                         {:on :close, :to :cancelled, :guards [:reject]}]
                           :states      [{:name :ra, :states [{:name :a1}]}
                                         {:name :rb, :states [{:name :b1}]}]}
                          {:name :cancelled}]
                 :guard? (fn [{:keys [guard]} _]
                           (swap! calls conj guard)
                           (= guard :allow))}
        start   {:state {:p {:ra :a1, :rb :b1}}}]
    (testing "a parallel state's transition, found from each region, has its guards checked once"
      (is (= {:state :cancelled} (tk/apply-signal machine start :cancel)))
      (is (= [:allow] @calls)))

    (testing "also when the guards reject it, and it's reported once"
      (reset! calls [])
      (is (thrown-match? ExceptionInfo
                         {:type        ::tk/rejected-by-guard
                          :transitions [{:transition {:on :close}}]}
                         (tk/apply-signal machine start :close)))
      (is (= [:reject] @calls)))

    (testing "transfers-to too"
      (reset! calls [])
      (is (= :cancelled (tk/transfers-to machine start :cancel)))
      (is (= [:allow] @calls)))))

(deftest stay-test
  (let [stays   (fn [state-name] {:name state-name, :stay {:actions [[:stay state-name]]}})
        machine {:states  [(assoc (stays :p)
                                  :type :parallel
                                  :transitions [{:on :note, :actions [:note]}]
                                  :states [(assoc (stays :ra) :states [(stays :a1)])
                                           (assoc (stays :rb) :states [(stays :b1)])])]
                 :action! (fn [{:keys [action]} value] (update value :log (fnil conj []) action))}]
    (testing "a parallel state's transition without :to runs the :stay actions of all its active substates"
      (is (= [:note [:stay :b1] [:stay :rb] [:stay :a1] [:stay :ra] [:stay :p]]
             (:log (tk/apply-signal machine {:state {:p {:ra :a1, :rb :b1}}} :note))))))

  (testing "no :stay actions for the states that another region's transition leaves"
    ; Found by tilakone.generative-test: :reset in :clock stays, but :reset in
    ; :work leaves and enters the whole :job, :clock included.
    (let [state   (fn [state-name & {:as more}]
                    (merge {:name  state-name
                            :enter {:actions [[:enter state-name]]}
                            :leave {:actions [[:leave state-name]]}
                            :stay  {:actions [[:stay state-name]]}}
                           more))
          machine {:states  [(state :job
                                    :type :parallel
                                    :states [(state :work
                                                    :states [(state :working :transitions [{:on :reset, :to :job}])])
                                             (state :clock
                                                    :transitions [{:on :reset, :actions [:tick]}]
                                                    :states [(state :ticking)])])]
                   :action! (fn [{:keys [action]} value] (update value :log (fnil conj []) action))}]
      (is (= [[:leave :ticking] [:leave :clock] [:leave :working] [:leave :work] [:leave :job]
              :tick
              [:enter :job] [:enter :work] [:enter :working] [:enter :clock] [:enter :ticking]]
             (:log (tk/apply-signal machine {:state {:job {:work :working, :clock :ticking}}} :reset)))))))

(deftest error-data-test
  (testing "errors name every innermost state"
    (is (thrown-match? ExceptionInfo
                       {:type   ::tk/missing-transition
                        :state  :unpaid
                        :states [:unpaid :packing]}
                       (apply-signals started :nope)))
    (is (= "missing transition from state [[:unpaid :packing]] with signal [:nope]"
           (try (apply-signals started :nope) (catch ExceptionInfo e (ex-message e)))))
    (is (thrown-match? ExceptionInfo
                       {:type   ::tk/rejected-by-guard
                        :states [:unpaid :packing]}
                       (apply-signals started :ship)))))

(deftest domain-test
  (let [machine {:states  [(state :p
                                  :type :parallel
                                  :transitions [{:on :to-a2, :to :a2}
                                                {:on :reset, :to :p}]
                                  :states [(state :ra
                                                  :states [(state :a1 :transitions [{:on :to-ra, :to :ra}])
                                                           (state :a2)])
                                           (state :rb
                                                  :states [(state :b1 :transitions [{:on :next, :to :b2}])
                                                           (state :b2)])])]
                 :action! (fn [{:keys [action]} value] (update value :log (fnil conj []) action))}
        apply   (fn [value signal] (tk/apply-signal machine value signal))]
    (testing "a parallel state's transition into one region leaves the other regions, and the parallel state, alone"
      (is (= {:state {:p {:ra :a2, :rb :b2}}
              :log   [[:leave :a1] [:enter :a2]]}
             (apply {:state {:p {:ra :a1, :rb :b2}}} :to-a2))))

    (testing "a parallel state's transition to itself resets its regions, without leaving it"
      (is (= {:state {:p {:ra :a1, :rb :b1}}
              :log   [[:leave :b2] [:leave :rb] [:leave :a2] [:leave :ra]
                      [:enter :ra] [:enter :a1] [:enter :rb] [:enter :b1]]}
             (apply {:state {:p {:ra :a2, :rb :b2}}} :reset))))

    (testing "a transition to its own region resets the region, without leaving it or the other regions"
      (is (= {:state {:p {:ra :a1, :rb :b2}}
              :log   [[:leave :a1] [:enter :a1]]}
             (apply {:state {:p {:ra :a1, :rb :b2}}} :to-ra))))))
