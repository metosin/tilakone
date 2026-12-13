(ns example.simple
  (:require [tilakone.core :as tk :refer [_]]
            [tilakone.schema :as tks]))

; Serializable state description:

(def count-ab
  [{:name        :start
    :transitions [{:on \a, :to :found-a}
                  {:on _}]}
   {:name        :found-a
    :transitions [{:on \a}
                  {:on \b, :to :start, :actions [:inc-val]}
                  {:on _, :to :start}]}])

; The machine with the function to execute actions, not serializable:

(def count-ab-process
  {:states  count-ab
   :action! (fn [{:keys [action]} value]
              (case action
                :inc-val (update value :count inc)))})

; Check the shape (tilakone.schema) and that the parts fit together:

(tk/explain count-ab-process {:validation (tks/create)})
;=> nil

(tk/explain (assoc-in count-ab-process [:states 1 :transitions 1 :to] :unknown))
;=> ({:type    :tilakone.core/unknown-target-state
;     :message "state [:found-a] has transition [on \\b] to unknown state [:unknown]"
;     ...})

; Try to send some signals. The value is our own data, with the current state:

(tk/apply-signal count-ab-process {:state :start, :count 0} \a)
;=> {:state :found-a, :count 0}

(reduce #(tk/apply-signal count-ab-process %1 %2)
        {:state :start, :count 0}
        "abaaabc")
;=> {:state :start, :count 2}
