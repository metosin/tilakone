(ns example.split-order-test
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.test.check.clojure-test :refer [defspec]]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [example.split-order :as so]
            [tilakone.core :as tk]))

(defn- order-signal [db id signal]
  (so/handle db {:type :order-signal, :order id, :signal signal}))

(defn- suborder-signal [db id contractor signal]
  (so/handle db {:type :suborder-signal, :order id, :contractor contractor, :signal signal}))

(defn- placed [id contractors]
  (-> {:orders {}, :suborders {}}
      (so/create-order id)
      (order-signal id {:type :place, :contractors contractors})))

(defn- states [db id]
  (map (juxt :contractor :state) (so/suborders-of db id)))

(deftest split-order-test
  (testing "placing an order creates its suborders"
    (let [db (placed 1 ["electrician" "plumber"])]
      (is (= {:id 1, :state {:order :in-progress}, :suborders {"electrician" :waiting, "plumber" :waiting}}
             (get-in db [:orders 1])))
      (is (= [["electrician" :offered] ["plumber" :offered]] (states db 1)))))

  (testing "the order's copy follows the suborders, and the last one done delivers it"
    (let [db (-> (placed 1 ["electrician" "plumber"])
                 (suborder-signal 1 "electrician" {:type :accept})
                 (suborder-signal 1 "electrician" {:type :start}))]
      (is (= {"electrician" :started, "plumber" :waiting} (get-in db [:orders 1 :suborders])))
      (is (= :delivered
             (-> db
                 (suborder-signal 1 "electrician" {:type :finish})
                 (suborder-signal 1 "plumber" {:type :accept})
                 (suborder-signal 1 "plumber" {:type :start})
                 (suborder-signal 1 "plumber" {:type :finish})
                 (get-in [:orders 1])
                 (so/order-state))))))

  (testing "cancelling cancels the live suborders; a late confirmation is taken"
    (let [db (-> (placed 2 ["electrician" "plumber"])
                 (suborder-signal 2 "plumber" {:type :accept})
                 (order-signal 2 {:type :cancel}))]
      (is (= [{:type :cancel-suborder, :contractor "electrician"}
              {:type :cancel-suborder, :contractor "plumber"}]
             (:outbox (tk/apply-signal so/order-machine (get-in (placed 2 ["electrician" "plumber"]) [:orders 2]) {:type :cancel})))
          "the order machine alone only asks for it")
      (is (= [["electrician" :cancelled] ["plumber" :cancelling]] (states db 2)))
      (is (= {:id 2, :state {:order :cancelled}, :suborders {"electrician" :cancelled, "plumber" :cancelled}}
             (get-in (suborder-signal db 2 "plumber" {:type :cancel-confirmed}) [:orders 2])))))

  (testing "a contractor that declines cancels the order and the other suborders"
    (let [db (-> (placed 3 ["electrician" "plumber"])
                 (suborder-signal 3 "plumber" {:type :decline}))]
      (is (= :cancelled (so/order-state (get-in db [:orders 3]))))
      (is (= [["electrician" :cancelled] ["plumber" :declined]] (states db 3)))))

  (testing "a failure leaves nothing half done"
    (let [db (placed 4 ["electrician"])]
      (is (thrown? clojure.lang.ExceptionInfo (suborder-signal db 4 "electrician" {:type :finish})))
      (is (thrown? clojure.lang.ExceptionInfo (order-signal db 4 {:type :place, :contractors ["roofer"]}))))))

;;
;; Random allowed signals to an order and its suborders
;;

(def order-signals
  "The signals from outside: the customer's. `:suborder-changed` comes from the
  coordinator."
  [{:type :cancel}])

(def suborder-signals
  "The contractor's signals. `:cancel` comes from the order."
  (mapv #(hash-map :type %) [:accept :decline :start :finish :cancel-confirmed]))

(defn- allowed-messages
  "The messages the order and its suborders would take now, in a stable
  order."
  [db id]
  (concat
   (for [signal (tk/allowed-signals so/order-machine (get-in db [:orders id]) order-signals)]
     {:type :order-signal, :order id, :signal signal})
   (for [{:keys [contractor] :as suborder} (so/suborders-of db id)
         signal                            (tk/allowed-signals so/suborder-fsm suborder suborder-signals)]
     {:type :suborder-signal, :order id, :contractor contractor, :signal signal})))

(defn- invariant-errors
  "What's wrong with the order and its suborders, or `nil`."
  [db id]
  (let [order     (get-in db [:orders id])
        suborders (so/suborders-of db id)
        statuses  (into {} (map (juxt :contractor so/status)) suborders)]
    (seq
     (concat
      (when (not= statuses (:suborders order))
        [[:stale-copy (:suborders order) statuses]])
      (when (contains? order :outbox)
        [[:outbox-stored (:outbox order)]])
      (case (so/order-state order)
        :delivered (when-not (every? #{:done} (vals statuses))
                     [[:delivered-with-unfinished statuses]])
        :cancelled (when (some so/live? (vals statuses))
                     [[:cancelled-with-live statuses]])
        nil)))))

(defspec random-signals-keep-the-order-and-suborders-consistent 300
  (prop/for-all [contractors (gen/vector-distinct (gen/elements ["electrician" "plumber" "painter" "roofer"])
                                                  {:min-elements 1, :max-elements 4})
                 choices     (gen/vector gen/nat 0 30)]
    (loop [db              (placed 1 contractors)
           [choice & more] choices]
      (let [errors   (invariant-errors db 1)
            messages (vec (allowed-messages db 1))]
        (cond
          errors (do (println "Invariants broken:" errors) false)
          (or (nil? choice) (empty? messages)) true
          ; An exception fails the property:
          :else (recur (so/handle db (nth messages (mod choice (count messages)))) more))))))
