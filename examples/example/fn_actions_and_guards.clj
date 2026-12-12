(ns example.fn-actions-and-guards
  (:require [tilakone.core :as tk :refer [_]]))

; You do not have use pure data states, you can use functions as guards and actions easily:

(def count-ab
  [{:name        :start
    :transitions [{:on \a, :to :found-a}
                  {:on _}]}
   {:name        :found-a
    :transitions [{:on \a}
                  {:on \b, :to :start, :actions [#(update % :count inc)]}
                  {:on _, :to :start}]}])


(def count-ab-process
  (tk/compile {:states  count-ab
               :action! (fn [{:keys [action]} value] (action value))}))


(tk/apply-signal count-ab-process {:state :start, :count 0} \a)
;=> {:state :found-a, :count 0}


(as-> {:state :start, :count 0} v
  (tk/apply-signal count-ab-process v \a)
  (tk/apply-signal count-ab-process v \b))
;=> {:state :start, :count 1}


(reduce #(tk/apply-signal count-ab-process %1 %2)
        {:state :start, :count 0}
        "abaaabc")
;=> {:state :start, :count 2}
