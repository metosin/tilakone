(ns tilakone.machines
  "State machines for the benchmarks and the profiler."
  (:require [tilakone.core :as tk]
            [tilakone.malli :as tkm]))

(defn ring
  "n states in a ring, each with a transition on :next to the next one, with
  the guards."
  [n guards]
  {:states (vec (for [i (range n)]
                  {:name        (keyword (str "s" i))
                   :transitions [(cond-> {:on :next, :to (keyword (str "s" (mod (inc i) n)))}
                                   (seq guards) (assoc :guards guards))]}))})

(def flat-definition
  "50 states in a ring, uncompiled."
  (ring 50 nil))

(def flat
  "50 states in a ring."
  (tk/compile flat-definition))

(defn guard? [{:keys [guard]} value]
  (case guard
    :open? (not (:closed? value))
    :has-user? (some? (:user value))))

(def guarded
  "50 states in a ring, with two guards on each transition."
  (tk/compile (ring 50 [:open? :has-user?]) {:guard? guard?}))

(def large-options
  "Options for `large`: checked with Malli."
  {:guard? guard?, :validation (tkm/create)})

(def large-definition
  "200 states in a ring, with guards, uncompiled."
  (ring 200 [:open?]))

(def large
  "200 states in a ring, with guards, compiled with Malli validation."
  (tk/compile large-definition large-options))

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
  "[name f] for each benchmark that the machine features allow, f a function of
  no arguments that runs it once."
  []
  (let [guarded-value {:state :s0, :user "ann"}]
    (cond-> [["flat" #(tk/apply-signal flat {:state :s0} :next)]
             ["flat, uncompiled" #(tk/apply-signal flat-definition {:state :s0} :next)]
             ["flat, new runtime options in each call"
              #(tk/apply-signal flat {:state :s0} :next {:guard? (fn [machine value] (guard? machine value))})]
             ["guarded" #(tk/apply-signal guarded guarded-value :next)]
             ["200 states, Malli validation" #(tk/apply-signal large {:state :s0} :next)]
             ["200 states, Malli validation, compiled in each call"
              #(tk/apply-signal (tk/compile large-definition large-options) {:state :s0} :next)]
             ["200 states, Malli validation, new runtime options in each call"
              #(tk/apply-signal large {:state :s0} :next {:guard? (fn [machine value] (guard? machine value))})]]
      (resolve 'tilakone.core/allowed-signals)
      (conj ["allowed-signals, guarded"
             #((resolve 'tilakone.core/allowed-signals) guarded guarded-value [:next :back :other])])
      (resolve 'tilakone.core/active-states)
      (into [["nested" #(tk/apply-signal nested {:state {:inside :a}} :next)]
             ["parallel" #(tk/apply-signal parallel {:state {:p {:ra :a1, :rb :b1}}} :next)]]))))
