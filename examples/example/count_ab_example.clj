(ns example.count-ab-example
  (:require [tilakone.core :as tk :refer [_]]))

; State definitions, pure data here:

(def count-ab-states
  [{:name        :start
    :transitions [{:on \a, :to :found-a}
                  {:on _}]}
   {:name        :found-a
    :transitions [{:on \a}
                  {:on \b, :to :start, :actions [:inc-val]}
                  {:on _, :to :start}]}])

; The machine has the states and a function to execute actions:

(def count-ab
  (tk/compile {:states  count-ab-states
               :action! (fn [{:keys [action]} value]
                          (case action
                            :inc-val (update value :count inc)))}))

; The value is our own data, with the current state:

(def start {:state :start, :count 0})

; Lets apply same inputs to our machine:

(->> ["abaaabc" "aaacb" "bbbcab"]
     (map (partial reduce #(tk/apply-signal count-ab %1 %2) start))
     (map :count))
;=> (2 0 1)
