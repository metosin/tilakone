(ns tilakone.compile-test
  (:require [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test]
            [tilakone.core :as tk :refer [_]]
            [tilakone.util :as u]
            [tilakone.validation :as v])
  #?(:clj (:import (clojure.lang ExceptionInfo))))

(def count-ab
  {:states  [{:name        :start
              :transitions [{:on \a, :to :found-a}
                            {:on _}]}
             {:name        :found-a
              :transitions [{:on \a}
                            {:on \b, :to :start, :actions [:inc-val]}
                            {:on _, :to :start}]}]
   :action! (fn [{:keys [action]} value]
              (case action
                :inc-val (update value :count inc)))})

(defn run [machine input]
  (reduce #(tk/apply-signal machine %1 %2) {:state :start, :count 0} input))

(deftest compile-test
  (let [compiled (tk/compile count-ab)]

    (testing "the compiled machine is the same map, with the compiled data in the metadata"
      (is (= count-ab compiled))
      (is (not (u/compiled? count-ab)))
      (is (u/compiled? compiled)))

    (testing "compiling a compiled machine returns it as is"
      (is (identical? compiled (tk/compile compiled))))

    (testing "compiled and uncompiled machines give the same results"
      (doseq [input ["abaaabc" "aaacb" "bbbcab"]]
        (is (= (run count-ab input)
               (run compiled input))))
      (is (= [2 0 1] (map (comp :count (partial run compiled)) ["abaaabc" "aaacb" "bbbcab"]))))

    (testing "adding options keeps the machine compiled"
      (is (u/compiled? (tk/compile compiled {:state-path :status}))))

    (testing "replacing :states makes the compiled data stale, and the new states are used"
      (let [new-states [{:name        :start
                         :transitions [{:on _, :to :other}]}
                        {:name :other}]
            machine    (assoc compiled :states new-states)]
        (is (not (u/compiled? machine)))
        (is (match? {:state :other} (tk/apply-signal machine {:state :start} \a)))))))

(deftest state-lookup-test
  (testing "with duplicate state names, the lookup finds the first one (tk/compile rejects them)"
    (let [machine {:states [{:name :a, :desc "first"}
                            {:name :a, :desc "second"}]}]
      (is (= "first" (:desc (u/state machine :a))))
      (is (= "first" (:desc (u/state (u/compile-machine machine) :a))))))

  (testing "unknown state"
    (is (nil? (u/state (tk/compile count-ab) :unknown)))))

(def definition
  {:states [{:name        :draft
             :transitions [{:on :submit, :to :submitted
                            :guards [:has-title?], :actions [:mark-submitted]}]}
            {:name :submitted}]})

(def guard? (fn [_ doc] (some? (:title doc))))
(def action! (fn [_ doc] (assoc doc :submitted? true)))

(deftest compile-options-test
  (testing "the functions are added to the machine"
    (let [machine (tk/compile definition {:guard? guard?, :action! action!})]
      (is (u/compiled? machine))
      (is (identical? guard? (:guard? machine)))
      (is (= {:state :submitted, :title "x", :submitted? true}
             (tk/apply-signal machine {:state :draft, :title "x"} :submit)))))

  (testing ":validation runs once, after the functions are added"
    (let [calls (atom [])]
      (tk/compile definition {:guard?     guard?
                              :validation (fn [machine] (swap! calls conj (contains? machine :guard?)) nil)})
      (is (= [true] @calls))))

  (testing "errors from :validation make compile throw invalid-machine"
    (is (thrown-match? ExceptionInfo
                       {:type   ::tk/invalid-machine
                        :errors [{:type :my/invalid}]}
                       (tk/compile definition
                                   {:validation (constantly [{:type :my/invalid, :message "no"}])}))))

  (testing "an already compiled machine is not validated again, only the functions are added"
    (let [calls      (atom 0)
          validation (fn [_] (swap! calls inc) nil)
          machine    (tk/compile definition {:validation validation})
          result     (tk/compile machine {:guard? guard?})]
      (is (= 1 @calls))
      (is (identical? guard? (:guard? result)))
      (is (u/compiled? result))
      (tk/compile result {:guard? guard?, :validation validation})
      (is (= 1 @calls) "the same validation")))

  (testing "another :validation for a compiled machine: it's checked and compiled again"
    (let [calls   (atom 0)
          machine (tk/compile definition)
          result  (tk/compile machine {:validation (fn [_] (swap! calls inc) nil)})]
      (is (= 1 @calls))
      (is (u/compiled? result))))

  (testing "changing how the state is read compiles it again, with the validation it was compiled with"
    (let [calls      (atom 0)
          validation (fn [_] (swap! calls inc) nil)
          machine    (tk/compile definition {:validation validation})
          result     (tk/compile machine {:state-path :status})]
      (is (= 2 @calls))
      (is (identical? validation (:validation result)))))

  (testing ":validation is in the machine, so a machine that loses its metadata keeps its checks"
    (let [validation (fn [_] nil)
          machine    (tk/compile definition {:validation validation})]
      (is (identical? validation (:validation machine)))
      (doseq [m [(into {} machine) (merge {:my/extra 1} machine) (with-meta machine nil)]]
        (is (not (u/compiled? m)))
        (is (identical? validation (:validation (tk/compile m)))))))

  (testing "equal machines behave the same: the :validation is part of the map"
    (let [validation (fn [_] nil)]
      (is (not= definition (tk/compile definition {:validation validation})))
      (is (= (tk/compile definition {:validation validation})
             (assoc definition :validation validation))))))

;; The runtime functions that take options:
(def runtime-fns
  {"apply-signal"    (fn [machine value options] (tk/apply-signal machine value :submit options))
   "transition"      (fn [machine value options] (tk/transition machine value :submit options))
   "apply-guards"    (fn [machine value options] (tk/apply-guards machine value :submit options))
   "transfers-to"    (fn [machine value options] (tk/transfers-to machine value :submit options))
   "allowed-signals" (fn [machine value options] (tk/allowed-signals machine value [:submit] options))
   "explain-signal"  (fn [machine value options] (tk/explain-signal machine value :submit options))})

(deftest options-argument-test
  (let [options {:guard? guard?, :action! action!}
        value   {:state :draft, :title "x"}]

    (testing "apply-signal, apply-guards and transfers-to take the runtime options"
      (is (match? {:state :submitted, :submitted? true}
                  (tk/apply-signal definition value :submit options)))
      (is (match? [{:transition {:to :submitted}, :guard-results [{:guard :has-title?, :allow? true}]}]
                  (tk/apply-guards definition value :submit options)))
      (is (= :submitted (tk/transfers-to definition value :submit options))))

    (testing "the runtime options are added over the machine's"
      (let [machine (tk/compile definition {:guard? (constantly false), :action! action!})]
        (is (nil? (tk/transfers-to machine value :submit)))
        (is (= :submitted (tk/transfers-to machine value :submit options)))))))

(deftest checked-keys-make-the-compiled-data-stale-test
  (testing "changing a key the checks depend on compiles the machine again, so it's checked again"
    (let [calls      (atom 0)
          validation (fn [_] (swap! calls inc) nil)
          machine    (tk/compile definition {:validation validation})]
      (doseq [[k x] {:guard-schema  [:enum :has-title?]
                     :action-schema [:enum :mark-submitted]
                     :signal-schema :keyword
                     :value-schema  [:map]
                     :initial       :submitted}]
        (reset! calls 0)
        (let [changed (assoc machine k x)]
          (is (not (u/compiled? changed)) (str k))
          (tk/compile changed)
          (is (= 1 @calls) (str k))))))

  (testing "an invalid :initial added to a compiled machine is reported"
    (is (thrown-match? ExceptionInfo
                       {:type   ::tk/invalid-machine
                        :errors [{:type ::tk/unknown-initial-state}]}
                       (tk/compile (assoc (tk/compile definition) :initial :unknown))))))

(deftest option-keys-test
  (testing "the runtime options don't change what the machine is compiled from"
    (is (not-any? (set @#'u/source-keys) v/runtime-option-keys)))
  (testing "every option is either a runtime or a compile-only one"
    (is (= (set (conj v/option-keys :validation))
           (into (set v/runtime-option-keys) v/compile-only-keys)))))

(deftest compile-only-options-test
  (let [value   {:state :draft, :title "x"}
        machine (tk/compile definition {:guard? guard?, :action! action!})]

    (doseq [[fn-name f] runtime-fns
            [k x]       {:validation (fn [_] nil)
                         :state-path :status
                         :get-state  (fn [_ value] (:state value))
                         :set-state  (fn [_ value state] (assoc value :state state))}
            machine     [machine definition]]
      (testing (str fn-name " throws for " k ", compiled or not")
        (is (thrown-match? ExceptionInfo
                           {:type ::tk/compile-only-option
                            :keys [k]}
                           (f machine value {k x})))))

    (testing "with all the keys given"
      (is (thrown-match? ExceptionInfo
                         {:type ::tk/compile-only-option
                          :keys [:validation :state-path]}
                         (tk/apply-signal machine value :submit {:guard? guard?, :validation (fn [_] nil), :state-path :status}))))

    (testing "a nil value isn't given"
      (doseq [[fn-name f] runtime-fns]
        (is (= (f machine value nil)
               (f machine value {:validation nil, :state-path nil, :get-state nil, :set-state nil}))
            fn-name)))

    (testing "nor is it given to compile: {:state-path nil} keeps the default"
      (is (match? {:state :submitted}
                  (tk/apply-signal (tk/compile machine {:state-path nil}) value :submit))))

    (testing "the state options in the machine work without compiling it"
      (is (match? {:status :submitted}
                  (tk/apply-signal (assoc definition :guard? guard?, :action! action!, :state-path :status)
                                   {:status :draft, :title "x"} :submit))))))

(deftest runtime-options-dont-recompile-test
  (let [calls      (atom 0)
        validation (fn [_] (swap! calls inc) nil)
        machine    (tk/compile definition {:validation validation})
        ; New functions on each call, e.g. closures over the request:
        options    (fn [] {:guard?  (fn [ctx value] (guard? ctx value))
                           :action! (fn [ctx value] (action! ctx value))})
        value      {:state :draft, :title "x"}]

    (testing "the runtime functions don't check or compile a compiled machine again"
      (reset! calls 0)
      (is (match? {:state :submitted, :submitted? true} (tk/apply-signal machine value :submit (options))))
      (is (match? {:to :submitted} (tk/transition machine value :submit (options))))
      (is (match? [{:transition {:to :submitted}, :guard-results [{:allow? true}]}] (tk/apply-guards machine value :submit (options))))
      (is (= :submitted (tk/transfers-to machine value :submit (options))))
      (is (= [:submit] (tk/allowed-signals machine value [:submit :other] (options))))
      (is (= 0 @calls)))

    (testing "the machine keeps the validation it was compiled with, and the options are added"
      (let [prepared (#'tk/prepare machine (options))]
        (is (u/compiled? prepared))
        (is (identical? validation (:validation prepared)))
        (is (fn? (:guard? prepared)))))

    (testing "a variant built from a compiled machine is compiled again with its validation"
      (reset! calls 0)
      (let [variant (tk/assoc-state machine {:name :archived})]
        (is (not (u/compiled? variant)))
        (is (match? {:state :submitted} (tk/apply-signal variant value :submit (options))))
        (is (= 1 @calls))))))
