(ns tilakone.schema-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [schema.core :as s]
            [tilakone.core :as tk]
            [tilakone.fixtures :as f]
            [tilakone.validation :as v]
            [tilakone.schema :as tks])
  (:import (clojure.lang ExceptionInfo)))


(def shape-invalid-in-invalid
  "FSMs in f/invalid that don't match the schema already."
  #{"states not a vector" "state without name"})


(deftest create-test
  (let [validation (tks/create)]
    (testing "valid FSMs"
      (doseq [[desc fsm] f/valid]
        (testing desc
          (is (nil? ((v/-explainer validation) fsm)))
          (is (nil? (tk/explain fsm {:validation validation}))))))

    (testing "FSMs whose parts don't fit together match the schema; tk/explain then reports the core errors"
      (doseq [[desc {:keys [fsm types]}] f/invalid
              :when (not (shape-invalid-in-invalid desc))]
        (testing desc
          (is (nil? ((v/-explainer validation) fsm)))
          (is (= types (set (map :type (tk/explain fsm {:validation validation}))))))))

    (testing "FSMs with the wrong shape: only the schema error is reported"
      (doseq [[desc fsm] (merge f/invalid-shape
                                (-> f/invalid
                                    (select-keys shape-invalid-in-invalid)
                                    (update-vals :fsm)))]
        (testing desc
          (is (match? [{:type          :tilakone.core/schema-error
                        :message       "FSM does not match schema"
                        :schema-errors some?}]
                      (tk/explain fsm {:validation validation}))))))))


(def strict
  "The document FSM's own data, described with fsm-schema."
  (tks/fsm-schema {:value  {:title s/Str}
                   :guard  (s/enum :has-title?)
                   :action (s/enum :mark-submitted :notify)
                   :state  (s/enum :draft :submitted :approved)
                   :signal (s/enum :submit :approve :reject)}))


(deftest fsm-schema-test
  (testing "the document matches its own schema; tilakone.core/_ is allowed as a signal"
    (is (nil? ((v/-explainer (tks/create {:schema strict})) f/document)))
    (is (tk/validate f/document {:validation (tks/create {:schema strict})})))

  (testing "the default schema accepts any data, the custom one checks it"
    (doseq [[desc fsm _path] [["unknown guard" (assoc-in f/document [:states 0 :transitions 0 :guards] [:has-tilte?])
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
        (is (nil? ((v/-explainer (tks/create)) fsm)))
        (is (match? [{:type          :tilakone.core/schema-error
                      :schema-errors some?}]
                    (tk/explain fsm {:validation (tks/create {:schema strict})})))))))


(deftest validation-with-compile-test
  (testing "compile with the validation checks the shape, your own data and the structure"
    (is (tk/compile (dissoc f/document :guard? :action!)
                    {:guard? f/guard?, :action! f/action!, :validation (tks/create {:schema strict})}))
    (is (thrown-match? ExceptionInfo
                       {:type   :tilakone.core/invalid-fsm
                        :errors [{:type :tilakone.core/schema-error}]}
                       (tk/compile (assoc-in f/document [:states 0 :transitions 0 :guards] [:has-tilte?])
                                   {:validation (tks/create {:schema strict})})))
    (is (thrown-match? ExceptionInfo
                       {:type   :tilakone.core/invalid-fsm
                        :errors [{:type :tilakone.core/duplicate-state}]}
                       (tk/compile (get-in f/invalid ["duplicate state" :fsm])
                                   {:validation (tks/create)})))))


(deftest create-with-fsm-schema-options-test
  (let [validation (tks/create {:guard (s/enum :has-title?)})]
    (is (tk/validate f/document {:validation validation}))
    (is (not (tk/validate (assoc-in f/document [:states 0 :transitions 0 :guards] [:has-tilte?])
                          {:validation validation})))))
