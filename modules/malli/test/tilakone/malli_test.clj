(ns tilakone.malli-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [malli.core :as m]
            [tilakone.core :as tk]
            [tilakone.fixtures :as f]
            [tilakone.malli :as tkm])
  (:import (clojure.lang ExceptionInfo)))


(deftest validate-fsm-test
  (testing "valid FSMs"
    (doseq [[desc fsm] f/valid]
      (testing desc
        (is (= fsm (tkm/validate-fsm fsm)))
        (is (m/validate tkm/FSM fsm)))))

  (testing "FSMs whose parts don't fit together pass the schema, then fail core validation"
    (doseq [[desc {:keys [fsm types]}] f/invalid
            ; These don't match the schema already:
            :when (not (#{"states not a vector" "state without name"} desc))]
      (testing desc
        (is (m/validate tkm/FSM fsm))
        (is (thrown-match? ExceptionInfo
                           {:type   :tilakone.core/invalid-fsm
                            :errors (fn [errors] (= types (set (map :type errors))))}
                           (tkm/validate-fsm fsm))))))

  (testing "FSMs with the wrong shape fail the schema"
    (doseq [[desc fsm] (merge f/invalid-shape
                              (-> f/invalid
                                  (select-keys ["states not a vector" "state without name"])
                                  (update-vals :fsm)))]
      (testing desc
        (is (thrown-match? ExceptionInfo
                           {:type          :tilakone.core/schema-error
                            :schema-errors some?}
                           (tkm/validate-fsm fsm)))))))


(def strict
  "The document FSM's own data, described with fsm-schema."
  (tkm/fsm-schema {:value  [:map [:title :string]]
                   :guard  [:enum :has-title?]
                   :action [:enum :mark-submitted :notify]
                   :state  [:enum :draft :submitted :approved]
                   :signal [:enum :submit :approve :reject]}))


(deftest fsm-schema-test
  (testing "the document matches its own schema; tilakone.core/_ is allowed as a signal"
    (is (= f/document (tkm/validate-fsm f/document {:schema strict}))))

  (testing "the default schema accepts any data, the custom one checks it"
    (doseq [[desc fsm path] [["unknown guard" (assoc-in f/document [:states 0 :transitions 0 :guards] [:has-tilte?])
                              [:states 0 :transitions 0 :guards 0]]
                             ["unknown action" (assoc-in f/document [:states 1 :enter :actions] [:notfy])
                              [:states 1 :enter :actions 0]]
                             ["wrong value" (assoc f/document :value {:title 42})
                              [:value :title]]
                             ["unknown signal" (assoc-in f/document [:states 1 :transitions 0 :on] :aprove)
                              [:states 1 :transitions 0 :on]]
                             ["unknown state name" (assoc f/document :state :drafted)
                              [:state]]]]
      (testing desc
        (is (m/validate tkm/FSM fsm))
        (is (thrown-match? ExceptionInfo
                           {:type          :tilakone.core/schema-error
                            :schema-errors (fn [errors] (some? (get-in errors path)))}
                           (tkm/validate-fsm fsm {:schema strict})))))))


(deftest validator-with-compile-test
  (testing "compile with the validator checks the shape, your own data and the structure"
    (is (tk/compile (dissoc f/document :guard? :action!)
                    {:guard? f/guard?, :action! f/action!, :validate (tkm/validator strict)}))
    (is (thrown-match? ExceptionInfo
                       {:type :tilakone.core/schema-error}
                       (tk/compile (assoc-in f/document [:states 0 :transitions 0 :guards] [:has-tilte?])
                                   {:validate (tkm/validator strict)})))
    (is (thrown-match? ExceptionInfo
                       {:type :tilakone.core/invalid-fsm}
                       (tk/compile (get-in f/invalid ["duplicate state" :fsm])
                                   {:validate (tkm/validator)})))))
