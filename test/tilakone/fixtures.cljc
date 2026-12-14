(ns tilakone.fixtures
  "Example machines shared by the core validation tests and the schema namespace tests,
  so that they agree on what is valid."
  (:require [tilakone.core :as tk]))

(def guard? (fn [_machine _value] true))
(def action! (fn [_machine value] value))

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
   :action! action!})

(def document-value
  "A value (the user's data) for the document machine, with its current state."
  {:state :draft
   :title "Report"})

(def valid
  "State machines that are valid for core validation and for the schema namespaces."
  {"document"                   document
   "without guards and actions"   {:states [{:name :a, :transitions [{:on :x, :to :b}]}
                                            {:name :b, :transitions [{:on :x, :to :a}]}]}
   "definition without functions" (dissoc document :guard? :action!)
   "own namespaced keys"          (-> document
                                      (assoc-in [:states 0 :ui/color] "grey")
                                      (assoc-in [:states 0 :transitions 0 :ui/button] "Submit")
                                      (assoc-in [:states 1 :enter :audit/log?] true)
                                      (assoc :my/version 3))
   "any values as state names"    {:states [{:name "green", :transitions [{:on "TIMER", :to "yellow"}]}
                                            {:name "yellow", :transitions [{:on "TIMER", :to "green"}]}]}
   "custom match?"                {:states [{:name :a, :transitions [{:on #{:x :y}}]}]
                                   :match? (fn [signal on] (contains? on signal))}
   "state in a path"              (assoc document :state-path [:workflow :state])
   "eventless transitions"        {:states [{:name :a, :always [{:to :b, :guards [:g], :actions [:x]} {:to :c}]}
                                            {:name :b, :always [{:to :b, :guards [:g]}]}
                                            {:name :c}]}
   "final states"                 {:states [{:name :a, :done [{:to :c, :guards [:g]}], :states [{:name :b, :type :final}]}
                                            {:name :c, :type :final}]}})

(def invalid
  "State machines whose parts don't fit together, with the error types core validation
  reports. The schema namespaces reject them too."
  {"duplicate state"
   {:machine (update document :states conj {:name :draft, :transitions []})
    :types   #{::tk/duplicate-state}}

   "unknown target state"
   {:machine (assoc-in document [:states 1 :transitions 0 :to] :published)
    :types   #{::tk/unknown-target-state}}

   "unknown target state of an eventless transition"
   {:machine (assoc-in document [:states 2 :always] [{:to :published}])
    :types   #{::tk/unknown-target-state}}

   "eventless transition to its own state without guards"
   {:machine (assoc-in document [:states 2 :always] [{:to :approved}])
    :types   #{::tk/eventless-loop}}

   "final state with transitions"
   {:machine (update-in document [:states 2] assoc :type :final, :transitions [{:on :reopen, :to :draft}])
    :types   #{::tk/invalid-final-state}}

   ":done on a state without substates"
   {:machine (assoc-in document [:states 2 :done] [{:to :draft}])
    :types   #{::tk/done-without-substates}}

   "instance data in the machine"
   {:machine (assoc document :state :draft, :value {:title "Report"})
    :types   #{::tk/instance-in-machine}}

   "states not a vector"
   {:machine (assoc document :states {:draft {}})
    :types   #{::tk/invalid-states}}

   "state without name"
   {:machine (update document :states conj {:transitions []})
    :types   #{::tk/invalid-state}}

   "misspelled transition key"
   {:machine (assoc-in document [:states 0 :transitions 0 :too] :submitted)
    :types   #{::tk/unknown-key}}

   "misspelled state key"
   {:machine (update-in document [:states 2] assoc :transitons [])
    :types   #{::tk/unknown-key}}

   "misspelled machine key"
   {:machine (assoc document :intial :draft)
    :types   #{::tk/unknown-key}}

   "transition without :on"
   {:machine (assoc-in document [:states 2 :transitions] [{:to :draft}])
    :types   #{::tk/missing-key}}

   "transitions not a vector"
   {:machine (assoc-in document [:states 2 :transitions] {:on :x})
    :types   #{::tk/invalid-shape}}

   "eventless guards not a vector"
   {:machine (assoc-in document [:states 2 :always] [{:to :draft, :guards :has-title?}])
    :types   #{::tk/invalid-shape}}

   ":enter not a map"
   {:machine (assoc-in document [:states 1 :enter] [:notify])
    :types   #{::tk/invalid-shape}}

   "several errors"
   {:machine (-> document
                 (update :states conj {:name :draft, :transitions []})
                 (assoc :state :draft))
    :types   #{::tk/duplicate-state ::tk/instance-in-machine}}})

(def invalid-shape
  "State machines whose parts fit together, but whose data has the wrong shape. Only the
  schema namespaces reject these."
  {"guard? not a function" (assoc document :guard? :not-a-function)
   "desc not a string"     (assoc-in document [:states 0 :desc] 42)})
