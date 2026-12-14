(ns tilakone.actions-and-guards-test
  (:require [clojure.test :refer [deftest is testing]]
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

(deftest callback-context-test
  (let [seen    (atom [])
        machine {:states  [{:name :a, :transitions [{:on :go, :to :b, :guards [:g], :actions [:x]}]}
                           {:name :b}]
                 ; The machine's own keys, also ones named like the context's:
                 :source  :db-v3
                 :signal  :not-a-signal
                 :guard?  (fn [ctx _] (swap! seen conj ctx) true)
                 :action! (fn [ctx value] (swap! seen conj ctx) value)}]
    (tk/apply-signal machine {:state :a} :go)
    (testing "the context has the call's keys, and the machine under :machine"
      (is (match? [{:guard :g, :signal :go, :source :a, :state :a, :to-state :b, :transition {:on :go}
                    :machine {:source :db-v3, :signal :not-a-signal}}
                   {:action :x, :signal :go, :source :a
                    :machine {:source :db-v3, :signal :not-a-signal}}]
                  @seen)))
    (testing "the machine in the context is the definition, without the internal keys"
      (is (every? #(not-any? (set (keys (:machine %))) [:value :state :active :dry-run?]) @seen)))))
