(ns tilakone.malli-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [tilakone.core :as tk]
            [tilakone.fixtures :as f]
            [tilakone.validation :as v]
            [tilakone.malli :as tkm])
  (:import (clojure.lang ExceptionInfo)))


(def shape-invalid-in-invalid
  "FSMs in f/invalid that don't match the schema already."
  #{"states not a vector" "state without name"})


(deftest create-test
  (let [validation (tkm/create)]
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
  (tkm/fsm-schema {:value  [:map [:title :string]]
                   :guard  [:enum :has-title?]
                   :action [:enum :mark-submitted :notify]
                   :state  [:enum :draft :submitted :approved]
                   :signal [:enum :submit :approve :reject]}))


(deftest fsm-schema-test
  (testing "the document matches its own schema; tilakone.core/_ is allowed as a signal"
    (is (nil? ((v/-explainer (tkm/create {:schema strict})) f/document)))
    (is (tk/validate f/document {:validation (tkm/create {:schema strict})})))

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
        (is (nil? ((v/-explainer (tkm/create)) fsm)))
        (is (match? [{:type          :tilakone.core/schema-error
                      :schema-errors (fn [errors] (some? (get-in errors path)))}]
                    (tk/explain fsm {:validation (tkm/create {:schema strict})})))))))


(deftest validation-with-compile-test
  (testing "compile with the validation checks the shape, your own data and the structure"
    (is (tk/compile (dissoc f/document :guard? :action!)
                    {:guard? f/guard?, :action! f/action!, :validation (tkm/create {:schema strict})}))
    (is (thrown-match? ExceptionInfo
                       {:type   :tilakone.core/invalid-fsm
                        :errors [{:type :tilakone.core/schema-error}]}
                       (tk/compile (assoc-in f/document [:states 0 :transitions 0 :guards] [:has-tilte?])
                                   {:validation (tkm/create {:schema strict})})))
    (is (thrown-match? ExceptionInfo
                       {:type   :tilakone.core/invalid-fsm
                        :errors [{:type :tilakone.core/duplicate-state}]}
                       (tk/compile (get-in f/invalid ["duplicate state" :fsm])
                                   {:validation (tkm/create)})))))


(deftest stored-schema-test
  (testing "the fsm-schema options are data, so they can be stored with the definition and given to create"
    (let [stored     (pr-str {:value  [:map [:title :string]]
                              :guard  [:enum :has-title?]
                              :action [:enum :mark-submitted :notify]})
          validation (tkm/create (edn/read-string stored))]
      (is (tk/validate f/document {:validation validation}))
      (is (match? [{:type          :tilakone.core/schema-error
                    :schema-errors {:states [{:transitions [{:guards [["should be :has-title?"]]}]}]}}]
                  (tk/explain (assoc-in f/document [:states 0 :transitions 0 :guards] [:has-tilte?])
                              {:validation validation})))))

  (testing "an invalid stored schema fails in create"
    (is (thrown? Exception (tkm/create {:value [:no-such-schema]})))))
