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

; Non-serializable state:

(def count-ab-process
  {:states  count-ab
   :state   :start
   :action! (fn [{:keys [action]} value]
              (case action
                :inc-val (inc value)))
   :value   0})

; Check the shape (tilakone.schema) and that the parts fit together (tk/validate):

(tks/validate-fsm count-ab-process)
;=> {:states ...

(tk/validate (assoc-in count-ab-process [:states 1 :transitions 1 :to] :unknown))
;=> ({:type    :tilakone.core/unknown-target-state
;     :message "state [:found-a] has transition [on \\b] to unknown state [:unknown]"
;     ...})

; Try to send some signals:

(-> count-ab-process
    (tk/apply-signal \a))
;=> {:state :found-a
;    :value 0
;    ...

(-> count-ab-process
    (tk/apply-signal \a)
    (tk/apply-signal \b))
;=> {:state :start
;    :value 1
;    ...

(reduce tk/apply-signal
        count-ab-process
        "abaaabc")
;=> {:state :start
;    :value 2
;    ...

