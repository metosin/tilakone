(ns example.split-order
  "An order split into suborders, one per contractor: a parent machine with a
  varying number of child machines.

  The number of suborders varies per order, so they can't be regions of a
  parallel state. Each suborder is its own value with its own machine, and a
  small coordinator connects them:

  1. The order's actions don't touch the suborders. They add messages to the
     order's `:outbox` (create a suborder, cancel one), and the coordinator
     applies them in the same transaction, `handle`, a pure function of the
     whole database.
  2. After each suborder transition, the coordinator sends the order a
     `:suborder-changed` signal with a small projection of the suborder's
     state, its `status` (`:waiting`, `:started`, `:done`, …), not its state
     names. The order keeps a copy of each status, and its guards read only
     that: the two machines can change their states independently.
  3. The order accepts `:suborder-changed` in every state, final ones
     included: it's a transition without `:to` on `:order`, the parent of all
     its states. A suborder still reports back after the order has ended,
     e.g. a contractor confirming a cancellation, and with the default
     `:unhandled :throw` that would fail the contractor's update.
  4. `test/example/split_order_test.clj` sends random allowed signals to an
     order and its suborders, and checks the invariants after every step: no
     exceptions, a delivered order has only done suborders, a cancelled one
     no live suborders, and the order's copy of each status is current.

  The database is kept in an atom.

  Compare SCXML's `<invoke>` and XState's `spawnChild` and `sendParent`, which
  run the child machines for you."
  (:require [tilakone.core :as tk]))

(defn match? [signal on]
  (= (:type signal) on))

;;
;; A suborder: what one contractor does. A flat FSM.
;;

(def suborder-fsm
  (tk/compile
   {:states [{:name        :offered
              :transitions [{:on :accept, :to :accepted}
                            {:on :decline, :to :declined}
                            ; Nothing started yet, so cancelled at once:
                            {:on :cancel, :to :cancelled}]}
             {:name        :accepted
              :transitions [{:on :start, :to :working}
                            {:on :cancel, :to :cancelling}]}
             {:name        :working
              :transitions [{:on :finish, :to :done}
                            {:on :cancel, :to :cancelling}]}
             ; The contractor confirms, maybe much later:
             {:name        :cancelling
              :transitions [{:on :cancel-confirmed, :to :cancelled}]}
             {:name :done}
             {:name :declined}
             {:name :cancelled}]
    :match?  match?}))

(defn status
  "What the order needs to know of a suborder: a projection of its state,
  so the order doesn't depend on the suborder's state names."
  [suborder]
  (case (tk/current-state suborder-fsm suborder)
    (:offered :accepted) :waiting
    :working :started
    :done :done
    :declined :declined
    :cancelling :cancelling
    :cancelled :cancelled))

(def live?
  "The statuses of a suborder that is still going, and can be cancelled."
  #{:waiting :started})

;;
;; The order
;;

(def order-machine
  (tk/compile
   {:states  [{:name        :order
               ; In every state, final ones included:
               :transitions [{:on :suborder-changed, :actions [:record-suborder]}]
               :states      [{:name        :draft
                              :transitions [{:on :place, :to :in-progress, :actions [:create-suborders]}]}
                             {:name        :in-progress
                              :transitions [{:on :cancel, :to :cancelled, :actions [:cancel-suborders]}]
                              ; Read the order's copy of the statuses, after :record-suborder:
                              :always      [{:to :delivered, :guards [:all-done?]}
                                            {:to :cancelled, :guards [:any-declined?], :actions [:cancel-suborders]}]}
                             {:name :delivered, :type :final}
                             {:name :cancelled, :type :final}]}]
    :match?  match?
    :guard?  (fn [{:keys [guard]} order]
               (let [statuses (vals (:suborders order))]
                 (case guard
                   :all-done?     (every? #{:done} statuses)
                   :any-declined? (boolean (some #{:declined} statuses)))))
    :action! (fn [{:keys [action signal]} order]
               (case action
                 :create-suborders (reduce (fn [order contractor]
                                             (-> order
                                                 (assoc-in [:suborders contractor] :waiting)
                                                 (update :outbox (fnil conj []) {:type :create-suborder, :contractor contractor})))
                                           order
                                           (:contractors signal))
                 :cancel-suborders (reduce (fn [order [contractor status]]
                                             (cond-> order
                                               (live? status) (update :outbox (fnil conj []) {:type :cancel-suborder, :contractor contractor})))
                                           order
                                           (sort (:suborders order)))
                 :record-suborder  (assoc-in order [:suborders (:contractor signal)] (:status signal))))}))

(defn order-state
  "The order's state, e.g. `:in-progress`, without the `:order` parent."
  [order]
  (:order (tk/current-state order-machine order)))

;;
;; The coordinator
;;

(defn- step
  "Handles one message, and returns the database and the messages it led to."
  [db {:keys [order contractor signal] :as message}]
  (case (:type message)
    ; A signal to the order. Its outbox becomes messages to the suborders, and
    ; isn't stored:
    :order-signal
    (let [order' (tk/apply-signal order-machine (get-in db [:orders order]) signal)]
      [(assoc-in db [:orders order] (dissoc order' :outbox))
       (for [{:keys [type contractor]} (:outbox order')]
         (case type
           :create-suborder {:type :create-suborder, :order order, :contractor contractor}
           :cancel-suborder {:type :suborder-signal, :order order, :contractor contractor, :signal {:type :cancel}}))])

    :create-suborder
    [(assoc-in db [:suborders [order contractor]] {:order order, :contractor contractor, :state :offered})
     []]

    ; A signal to a suborder. The order hears of its new status:
    :suborder-signal
    (let [suborder' (tk/apply-signal suborder-fsm (get-in db [:suborders [order contractor]]) signal)]
      [(assoc-in db [:suborders [order contractor]] suborder')
       [{:type   :order-signal
         :order  order
         :signal {:type :suborder-changed, :contractor contractor, :status (status suborder')}}]])))

(defn handle
  "Handles a signal to an order (`{:type :order-signal, :order <id>, :signal
  <signal>}`) or to a suborder (`{:type :suborder-signal, :order <id>,
  :contractor <contractor>, :signal <signal>}`), and all the messages it leads
  to, in order. Returns the new database, or throws, so a failure leaves
  nothing half done."
  [db message]
  (loop [db db, queue [message]]
    (if-let [[message & more] (seq queue)]
      (let [[db' messages] (step db message)]
        (recur db' (concat more messages)))
      db)))

(defn create-order
  "A new order, started in the machine's first state, `:order`, and so in its
  initial substate: `:state {:order :draft}`. Built from the machine, so the
  code doesn't repeat the chart's structure."
  [db id]
  (assoc-in db [:orders id] (tk/start order-machine {:id id, :suborders {}})))

(defn suborders-of [db id]
  (sort-by :contractor (for [[[order _] suborder] (:suborders db) :when (= id order)] suborder)))

;;
;; The database
;;

(def db (atom {:orders {}, :suborders {}}))

(defn handle! [message]
  (swap! db handle message))

(defn order-signal! [id signal]
  (handle! {:type :order-signal, :order id, :signal signal}))

(defn suborder-signal! [id contractor signal]
  (handle! {:type :suborder-signal, :order id, :contractor contractor, :signal signal}))

;;
;; Try it:
;;

(comment

  (swap! db create-order 1)
  (order-signal! 1 {:type :place, :contractors ["electrician" "plumber"]})
  (get-in @db [:orders 1])
  ;=> {:id 1, :state {:order :in-progress}
  ;    :suborders {"electrician" :waiting, "plumber" :waiting}}
  (map :state (suborders-of @db 1))
  ;=> (:offered :offered)

  ;; The order's copy follows the suborders:
  (suborder-signal! 1 "electrician" {:type :accept})
  (suborder-signal! 1 "electrician" {:type :start})
  (get-in @db [:orders 1 :suborders])
  ;=> {"electrician" :started, "plumber" :waiting}

  ;; When the last suborder is done, the order is delivered:
  (suborder-signal! 1 "electrician" {:type :finish})
  (suborder-signal! 1 "plumber" {:type :accept})
  (suborder-signal! 1 "plumber" {:type :start})
  (suborder-signal! 1 "plumber" {:type :finish})
  (order-state (get-in @db [:orders 1]))
  ;=> :delivered

  ;; Cancelling an order cancels its live suborders. A suborder that has
  ;; started waits for the contractor to confirm:
  (swap! db create-order 2)
  (order-signal! 2 {:type :place, :contractors ["electrician" "plumber"]})
  (suborder-signal! 2 "plumber" {:type :accept})

  ;; The order machine alone only asks for it, in the outbox:
  (tk/apply-signal order-machine (get-in @db [:orders 2]) {:type :cancel})
  ;=> {:id 2, :state {:order :cancelled}
  ;    :suborders {"electrician" :waiting, "plumber" :waiting}
  ;    :outbox [{:type :cancel-suborder, :contractor "electrician"}
  ;             {:type :cancel-suborder, :contractor "plumber"}]}

  ;; The coordinator does it, and the order hears back:
  (order-signal! 2 {:type :cancel})
  (map (juxt :contractor :state) (suborders-of @db 2))
  ;=> (["electrician" :cancelled] ["plumber" :cancelling])

  ;; The confirmation comes after the order has been cancelled, and the
  ;; order still takes it:
  (suborder-signal! 2 "plumber" {:type :cancel-confirmed})
  (get-in @db [:orders 2])
  ;=> {:id 2, :state {:order :cancelled}
  ;    :suborders {"electrician" :cancelled, "plumber" :cancelled}}

  ;; A contractor that declines cancels the order, and the other suborders:
  (swap! db create-order 3)
  (order-signal! 3 {:type :place, :contractors ["electrician" "plumber"]})
  (suborder-signal! 3 "plumber" {:type :decline})
  (order-state (get-in @db [:orders 3]))
  ;=> :cancelled
  (map (juxt :contractor :state) (suborders-of @db 3))
  ;=> (["electrician" :cancelled] ["plumber" :declined])
  )
