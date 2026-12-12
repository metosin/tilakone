(ns tilakone.schema-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [schema.core :as s]
            [tilakone.core :as tk]
            [tilakone.fixtures :as f]
            [tilakone.schema :as tks])
  (:import (clojure.lang ExceptionInfo)))


(deftest validate-fsm-test
  (testing "valid FSMs"
    (doseq [[desc fsm] f/valid]
      (testing desc
        (is (= fsm (tks/validate-fsm fsm)))
        (is (nil? (s/check tks/FSM fsm))))))

  (testing "FSMs whose parts don't fit together pass the schema, then fail core validation"
    (doseq [[desc {:keys [fsm types]}] f/invalid
            ; These don't match the schema already:
            :when (not (#{"states not a vector" "state without name"} desc))]
      (testing desc
        (is (nil? (s/check tks/FSM fsm)))
        (is (thrown-match? ExceptionInfo
                           {:type   :tilakone.core/invalid-fsm
                            :errors (fn [errors] (= types (set (map :type errors))))}
                           (tks/validate-fsm fsm))))))

  (testing "FSMs with the wrong shape fail the schema"
    (doseq [[desc fsm] (merge f/invalid-shape
                              (-> f/invalid
                                  (select-keys ["states not a vector" "state without name"])
                                  (update-vals :fsm)))]
      (testing desc
        (is (thrown-match? ExceptionInfo
                           {:type          :tilakone.core/schema-error
                            :schema-errors some?}
                           (tks/validate-fsm fsm)))))))


(def strict
  "The document FSM's own data, described with fsm-schema."
  (tks/fsm-schema {:value  {:title s/Str}
                   :guard  (s/enum :has-title?)
                   :action (s/enum :mark-submitted :notify)
                   :state  (s/enum :draft :submitted :approved)
                   :signal (s/enum :submit :approve :reject)}))


(deftest fsm-schema-test
  (testing "the document matches its own schema; tilakone.core/_ is allowed as a signal"
    (is (= f/document (tks/validate-fsm f/document {:schema strict}))))

  (testing "the default schema accepts any data, the custom one checks it"
    (doseq [[desc fsm] [["unknown guard" (assoc-in f/document [:states 0 :transitions 0 :guards] [:has-tilte?])]
                        ["unknown action" (assoc-in f/document [:states 1 :enter :actions] [:notfy])]
                        ["wrong value" (assoc f/document :value {:title 42})]
                        ["unknown signal" (assoc-in f/document [:states 1 :transitions 0 :on] :aprove)]
                        ["unknown state name" (assoc f/document :state :drafted)]]]
      (testing desc
        (is (nil? (s/check tks/FSM fsm)))
        (is (some? (s/check strict fsm)))
        (is (thrown-match? ExceptionInfo
                           {:type :tilakone.core/schema-error}
                           (tks/validate-fsm fsm {:schema strict})))))))


(deftest validator-with-compile-test
  (testing "compile with the validator checks the shape, your own data and the structure"
    (is (tk/compile (dissoc f/document :guard? :action!)
                    {:guard? f/guard?, :action! f/action!, :validate (tks/validator strict)}))
    (is (thrown-match? ExceptionInfo
                       {:type :tilakone.core/schema-error}
                       (tk/compile (assoc-in f/document [:states 0 :transitions 0 :guards] [:has-tilte?])
                                   {:validate (tks/validator strict)})))
    (is (thrown-match? ExceptionInfo
                       {:type :tilakone.core/invalid-fsm}
                       (tk/compile (get-in f/invalid ["duplicate state" :fsm])
                                   {:validate (tks/validator)})))))
