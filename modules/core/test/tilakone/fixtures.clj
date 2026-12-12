(ns tilakone.fixtures
  "Example FSMs shared by the core validation tests and the schema module tests,
  so that they agree on what is valid."
  (:require [tilakone.core :as tk]))


(def guard? (fn [_fsm _value] true))
(def action! (fn [_fsm value] value))


(def document
  {:states  [{:name        :draft
              :desc        "Being written"
              :transitions [{:name    :submit
                             :on      :submit
                             :to      :submitted
                             :guards  [:has-title?]
                             :actions [:mark-submitted]}]}
             {:name        :submitted
              :enter       {:actions [:notify]}
              :transitions [{:on :approve, :to :approved}
                            {:on :reject, :to :draft}
                            {:on tk/_}]}
             {:name        :approved
              :transitions []}]
   :guard?  guard?
   :action! action!
   :state   :draft
   :value   {:title "Report"}})


(def valid
  "FSMs that are valid for core validation and for the schema modules."
  {"document"                   document
   "without guards and actions" {:states [{:name :a, :transitions [{:on :x, :to :b}]}
                                          {:name :b, :transitions [{:on :x, :to :a}]}]
                                 :state  :a}
   "without current state"      (dissoc document :state :value)
   "any values as state names"  {:states [{:name "green", :transitions [{:on "TIMER", :to "yellow"}]}
                                          {:name "yellow", :transitions [{:on "TIMER", :to "green"}]}]
                                 :state  "green"}
   "custom match?"              {:states [{:name :a, :transitions [{:on #{:x :y}}]}]
                                 :match? (fn [signal on] (contains? on signal))
                                 :state  :a}})


(def invalid
  "FSMs whose parts don't fit together, with the error types core validation
  reports. The schema modules reject them too."
  {"duplicate state"
   {:fsm   (update document :states conj {:name :draft, :transitions []})
    :types #{::tk/duplicate-state}}

   "unknown target state"
   {:fsm   (assoc-in document [:states 1 :transitions 0 :to] :published)
    :types #{::tk/unknown-target-state}}

   "unknown current state"
   {:fsm   (assoc document :state :deleted)
    :types #{::tk/unknown-state}}

   "guards without guard?"
   {:fsm   (dissoc document :guard?)
    :types #{::tk/missing-guard-fn}}

   "actions without action!"
   {:fsm   (dissoc document :action!)
    :types #{::tk/missing-action-fn}}

   "states not a vector"
   {:fsm   (assoc document :states {:draft {}})
    :types #{::tk/invalid-states}}

   "state without name"
   {:fsm   (update document :states conj {:transitions []})
    :types #{::tk/invalid-state}}

   "several errors"
   {:fsm   (-> document
               (dissoc :action!)
               (assoc :state :deleted))
    :types #{::tk/missing-action-fn ::tk/unknown-state}}})


(def invalid-shape
  "FSMs whose parts fit together, but whose data has the wrong shape. Only the
  schema modules reject these."
  {"transition without :on" (assoc-in document [:states 2 :transitions] [{:to :draft}])
   "transitions not a vector" (assoc-in document [:states 2 :transitions] {:on :x})
   "guard? not a function"    (assoc document :guard? :not-a-function)
   "desc not a string"        (assoc-in document [:states 0 :desc] 42)})
