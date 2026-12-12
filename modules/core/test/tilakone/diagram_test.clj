(ns tilakone.diagram-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [tilakone.core :as tk]
            [tilakone.diagram :as d]
            [tilakone.dot :as dot]
            [tilakone.mermaid :as mermaid]
            [tilakone.plantuml :as plantuml]))


(def fsm
  {:states [{:name        :draft
             :desc        "Being \"written\""
             :transitions [{:on :submit, :to :review, :guards [:has-title?], :actions [:notify]}
                           {:on :edit, :actions [:save]}]}
            {:name        :review
             :enter       {:actions [:assign-reviewer]}
             :transitions [{:on tk/_, :to :draft}]}]})


(defn lines [& ls] (str (str/join \newline ls) \newline))


(deftest label-test
  (is (= "draft" (d/label :draft)))
  (is (= "my.ns/draft" (d/label :my.ns/draft)))
  (is (= "green" (d/label "green")))
  (is (= "*" (d/label tk/_)))
  (is (= "[:has-role :reviewer]" (d/label [:has-role :reviewer]))))


(deftest model-test
  (is (= {:states      [{:id "s0", :name :draft, :label "draft", :details ["Being \"written\""], :current? false}
                        {:id "s1", :name :review, :label "review", :details ["enter / assign-reviewer"], :current? false}]
          :transitions [{:from "s0", :to "s1", :label "submit [has-title?] / notify"}
                        {:from "s0", :to "s0", :label "edit / save"}
                        {:from "s1", :to "s0", :label "*"}]}
         (d/model fsm)))

  (testing "options"
    (is (= ["submit" "edit" "*"]
           (map :label (:transitions (d/model fsm {:guards? false, :actions? false})))))
    (is (= [[] ["enter / assign-reviewer"]]
           (map :details (:states (d/model fsm {:desc? false})))))
    (is (= [false true]
           (map :current? (:states (d/model fsm {:value {:state :review}}))))
        ":value marks the current state")
    (is (= [false true]
           (map :current? (:states (d/model (assoc fsm :state-path :status) {:value {:status :review}}))))
        "the FSM's :state-path is used")
    (is (= "SUBMIT [HAS-TITLE?] / NOTIFY"
           (:label (first (:transitions (d/model fsm {:label (comp str/upper-case d/label)}))))))))


(deftest dot-test
  (is (= (lines "digraph {"
                "  node [shape=\"box\", style=\"rounded,filled\", fillcolor=\"#ffffff\", fontname=\"sans-serif\"]"
                "  edge [fontname=\"sans-serif\", fontsize=\"10\"]"
                "  s0 [label=\"draft\\nBeing \\\"written\\\"\"]"
                "  s1 [label=\"review\\nenter / assign-reviewer\", fillcolor=\"#ffd966\"]"
                "  s0 -> s1 [label=\"submit [has-title?] / notify\"]"
                "  s0 -> s0 [label=\"edit / save\"]"
                "  s1 -> s0 [label=\"*\"]"
                "}")
         (dot/transform fsm {:value {:state :review}}))))


(deftest plantuml-test
  (is (= (lines "@startuml"
                "state \"draft\" as s0"
                "s0 : Being 'written'"
                "state \"review\" as s1 #FFD966"
                "s1 : enter / assign-reviewer"
                "s0 --> s1 : submit [has-title?] / notify"
                "s0 --> s0 : edit / save"
                "s1 --> s0 : *"
                "@enduml")
         (plantuml/transform fsm {:value {:state :review}}))))


(deftest mermaid-test
  (is (= (lines "stateDiagram-v2"
                "  state \"draft\" as s0"
                "  s0 : Being #quot;written#quot;"
                "  state \"review\" as s1"
                "  s1 : enter / assign-reviewer"
                "  s0 --> s1 : submit [has-title?] / notify"
                "  s0 --> s0 : edit / save"
                "  s1 --> s0 : *"
                "  classDef current stroke:#f0a030,stroke-width:4px"
                "  class s1 current")
         (mermaid/transform fsm {:value {:state :review}})))
  (is (not (str/includes? (mermaid/transform fsm) "classDef"))
      "no current state without :value"))
