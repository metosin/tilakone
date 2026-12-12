(ns tilakone.schema-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [tilakone.core :as tk :refer [_]]
            [tilakone.schema :as s])
  (:import (clojure.lang ExceptionInfo)))


;;
;; Tests:
;;


(def unknown-target-states
  [{:name        :start
    :transitions [{:to :found-a
                       :on \a}]}
   {:name        :found-a
    :transitions [{:to :found-x}]}])


(deftest validate-states-test
  (testing "valid states data"
    (is (s/validate-states [{:name        :a
                             :enter       {:guards [:->a], :actions [:->a]}
                             :stay        {:guards [:a], :actions [:a]}
                             :leave       {:guards [:a->], :actions [:a->]}
                             :transitions [{:on \a, :to :a, :guards [:a->a], :actions [:a->a]}
                                               {:on \b, :to :b, :guards [:a->b], :actions [:a->b]}
                                               {:on _,, :to :c, :guards [:a->c], :actions [:a->c]}]}

                            {:name        :b
                             :enter       {:guards [:->b], :actions [:->b]}
                             :stay        {:guards [:b], :actions [:b]}
                             :leave       {:guards [:b->], :actions [:b->]}
                             :transitions [{:on \a, :to :a, :guards [:b->a], :actions [:b->a]}
                                               {:on \b, :to :b, :guards [:b->b], :actions [:b->b]}]}

                            {:name  :c
                             :enter {:guards [:->c], :actions [:->c]}}])))

  (testing "unknown target states"
    (is (thrown-with-msg? ExceptionInfo
                          #"^unknown target states: state \[:found-a\] has transition \[anonymous\] to unknown state \[:found-x\]$"
                          (s/validate-states unknown-target-states)))
    (is (thrown-match? ExceptionInfo
                       {:type   :tilakone.core/unknown-target-states
                        :errors [{:state      {:name :found-a}
                                  :transition {:to :found-x}}]}
                       (s/validate-states unknown-target-states)))))
