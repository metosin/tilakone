(ns tilakone.actions-and-guards-test
  (:require [clojure.test :refer [deftest is]]
            [matcher-combinators.test]
            [tilakone.core :as tk :refer [_]]))


(def count-ab
  [{:name        :start
    :transitions [{:on      \a
                       :to      :found-a
                       :actions [[:action :start :found-a]]}
                      {:on      _
                       :actions [[:action :start :start]]}]
    :enter       {:actions [[:enter :start]]}
    :leave       {:actions [[:leave :start]]}
    :stay        {:actions [[:stay :start]]}}

   {:name        :found-a
    :transitions [{:on      \a
                       :actions [[:action :found-a :found-a]]}
                      {:on      \b
                       :actions [[:action :found-a :found-a :via-guard-1]]}
                      {:on      _
                       :to      :start
                       :actions [[:action :found-a :start :via-b-_]]}]
    :enter       {:actions [[:enter :found-a]]}
    :leave       {:actions [[:leave :found-a]]}
    :stay        {:actions [[:stay :found-a]]}}])


(def count-ab-process {:states  count-ab
                       :action! (fn [{:keys [signal action]} value]
                                  (update value :trace conj (into [signal] action)))})


(deftest actions-test
  (let [value {:state :start, :trace []}]
    (is (match? [[\x :action :start :start]
                 [\x :stay :start]
                 [\x :action :start :start]
                 [\x :stay :start]
                 [\a :leave :start]
                 [\a :action :start :found-a]
                 [\a :enter :found-a]
                 [\b :action :found-a :found-a :via-guard-1]
                 [\b :stay :found-a]
                 [\a :action :found-a :found-a]
                 [\a :stay :found-a]
                 [\b :action :found-a :found-a :via-guard-1]
                 [\b :stay :found-a]
                 [\b :action :found-a :found-a :via-guard-1]
                 [\b :stay :found-a]
                 [\a :action :found-a :found-a]
                 [\a :stay :found-a]
                 [\x :leave :found-a]
                 [\x :action :found-a :start :via-b-_]
                 [\x :enter :start]]
                (-> (reduce #(tk/apply-signal count-ab-process %1 %2) value "xxababbax")
                    :trace)))))
