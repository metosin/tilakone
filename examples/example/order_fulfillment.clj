(ns example.order-fulfillment
  "Sales orders, with a fulfillment process that differs per customer:

  - A default process is defined once. Customers get variants of it, built in
    code with `tk/assoc-state`, `tk/update-state`, `tk/remove-states` and
    `tk/merge-states`: big customers approve orders over their own limit
    first, a small shop's supplier ships directly, without picking in our
    warehouse.
  - Most signals come from other systems: the payment provider, the warehouse
    and the carrier. They carry data, e.g. the paid amount or a tracking code.
  - The order keeps its state under `:status`, and a history of its
    transitions.
  - The guards and actions are implemented in a `tilakone.registry`, by name.
    Most are keywords, but the approval guards are tuples with the customer's
    limit, e.g. `[:needs-approval 10000]`, checked by their schema.
  - Each variant can be drawn, to review it with the customer.

  The orders are kept in an atom."
  (:require [tilakone.core :as tk]
            [tilakone.diagram :as tkd]
            [tilakone.malli :as tkm]
            [tilakone.mermaid :as mermaid]
            [tilakone.registry :as registry]))

;;
;; The default process
;;

(def default-process
  {:value-schema  [:map
                   [:id :int]
                   [:customer :keyword]
                   [:status :keyword]
                   [:total pos-int?]
                   [:paid {:optional true} :int]
                   [:tracking {:optional true} :string]
                   [:approved? {:optional true} :boolean]
                   [:history {:optional true} [:vector :map]]]
   :signal-schema [:multi {:dispatch :type}
                   [:payment-received [:map [:type :keyword] [:amount pos-int?]]]
                   [:picked [:map [:type :keyword]]]
                   [:shipped [:map [:type :keyword] [:tracking :string]]]
                   [:delivered [:map [:type :keyword]]]
                   [:cancel [:map [:type :keyword] [:reason :string]]]]
   :states        [{:name        :new
                    :desc        "Waiting for payment"
                    :transitions [{:on      :payment-received
                                   :to      :paid
                                   :guards  [:paid-in-full]
                                   :actions [:record-payment]}
                                  {:on :cancel, :to :cancelled}]}
                   {:name        :paid
                    :desc        "Paid, waiting to be picked"
                    :transitions [{:on :picked, :to :picked}
                                  {:on :cancel, :to :cancelled, :actions [:refund]}]}
                   {:name        :picked
                    :desc        "Picked in the warehouse"
                    :transitions [{:on :shipped, :to :shipped, :actions [:record-tracking]}]}
                   {:name         :shipped
                    :value-schema [:map [:tracking :string]]
                    :transitions  [{:on :delivered, :to :delivered}]}
                   {:name :delivered}
                   {:name :cancelled}]})

;;
;; Variants per customer
;;

(defn with-approval
  "Orders over the limit need the customer's approval before they can be paid.
  The limit is a parameter of the guards, so each customer can have their own."
  [process limit]
  (-> process
      (tk/update-state :new update :transitions
                       (fn [transitions]
                         (into [{:on :submit, :to :awaiting-approval, :guards [[:needs-approval limit]]}]
                               (for [t transitions]
                                 (cond-> t
                                   (= :payment-received (:on t)) (update :guards conj [:approved-if-needed limit]))))))
      (tk/assoc-state {:name        :awaiting-approval
                       :desc        "Waiting for the customer's approval"
                       :transitions [{:on :approved, :to :new, :actions [:record-approval]}
                                     {:on :cancel, :to :cancelled}]})
      (update :signal-schema conj
              [:submit [:map [:type :keyword]]]
              [:approved [:map [:type :keyword]]])))

(def bigco-process (with-approval default-process 10000))
(def megacorp-process (with-approval default-process 50000))

(def dropship-process
  "The supplier ships directly to the customer: no picking in our warehouse."
  (-> default-process
      (tk/remove-states [:picked])
      (tk/update-state :paid assoc
                       :desc "Paid, the supplier ships"
                       :transitions [{:on :shipped, :to :shipped, :actions [:record-tracking]}
                                     {:on :cancel, :to :cancelled, :actions [:refund]}])))

;;
;; What the guards and actions mean
;;

(defn match? [signal on]
  (= (:type signal) on))

(defn- over-limit? [{[_ limit] :guard} order]
  (> (:total order) limit))

(def registry
  "The guards and actions of every process, by name. `registry/compile` checks
  that a process only uses these."
  {:guards  {:paid-in-full       {:desc "The payment covers the total"
                                  :fn   (fn [{:keys [signal]} order] (>= (:amount signal) (:total order)))}
             ;; [:needs-approval limit], [:approved-if-needed limit]:
             :needs-approval     {:desc   "Over the approval limit, and not approved yet"
                                  :schema [:tuple [:= :needs-approval] pos-int?]
                                  :fn     (fn [fsm order] (and (over-limit? fsm order) (not (:approved? order))))}
             :approved-if-needed {:desc   "Under the approval limit, or approved"
                                  :schema [:tuple [:= :approved-if-needed] pos-int?]
                                  :fn     (fn [fsm order] (or (not (over-limit? fsm order)) (:approved? order)))}}
   :actions {:record-payment  {:fn (fn [{:keys [signal]} order] (assoc order :paid (:amount signal)))}
             :record-tracking {:fn (fn [{:keys [signal]} order] (assoc order :tracking (:tracking signal)))}
             :record-approval {:fn (fn [_ order] (assoc order :approved? true))}
             :refund          {:fn (fn [_ order] (assoc order :refunded (:paid order)))}}})

(def validation
  (tkm/create (tkm/registry-schemas registry)))

(def processes
  "customer -> the compiled process. A process is checked when it's compiled:
  a variant that e.g. removes a state but still has a transition to it, uses
  a guard that isn't in the registry, or gives a guard a wrong parameter,
  fails here, not with an order."
  (into {}
        (for [[customer process] {:default   default-process
                                  :bigco     bigco-process
                                  :megacorp  megacorp-process
                                  :smallshop dropship-process}]
          [customer (registry/compile process registry
                                      {:match?     match?
                                       :state-path :status
                                       :validation validation})])))

(defn process-for [customer]
  (get processes customer (:default processes)))

;;
;; Orders
;;

(def orders (atom {}))

(defn create-order! [id customer total]
  (let [order {:id id, :customer customer, :status :new, :total total}]
    (swap! orders assoc id order)
    order))

(defn handle-signal!
  "Applies a signal, e.g. from the payment provider, to the order, with a
  history entry, and saves it."
  [id signal]
  (let [order                   (get @orders id)
        {:keys [value from to]} (tk/transition (process-for (:customer order)) order signal)
        order'                  (update value :history (fnil conj []) {:from from, :to to, :signal (:type signal)})]
    (swap! orders assoc id order')
    order'))

(defn next-steps
  "What can happen to the order next: the signals of its current state's
  transitions."
  [id]
  (let [order (get @orders id)]
    (mapv :on (tk/transitions (process-for (:customer order)) order))))

(defn- label
  "Labels for the diagram: the approval guards' limit is shown readably,
  `[:needs-approval 10000]` as `needs-approval (limit 10000)`."
  [x]
  (if (vector? x)
    (let [[guard limit] x]
      (str (tkd/label guard) " (limit " limit ")"))
    (tkd/label x)))

(defn diagram
  "The customer's process as a Mermaid diagram, e.g. to review it with the
  customer. With an order id, the order's state is marked."
  ([customer] (diagram customer nil))
  ([customer id]
   (mermaid/transform (process-for customer)
                      {:value (some->> id (get @orders))
                       :label label})))

;;
;; Try it:
;;

(comment

  (create-order! 1 :acme 120)
  (next-steps 1)
  ;=> [:payment-received :cancel]

  (handle-signal! 1 {:type :payment-received, :amount 100})
  ;=> throws: forbidden by guard(s), [:paid-in-full]

  (handle-signal! 1 {:type :payment-received, :amount 120})
  (handle-signal! 1 {:type :picked})
  (handle-signal! 1 {:type :shipped, :tracking "JJ123"})
  ;=> {:id 1, :customer :acme, :status :shipped, :total 120, :paid 120, :tracking "JJ123"
  ;    :history [{:from :new, :to :paid, :signal :payment-received}
  ;              {:from :paid, :to :picked, :signal :picked}
  ;              {:from :picked, :to :shipped, :signal :shipped}]}

  ;; The carrier must send a tracking code:
  (handle-signal! 1 {:type :shipped})
  ;=> throws: invalid signal, {:tracking ["missing required key"]}

  ;; Big orders of bigco need approval before they can be paid:
  (create-order! 2 :bigco 25000)
  (handle-signal! 2 {:type :payment-received, :amount 25000})
  ;=> throws: forbidden by guard(s), [[:approved-if-needed 10000]]
  (handle-signal! 2 {:type :submit})
  ;=> {... :status :awaiting-approval ...}
  (handle-signal! 2 {:type :approved})
  ;=> {... :status :new, :approved? true ...}
  (handle-signal! 2 {:type :payment-received, :amount 25000})
  ;=> {... :status :paid ...}

  ;; megacorp has a higher limit:
  (create-order! 4 :megacorp 25000)
  (handle-signal! 4 {:type :payment-received, :amount 25000})
  ;=> {... :status :paid ...}

  ;; The limit is checked by the guard's schema, when the variant is compiled:
  (registry/compile (with-approval default-process "10000") registry {:validation validation})
  ;=> throws: invalid FSM: FSM does not match schema

  ;; A small shop's orders aren't picked in our warehouse:
  (create-order! 3 :smallshop 80)
  (handle-signal! 3 {:type :payment-received, :amount 80})
  (next-steps 3)
  ;=> [:shipped :cancel]

  (println (diagram :smallshop 3))
  ;; stateDiagram-v2
  ;;   state "new" as s0
  ;;   s0 : Waiting for payment
  ;;   state "paid" as s1
  ;;   s1 : Paid, the supplier ships
  ;;   state "shipped" as s2
  ;;   state "delivered" as s3
  ;;   state "cancelled" as s4
  ;;   s0 --> s1 : payment-received [paid-in-full] / record-payment
  ;;   s0 --> s4 : cancel
  ;;   s1 --> s2 : shipped / record-tracking
  ;;   s1 --> s4 : cancel / refund
  ;;   s2 --> s3 : delivered
  ;;   classDef current stroke:#f0a030,stroke-width:4px
  ;;   class s1 current

  ;; A variant is checked like any process: removing :picked without changing
  ;; the transition to it fails.
  (tk/explain (tk/remove-states default-process [:picked]))
  ;=> ({:type :tilakone.core/unknown-target-state
  ;     :message "state [:paid] has transition [on :picked] to unknown state [:picked]", ...})
  )
