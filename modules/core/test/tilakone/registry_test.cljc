(ns tilakone.registry-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [tilakone.core :as tk]
            [tilakone.registry :as registry])
  #?(:clj (:import (clojure.lang ExceptionInfo))))

(defn review
  "A review machine whose guards and actions have the given shape."
  [has-role notify]
  {:states [{:name        :draft
             :transitions [{:on :submit, :to :in-review, :actions [:mark-submitted]}]}
            {:name        :in-review
             :enter       {:actions [notify]}
             :transitions [{:on :approve, :to :approved, :guards [has-role]}]}
            {:name :approved}]})

(def registry
  {:guards  {:has-role {:fn (fn [{:keys [guard signal]} _]
                              (let [role (if (vector? guard) (second guard) (:role guard))]
                                (= role (:role signal))))}}
   :actions {:mark-submitted {:fn (fn [_ value] (assoc value :submitted? true))}
             :notify         {:fn (fn [{:keys [action]} value]
                                    (update value :notified conj
                                            (if (vector? action) (second action) (:to action))))}}})

(defn run [machine]
  (reduce (fn [value signal] (tk/apply-signal machine value signal {:match? #(= (:type %1) %2)}))
          {:state :draft}
          [{:type :submit} {:type :approve, :role :reviewer}]))

(deftest shapes-test
  (testing "guards and actions in any shape: the registry only needs their name"
    (doseq [[desc machine] {"tuples"             (review [:has-role :reviewer] [:notify :reviewer])
                            "maps"               (review {:type :has-role, :role :reviewer} {:type :notify, :to :reviewer})
                            "mixed"              (review [:has-role :reviewer] {:type :notify, :to :reviewer})}]
      (testing desc
        (is (= {:state :approved, :submitted? true, :notified [:reviewer]}
               (run (registry/compile machine registry))))
        (is (thrown-match? ExceptionInfo
                           {:type ::tk/rejected-by-guard}
                           (tk/apply-signal (registry/compile machine registry)
                                            {:state :in-review} {:type :approve, :role :author}
                                            {:match? #(= (:type %1) %2)})))))))

(deftest dispatch-test
  (testing "a custom dispatch, and one for actions only"
    (let [machine (review {:kind :has-role, :role :reviewer} [:notify :reviewer])]
      (is (= {:state :approved, :submitted? true, :notified [:reviewer]}
             (run (registry/compile machine (assoc registry :guard-dispatch :kind)))))
      (is (= {:state :approved, :submitted? true, :notified [:reviewer]}
             (run (registry/compile machine (assoc registry :dispatch :kind, :action-dispatch registry/default-dispatch))))))))

(deftest unknown-test
  (testing "guards and actions not in the registry are found when compiling"
    (let [machine (-> (review [:has-roel :reviewer] [:notify :reviewer])
                      (assoc-in [:states 0 :transitions 0 :actions] [:mark-sbumitted]))]
      (is (match? [{:type ::registry/unknown-guard, :state :in-review, :at [:transitions 0 :guards 0]}
                   {:type ::registry/unknown-action, :state :draft, :at [:transitions 0 :actions 0]}]
                  (registry/explain machine registry)))
      (is (thrown-match? ExceptionInfo
                         {:type ::tk/invalid-machine, :errors [{} {}]}
                         (registry/compile machine registry)))))

  (testing "guards and actions of substates are checked too"
    (is (match? [{:type ::registry/unknown-guard, :state :pending, :at [:transitions 0 :guards 0]}
                 {:type ::registry/unknown-action, :state :pending, :at [:enter :actions 0]}]
                (registry/explain {:states [{:name   :in-review
                                             :states [{:name        :pending
                                                       :enter       {:actions [:nope]}
                                                       :transitions [{:on :approve, :to :approved, :guards [:nope]}]}
                                                      {:name :approved}]}]}
                                  registry))))

  (testing "an entry without :fn, e.g. only a :desc, is reported too"
    (is (match? [{:type ::registry/missing-fn, :state :draft, :at [:transitions 0 :actions 0]}]
                (registry/explain (review [:has-role :reviewer] [:notify :reviewer])
                                  (assoc-in registry [:actions :mark-submitted] {:desc "Marks it submitted"})))))

  (testing "registry/validation reports them the same way in tk/explain, e.g. before saving a definition"
    (let [machine (review [:has-roel :reviewer] [:notify :reviewer])]
      (is (match? [{:type ::registry/unknown-guard, :state :in-review, :at [:transitions 0 :guards 0]}]
                  (tk/explain machine {:validation (registry/validation registry)})))
      (is (not (tk/validate machine {:validation (registry/validation registry)})))
      (is (tk/validate (review [:has-role :reviewer] [:notify :reviewer]) {:validation (registry/validation registry)}))))

  (testing "with another validation, its errors come first"
    (is (match? [{:type :other}]
                (tk/explain (review [:has-roel :reviewer] [:notify :reviewer])
                            {:validation (registry/validation registry (fn [_] [{:type :other, :message "other"}]))}))))

  (testing "a machine with the wrong shape doesn't throw: the shape is the schema's job"
    (is (nil? (registry/explain {:states [{:name :a, :transitions {:on :x}, :enter [:x]}]} registry))))

  (testing "and at runtime, e.g. with a machine not compiled with registry/compile"
    (is (thrown-match? ExceptionInfo
                       {:type ::registry/unknown-action, :action [:notfy :reviewer]}
                       (tk/apply-signal (review [:has-role :reviewer] [:notfy :reviewer])
                                        {:state :draft} :submit
                                        (registry/runtime-options registry))))))

(deftest runtime-options-test
  (testing "runtime-options has only the runtime options"
    (is (= #{:guard? :action! :match?}
           (set (keys (registry/runtime-options registry {:match? =}))))))

  (testing "(registry/runtime-options registry) in each call doesn't check a compiled machine again"
    (let [calls   (atom 0)
          options (fn [] (registry/runtime-options registry {:match? #(= (:type %1) %2)}))
          machine (registry/compile (review [:has-role :reviewer] [:notify :reviewer]) registry
                                    {:validation (fn [_] (swap! calls inc) nil)})]
      (is (= 1 @calls))
      (is (match? {:state :in-review, :submitted? true}
                  (tk/apply-signal machine {:state :draft} {:type :submit} (options))))
      (is (= [{:type :approve, :role :reviewer}]
             (tk/allowed-signals machine {:state :in-review}
                                 [{:type :approve, :role :reviewer} {:type :approve, :role :author}]
                                 (options))))
      (is (= 1 @calls))))

  (testing "registry/options is for compile: the runtime functions throw for its :validation"
    (is (thrown-match? ExceptionInfo
                       {:type ::tk/compile-only-option
                        :keys [:validation]}
                       (tk/apply-signal (review [:has-role :reviewer] [:notify :reviewer])
                                        {:state :draft} :submit
                                        (registry/options registry))))))
