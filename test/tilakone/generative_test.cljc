(ns tilakone.generative-test
  "Property-based tests: random statecharts, with substates, parallel states,
  eventless transitions and final states, driven by random signals. Checks that the machine stays in a valid state,
  that the :enter, :leave and :stay actions match how the active states change,
  in order, and that the queries agree with what applying the signal does.

  Last, compares the outcome, the new active states and every action, in
  order, with `tilakone.reference-model`, a naive interpreter written from the
  documented rules. The invariants alone would pass a transition to a state
  that is wrong but valid, e.g. entering the wrong substate."
  (:require [clojure.set :as set]
            [clojure.test.check.clojure-test :refer [defspec]]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [tilakone.core :as tk]
            [tilakone.reference-model :as r])
  #?(:clj (:import (clojure.lang ExceptionInfo))))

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

(defn- eventless-gen
  "An `:always` transition. One to its own state without guards would loop,
  which `tk/explain` rejects, so it gets a guard that never allows it."
  [names state-name]
  ; Mostly guarded, as unguarded ones mostly loop:
  (gen/let [to     (gen/elements names)
            guards (gen/frequency [[1 (gen/return [])]
                                   [6 (gen/vector (gen/tuple (gen/elements [:in :not-in]) (gen/elements names)) 1)]])]
    (if (and (= to state-name) (empty? guards))
      {:to to, :guards [[:not-in state-name]]}
      (cond-> {:to to}
        (seq guards) (assoc :guards guards)))))

(defn- extras-gen
  "What's added to each state: its transitions, maybe `:always` transitions,
  and maybe its `:initial`. A state without substates may be final instead,
  without transitions, and a state with substates may have `:done`
  transitions."
  [names state]
  (gen/let [final?      (if (seq (:states state))
                          (gen/return false)
                          (gen/frequency [[5 (gen/return false)] [1 (gen/return true)]]))
            transitions (gen/vector (transition-gen names) 0 2)
            always      (gen/frequency [[5 (gen/return [])]
                                        [1 (gen/vector (eventless-gen names (:name state)) 1 2)]])
            done        (if (seq (:states state))
                          (gen/frequency [[2 (gen/return [])]
                                          [1 (gen/vector (eventless-gen names (:name state)) 1 2)]])
                          (gen/return []))
            initial     (if (and (seq (:states state)) (not= :parallel (:type state)))
                          (gen/one-of [(gen/return nil) (gen/elements (map :name (:states state)))])
                          (gen/return nil))]
    (let [actions (fn [k ts] (vec (map-indexed (fn [i t] (assoc t :actions [[k (:name state) i]])) ts)))]
      (cond-> {:enter {:actions [[:enter (:name state)]]}
               :leave {:actions [[:leave (:name state)]]}
               :stay  {:actions [[:stay (:name state)]]}}
        final? (assoc :type :final)
        ; Each transition's own action tells which transition ran:
        (not final?) (assoc :transitions (actions :transition transitions))
        (and (not final?) (seq always)) (assoc :always (actions :always always))
        (seq done) (assoc :done (actions :done done))
        initial (assoc :initial initial)))))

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

(defn- all-states [states]
  (mapcat #(cons % (all-states (:states %))) states))

(def machine-gen
  (gen/bind (gen/vector (shape-gen 3) 1 4)
            (fn [shapes]
              (let [states (first (number shapes 0))
                    all    (all-states states)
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
  "The value in the machine's initial state, as the reference model enters it."
  [machine]
  (let [c (r/chart machine)]
    {:state (tk/leaves->state machine (set (remove #(r/compound? c %) (r/initial-active c))))
     :log   []}))

(defn- structure-errors
  "Checks the set of active states against the definition, with the reference
  model's view of the raw `:states`, not tilakone's: one top-level state is
  active, the parent of each active state is active, a parallel state has all
  its regions active, and another state with substates exactly one of them."
  [c active]
  (concat
   (when-not (= 1 (count (filter (set (:top c)) active)))
     [[:top-level active]])
   (for [state-name active
         :let [parent   (r/parent c state-name)
               children (set (r/children c state-name))
               n        (count (set/intersection children active))]
         error      [(when (and parent (not (contains? active parent)))
                       [:parent-not-active state-name])
                     (when (and (r/parallel? c state-name) (not= n (count children)))
                       [:region-not-active state-name])
                     (when (and (r/compound? c state-name) (not (r/parallel? c state-name)) (not= 1 n))
                       [:substates-active state-name n])]
         :when error]
     error)))

(defn- replay
  "Applies the `[:enter s]` and `[:leave s]` actions of the log to the active
  states, and returns the active states after, or throws. A state left must be
  active, and its substates left before it. A state entered must not be
  active, and its parent must be entered before it. `[:stay s]` must be for a
  state that's active, and, if the log is of one step (`one-step?`), that no
  transition of the signal leaves."
  [c active log one-step?]
  (let [left (if one-step?
               (set (keep (fn [[kind state-name]] (when (= :leave kind) state-name)) log))
               #{})]
    (reduce (fn [active [kind state-name :as entry]]
              (let [parent   (r/parent c state-name)
                    problem  (case kind
                               :leave (cond
                                        (not (contains? active state-name)) "left a state that wasn't active"
                                        (some #(= state-name (r/parent c %)) active) "left a state before its substates")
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

(defn- check-state! [machine c value]
  (let [state  (tk/current-state machine value)
        active (tk/active-states machine value)]
    (when-not active
      (fail! "not a valid state" {:state state}))
    (when-let [errors (seq (structure-errors c (set active)))]
      (fail! "active states don't fit the definition" {:state state, :errors errors}))
    (when-not (= active (tk/state->active machine state))
      (fail! "state->active disagrees with active-states" {:state state}))
    (let [leaves (tk/state->leaves machine state)]
      (when-not (= state (tk/leaves->state machine leaves))
        (fail! "leaves->state doesn't round-trip" {:state state, :leaves leaves})))
    (when-not (= (tk/done? machine value) (r/final? c (first active)))
      (fail! "done? disagrees with the top-level state being final" {:state state}))))

(declare step-ok!)

(defn- eventless-loop?
  "`true` if `f` throws `:tilakone.core/eventless-loop`."
  [f]
  (try
    (f)
    false
    (catch ExceptionInfo e
      (if (= ::tk/eventless-loop (:type (ex-data e)))
        true
        (throw e)))))

(defn- step!
  "Applies the signal to the value, checks what happened, and returns the new
  value."
  [machine c value signal]
  (let [before    (set (tk/active-states machine value))
        reference (r/step c before signal)]
    (if (= :loop (:outcome reference))
      (do (doseq [[query f] {:transition      #(tk/transition machine value signal)
                             :transfers-to    #(tk/transfers-to machine value signal)
                             :allowed-signals #(tk/allowed-signals machine value [signal])
                             :explain-signal  #(tk/explain-signal machine value signal)}]
            (when-not (eventless-loop? f)
              (fail! "the reference model loops, but tilakone doesn't throw :tilakone.core/eventless-loop"
                     {:state (tk/current-state machine value), :signal signal, :query query})))
          ; Later signals would mostly loop too, and a loop is slow to find:
          (reduced value))
      (step-ok! machine c value signal before reference))))

(defn- step-ok!
  "`step!` for a signal the reference model doesn't loop on."
  [machine c value signal before reference]
  (let [expected  (tk/transfers-to machine value signal)
        outcome   (try
                    (tk/transition machine value signal)
                    (catch ExceptionInfo e
                      (if (#{::tk/missing-transition ::tk/rejected-by-guard} (:type (ex-data e)))
                        e
                        (throw e))))
        allowed?  (seq (tk/allowed-signals machine value [signal]))
        explained (tk/explain-signal machine value signal)]
    (if (instance? ExceptionInfo outcome)
      (do (when-not (= (:type (ex-data outcome)) (:type explained))
            (fail! "explain-signal disagrees with transition about why the signal was not allowed"
                   {:signal signal, :error (:type (ex-data outcome)), :explain-signal explained}))
          (when (some? expected)
            (fail! "transfers-to returned a state, but the signal was not allowed"
                   {:state (tk/current-state machine value), :signal signal, :transfers-to expected}))
          (when allowed?
            (fail! "allowed-signals allowed a signal that was not allowed" {:signal signal}))
          (let [type (:type (ex-data outcome))]
            (when-not (= (:outcome reference) ({::tk/missing-transition :missing, ::tk/rejected-by-guard :rejected} type))
              (fail! "the reference model disagrees: the signal was not allowed"
                     {:state (tk/current-state machine value), :signal signal, :error type, :reference reference})))
          value)
      (let [{value' :value, to :to, steps :steps} outcome
            one-step? (= 1 (count steps))]
        (check-state! machine c value')
        (when-not (= to (tk/current-state machine value'))
          (fail! ":to is not the new state" {:to to, :state (tk/current-state machine value')}))
        (when-not (= expected to)
          (fail! "transfers-to disagrees with transition"
                 {:state (tk/current-state machine value), :signal signal, :transfers-to expected, :to to}))
        (when-not allowed?
          (fail! "allowed-signals rejected an allowed signal" {:signal signal}))
        (when (some? explained)
          (fail! "explain-signal explained an allowed signal" {:signal signal, :explain-signal explained}))
        (let [log      (filter #(#{:enter :leave :stay} (first %)) (:log value'))
              replayed (replay c before log one-step?)
              after    (set (tk/active-states machine value'))]
          (when-not (= replayed after)
            (fail! ":enter and :leave actions don't match the change in active states"
                   {:before before, :after after, :replayed replayed, :log (:log value')}))
          (when-not (or (not one-step?) (apply <= 0 (map {:leave 0, :stay 1, :enter 2} (map first log))))
            (fail! "actions ran out of order: all :leave, then :stay, then :enter" {:log (:log value')}))
          ; Last, as the checks above tell more about what went wrong:
          (when-not (= {:outcome :ok, :active after, :log (:log value'), :steps (count steps)} reference)
            (fail! "the reference model disagrees"
                   {:state     (tk/current-state machine value)
                    :signal    signal
                    :active    after
                    :log       (:log value')
                    :reference reference})))
        (assoc value' :log [])))))

;;
;; Properties:
;;

(defspec random-signals-keep-the-machine-consistent 300
  (prop/for-all [machine machine-gen
                 signals (gen/vector signal-gen 0 30)]
    (let [c     (r/chart machine)
          value (initial-value machine)]
      (check-state! machine c value)
      (reduce #(step! machine c %1 %2) value signals)
      true)))

(defspec start-enters-the-state 300
  (prop/for-all [[machine state-name] (gen/let [machine    machine-gen
                                                state-name (gen/elements (tk/state-names machine))]
                                        [machine state-name])]
    ; The first step enters the state, with its parents and substates, and
    ; runs their :enter actions in order; the eventless transitions after it
    ; may loop:
    (try
      (let [c                          (r/chart machine)
            {:keys [value steps]}      (tk/start-transition machine {:log []} state-name)
            entered                    (tk/state->active machine (:to (first steps)))]
        (and (contains? (set entered) state-name)
             (empty? (structure-errors c (set entered)))
             (or (not= state-name (first (:top c)))
                 (= (r/initial-active c) (set entered)))
             (= (map (fn [s] [:enter s]) entered)
                (take (count entered) (:log value)))))
      (catch ExceptionInfo e
        (= ::tk/eventless-loop (:type (ex-data e)))))))

(defspec leaves->state-accepts-only-valid-states 300
  (prop/for-all [[machine leaves] (gen/let [machine machine-gen
                                            leaves  (gen/set (gen/elements (tk/leaf-names machine)))]
                                    [machine leaves])]
    (if-let [state (tk/leaves->state machine leaves)]
      (and (= leaves (tk/state->leaves machine state))
           (empty? (structure-errors (r/chart machine) (set (tk/state->active machine state)))))
      true)))
