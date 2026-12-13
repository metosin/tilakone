(ns tilakone.fsms
  "FSMs for the benchmarks and the profiler."
  (:require [tilakone.core :as tk]))

(def flat
  "50 states in a ring."
  (tk/compile {:states (vec (for [i (range 50)]
                              {:name        (keyword (str "s" i))
                               :transitions [{:on :next, :to (keyword (str "s" (mod (inc i) 50)))}]}))}))

(def nested
  "A state with substates, moving between them."
  (tk/compile {:states [{:name        :outside
                         :transitions [{:on :in, :to :inside}]}
                        {:name        :inside
                         :transitions [{:on :out, :to :outside}]
                         :states      [{:name :a, :transitions [{:on :next, :to :b}]}
                                       {:name :b, :transitions [{:on :next, :to :a}]}]}]}))

(def parallel
  "Two regions that both take a transition on each signal."
  (tk/compile {:states [{:name   :p
                         :type   :parallel
                         :states [{:name   :ra
                                   :states [{:name :a1, :transitions [{:on :next, :to :a2}]}
                                            {:name :a2, :transitions [{:on :next, :to :a1}]}]}
                                  {:name   :rb
                                   :states [{:name :b1, :transitions [{:on :next, :to :b2}]}
                                            {:name :b2, :transitions [{:on :next, :to :b1}]}]}]}]}))

(defn cases
  "[name fsm value signal] for each benchmark that the FSM features allow."
  []
  (cond-> [["flat" flat {:state :s0} :next]]
    (resolve 'tilakone.core/active-states)
    (into [["nested" nested {:state {:inside :a}} :next]
           ["parallel" parallel {:state {:p {:ra :a1, :rb :b1}}} :next]])))
