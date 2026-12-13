(ns tilakone.generative-test
  "Property-based tests: random statecharts, with substates and parallel
  states, driven by random signals. Checks that the FSM stays in a valid state,
  that the :enter, :leave and :stay actions match how the active states change,
  in order, and that the queries agree with what applying the signal does.

  These are invariants, not a model of the semantics: a transition to the
  wrong state that is still valid and consistent (e.g. entering the wrong
  substate) passes. The example tests specify which state is right."
  (:require [clojure.set :as set]
            [clojure.test.check.clojure-test :refer [defspec]]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [tilakone.core :as tk]
            [tilakone.util :as u])
  (:import (clojure.lang ExceptionInfo)))

;;
;; Generating statecharts:
;;

(def signals [:a :b :c])

(def signal-gen
  "A signal, or :unknown, which no transition handles."
  (gen/elements (conj signals :unknown)))

(declare compound-shape-gen)

(defn- shape-gen
  "The shape of a state: a `:leaf`, or a map with its substates as
  `:children`, or its regions as `:parallel`."
  [depth]
  (if (zero? depth)
    (gen/return :leaf)
    (gen/frequency [[4 (gen/return :leaf)]
                    [2 (compound-shape-gen depth)]
                    [1 (gen/fmap (fn [regions] {:parallel regions})
                                 (gen/vector (compound-shape-gen depth) 1 3))]])))

(defn- compound-shape-gen [depth]
  (gen/fmap (fn [children] {:children children})
            (gen/vector (shape-gen (dec depth)) 1 3)))

(defn- number
  "The states of the shapes, named `:s0`, `:s1`, ... in document order, and the
  next free number."
  [shapes i]
  (reduce (fn [[states i] shape]
            (let [state {:name (keyword (str "s" i))}]
              (cond
                (= :leaf shape)
                [(conj states state) (inc i)]

                (:children shape)
                (let [[children i'] (number (:children shape) (inc i))]
                  [(conj states (assoc state :states children)) i'])

                :else
                (let [[regions i'] (number (:parallel shape) (inc i))]
                  [(conj states (assoc state :type :parallel, :states regions)) i']))))
          [[] i]
          shapes))

(defn- transition-gen [names]
  (gen/let [on     (gen/elements signals)
            to     (gen/one-of [(gen/return nil) (gen/elements names)])
            guards (gen/vector (gen/tuple (gen/elements [:in :not-in]) (gen/elements names)) 0 1)]
    (cond-> {:on on}
      to (assoc :to to)
      (seq guards) (assoc :guards guards))))

(defn- extras-gen
  "What's added to each state: its transitions, and maybe its `:initial`."
  [names state]
  (gen/let [transitions (gen/vector (transition-gen names) 0 2)
            initial     (if (and (u/compound? state) (not= :parallel (:type state)))
                          (gen/one-of [(gen/return nil) (gen/elements (map :name (:states state)))])
                          (gen/return nil))]
    (cond-> {:transitions transitions
             :enter       {:actions [[:enter (:name state)]]}
             :leave       {:actions [[:leave (:name state)]]}
             :stay        {:actions [[:stay (:name state)]]}}
      initial (assoc :initial initial))))

(defn- decorate [states extras]
  (mapv (fn [state]
          (cond-> (merge state (get extras (:name state)))
            (:states state) (update :states decorate extras)))
        states))

(def guard?
  (fn [{:keys [guard active]} _]
    (let [[kind state-name] guard]
      (case kind
        :in (contains? active state-name)
        :not-in (not (contains? active state-name))))))

(def action!
  (fn [{:keys [action]} value]
    (update value :log conj action)))

(def fsm-gen
  (gen/bind (gen/vector (shape-gen 3) 1 4)
            (fn [shapes]
              (let [states (first (number shapes 0))
                    all    (u/all-states states)
                    names  (mapv :name all)]
                (gen/fmap (fn [extras]
                            (tk/compile {:states  (decorate states (zipmap names extras))
                                         :guard?  guard?
                                         :action! action!}))
                          (apply gen/tuple (map #(extras-gen names %) all)))))))

;;
;; Checks:
;;

(defn- initial-value
  "The value in the FSM's initial state: its first state, entered."
  [fsm]
  (let [top    (-> fsm :states first :name)
        active (cons top (u/entry-states fsm top))
        leaves (remove #(u/compound? (u/state fsm %)) active)]
    {:state (tk/leaves->state fsm (set leaves))
     :log   []}))

(defn- structure-errors
  "Checks the set of active states against the definition, without tilakone's
  own parsing of the state (it does use the compiled index to look up states
  and parents): one top-level state is active, the parent of each
  active state is active, a parallel state has all its regions active, and
  another state with substates exactly one of them."
  [fsm active]
  (concat
   (when-not (= 1 (count (filter (set (map :name (:states fsm))) active)))
     [[:top-level active]])
   (for [state-name active
         :let [s        (u/state fsm state-name)
               parent   (u/parent fsm state-name)
               children (set (map :name (:states s)))
               n        (count (set/intersection children active))]
         error      [(when (and parent (not (contains? active parent)))
                       [:parent-not-active state-name])
                     (when (and (u/parallel? s) (not= n (count children)))
                       [:region-not-active state-name])
                     (when (and (u/compound? s) (not (u/parallel? s)) (not= 1 n))
                       [:substates-active state-name n])]
         :when error]
     error)))

(defn- replay
  "Applies the `[:enter s]` and `[:leave s]` actions of the log to the active
  states, and returns the active states after, or throws. A state left must be
  active, and its substates left before it. A state entered must not be
  active, and its parent must be entered before it. `[:stay s]` must be for a
  state that's active, and that no transition of the signal leaves."
  [fsm active log]
  (let [left (set (keep (fn [[kind state-name]] (when (= :leave kind) state-name)) log))]
    (reduce (fn [active [kind state-name :as entry]]
              (let [parent   (u/parent fsm state-name)
                    problem  (case kind
                               :leave (cond
                                        (not (contains? active state-name)) "left a state that wasn't active"
                                        (some #(= state-name (u/parent fsm %)) active) "left a state before its substates")
                               :enter (cond
                                        (contains? active state-name) "entered a state that was active"
                                        (and parent (not (contains? active parent))) "entered a state before its parent")
                               :stay (cond
                                       (not (contains? active state-name)) "stay action of a state that isn't active"
                                       (contains? left state-name) "stay action of a state that is left"))]
                (when problem
                  (throw (ex-info problem {:entry entry, :active active, :log log})))
                (case kind
                  :leave (disj active state-name)
                  :enter (conj active state-name)
                  :stay active)))
            active
            log)))

(defn- fail! [message data]
  (throw (ex-info message data)))

(defn- check-state! [fsm value]
  (let [state  (tk/current-state fsm value)
        active (tk/active-states fsm value)]
    (when-not active
      (fail! "not a valid state" {:state state}))
    (when-let [errors (seq (structure-errors fsm (set active)))]
      (fail! "active states don't fit the definition" {:state state, :errors errors}))
    (when-not (= active (tk/state->active fsm state))
      (fail! "state->active disagrees with active-states" {:state state}))
    (let [leaves (tk/state->leaves fsm state)]
      (when-not (= state (tk/leaves->state fsm leaves))
        (fail! "leaves->state doesn't round-trip" {:state state, :leaves leaves})))))

(defn- step!
  "Applies the signal to the value, checks what happened, and returns the new
  value."
  [fsm value signal]
  (let [before    (set (tk/active-states fsm value))
        expected  (tk/transfers-to fsm value signal)
        outcome   (try
                    (tk/transition fsm value signal)
                    (catch ExceptionInfo e
                      (if (#{::tk/missing-transition ::tk/rejected-by-guard} (:type (ex-data e)))
                        e
                        (throw e))))
        allowed?  (seq (tk/allowed-signals fsm value [signal]))]
    (if (instance? ExceptionInfo outcome)
      (do (when (some? expected)
            (fail! "transfers-to returned a state, but the signal was not allowed"
                   {:state (tk/current-state fsm value), :signal signal, :transfers-to expected}))
          (when allowed?
            (fail! "allowed-signals allowed a signal that was not allowed" {:signal signal}))
          value)
      (let [{value' :value, to :to} outcome]
        (check-state! fsm value')
        (when-not (= to (tk/current-state fsm value'))
          (fail! ":to is not the new state" {:to to, :state (tk/current-state fsm value')}))
        (when-not (= expected to)
          (fail! "transfers-to disagrees with transition"
                 {:state (tk/current-state fsm value), :signal signal, :transfers-to expected, :to to}))
        (when-not allowed?
          (fail! "allowed-signals rejected an allowed signal" {:signal signal}))
        (let [log      (filter #(#{:enter :leave :stay} (first %)) (:log value'))
              replayed (replay fsm before log)
              after    (set (tk/active-states fsm value'))]
          (when-not (= replayed after)
            (fail! ":enter and :leave actions don't match the change in active states"
                   {:before before, :after after, :replayed replayed, :log (:log value')}))
          (when-not (apply <= 0 (map {:leave 0, :stay 1, :enter 2} (map first log)))
            (fail! "actions ran out of order: all :leave, then :stay, then :enter" {:log (:log value')})))
        (assoc value' :log [])))))

;;
;; Properties:
;;

(defspec random-signals-keep-the-fsm-consistent 300
  (prop/for-all [fsm     fsm-gen
                 signals (gen/vector signal-gen 0 30)]
    (let [value (initial-value fsm)]
      (check-state! fsm value)
      (reduce #(step! fsm %1 %2) value signals)
      true)))

(defspec leaves->state-accepts-only-valid-states 300
  (prop/for-all [[fsm leaves] (gen/let [fsm    fsm-gen
                                        leaves (gen/set (gen/elements (tk/leaf-names fsm)))]
                                [fsm leaves])]
    (if-let [state (tk/leaves->state fsm leaves)]
      (and (= leaves (tk/state->leaves fsm state))
           (empty? (structure-errors fsm (set (tk/state->active fsm state)))))
      true)))
