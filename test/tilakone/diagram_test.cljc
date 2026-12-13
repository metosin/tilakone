(ns tilakone.diagram-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [tilakone.core :as tk]
            [tilakone.diagram :as d]
            [tilakone.dot :as dot]
            [tilakone.mermaid :as mermaid]
            [tilakone.plantuml :as plantuml]))

(def machine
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
  (testing "a parameterised guard or action"
    (is (= "has-role reviewer" (d/label [:has-role :reviewer]))))
  (testing "a set, e.g. an :on for a custom :match?, sorted"
    (is (= "eta-changed | note-added | photo-added" (d/label #{:note-added :photo-added :eta-changed}))))
  (is (= "{:type :notify}" (d/label {:type :notify}))))

(deftest model-test
  (is (= {:states      [{:id "s0", :name :draft, :label "draft", :details ["Being \"written\""], :current? false}
                        {:id "s1", :name :review, :label "review", :details ["enter / assign-reviewer"], :current? false}]
          :transitions [{:from "s0", :to "s1", :label "submit [has-title?] / notify"}
                        {:from "s0", :to "s0", :label "edit / save"}
                        {:from "s1", :to "s0", :label "*"}]}
         (d/model machine)))

  (testing "options"
    (is (= ["submit" "edit" "*"]
           (map :label (:transitions (d/model machine {:guards? false, :actions? false})))))
    (is (= [[] ["enter / assign-reviewer"]]
           (map :details (:states (d/model machine {:desc? false})))))
    (is (= [false true]
           (map :current? (:states (d/model machine {:value {:state :review}}))))
        ":value marks the current state")
    (is (= [false true]
           (map :current? (:states (d/model (assoc machine :state-path :status) {:value {:status :review}}))))
        "the machine's :state-path is used")
    (is (= "SUBMIT [HAS-TITLE?] / NOTIFY"
           (:label (first (:transitions (d/model machine {:label (comp str/upper-case d/label)}))))))))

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
         (dot/transform machine {:value {:state :review}}))))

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
         (plantuml/transform machine {:value {:state :review}}))))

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
         (mermaid/transform machine {:value {:state :review}})))
  (is (not (str/includes? (mermaid/transform machine) "classDef"))
      "no current state without :value"))

(def nested
  {:states [{:name        :draft
             :transitions [{:on :submit, :to :approval}]}
            {:name        :approval
             :enter       {:actions [:notify]}
             :initial     :pending
             :transitions [{:on :cancel, :to :draft}]
             :states      [{:name :approved}
                           {:name        :pending
                            :transitions [{:on :approve, :to :approved}]}]}]})

(deftest nested-model-test
  (is (= [{:id "s0", :name :draft, :label "draft", :details [], :current? false}
          {:id "s1", :name :approval, :label "approval", :details ["enter / notify"], :current? false, :initial "s3"}
          {:id "s2", :name :approved, :label "approved", :details [], :current? true, :parent "s1"}
          {:id "s3", :name :pending, :label "pending", :details [], :current? false, :parent "s1"}]
         (:states (d/model nested {:value {:state {:approval :approved}}})))))

(deftest nested-dot-test
  (is (= (lines "digraph {"
                "  compound=true"
                "  node [shape=\"box\", style=\"rounded,filled\", fillcolor=\"#ffffff\", fontname=\"sans-serif\"]"
                "  edge [fontname=\"sans-serif\", fontsize=\"10\"]"
                "  s0 [label=\"draft\"]"
                "  subgraph cluster_s1 {"
                "    graph [label=\"approval\\nenter / notify\", style=\"rounded\", fontname=\"sans-serif\"]"
                "    s2 [label=\"approved\"]"
                "    s3 [label=\"pending\"]"
                "  }"
                "  s0 -> s3 [label=\"submit\", lhead=\"cluster_s1\"]"
                "  s3 -> s0 [label=\"cancel\", ltail=\"cluster_s1\"]"
                "  s3 -> s2 [label=\"approve\"]"
                "}")
         (dot/transform nested))))

(deftest nested-plantuml-test
  (is (= (lines "@startuml"
                "state \"draft\" as s0"
                "state \"approval\" as s1 {"
                "  [*] --> s3"
                "  state \"approved\" as s2"
                "  state \"pending\" as s3"
                "}"
                "s1 : enter / notify"
                "s0 --> s1 : submit"
                "s1 --> s0 : cancel"
                "s3 --> s2 : approve"
                "@enduml")
         (plantuml/transform nested))))

(deftest nested-mermaid-test
  (is (= (lines "stateDiagram-v2"
                "  state \"draft\" as s0"
                "  state \"approval\" as s1"
                "  state s1 {"
                "    [*] --> s3"
                "    state \"approved\" as s2"
                "    state \"pending\" as s3"
                "  }"
                "  note right of s1"
                "    enter / notify"
                "  end note"
                "  s0 --> s1 : submit"
                "  s1 --> s0 : cancel"
                "  s3 --> s2 : approve")
         (mermaid/transform nested))))

(def with-regions
  {:states [{:name        :fulfillment
             :type        :parallel
             :transitions [{:on :cancel, :to :cancelled}]
             :states      [{:name   :payment
                            :states [{:name :unpaid, :transitions [{:on :pay, :to :paid, :guards [[:in :x]]}]}
                                     {:name :paid}]}
                           {:name   :shipping
                            :states [{:name :packing}]}]}
            {:name :cancelled}]})

(deftest parallel-model-test
  (is (= [{:id "s0", :name :fulfillment, :parallel? true, :current? false}
          {:id "s1", :name :payment, :initial "s2", :parent "s0", :current? false}
          {:id "s2", :name :unpaid, :parent "s1", :current? true}
          {:id "s3", :name :paid, :parent "s1", :current? false}
          {:id "s4", :name :shipping, :initial "s5", :parent "s0", :current? false}
          {:id "s5", :name :packing, :parent "s4", :current? true}
          {:id "s6", :name :cancelled, :current? false}]
         (map #(dissoc % :label :details)
              (:states (d/model with-regions {:value {:state {:fulfillment {:payment :unpaid, :shipping :packing}}}}))))))

(deftest parallel-mermaid-test
  (is (= (lines "stateDiagram-v2"
                "  state \"fulfillment\" as s0"
                "  state s0 {"
                "    state \"payment\" as s1"
                "    state s1 {"
                "      [*] --> s2"
                "      state \"unpaid\" as s2"
                "      state \"paid\" as s3"
                "    }"
                "    --"
                "    state \"shipping\" as s4"
                "    state s4 {"
                "      [*] --> s5"
                "      state \"packing\" as s5"
                "    }"
                "  }"
                "  state \"cancelled\" as s6"
                "  s0 --> s6 : cancel"
                "  s2 --> s3 : pay [in x]")
         (mermaid/transform with-regions))))

(deftest parallel-plantuml-test
  (is (= (lines "@startuml"
                "state \"fulfillment\" as s0 {"
                "  state \"payment\" as s1 {"
                "    [*] --> s2"
                "    state \"unpaid\" as s2"
                "    state \"paid\" as s3"
                "  }"
                "  --"
                "  state \"shipping\" as s4 {"
                "    [*] --> s5"
                "    state \"packing\" as s5"
                "  }"
                "}"
                "state \"cancelled\" as s6"
                "s0 --> s6 : cancel"
                "s2 --> s3 : pay [in x]"
                "@enduml")
         (plantuml/transform with-regions))))

(deftest parallel-dot-test
  (let [dot (dot/transform (assoc with-regions :initial :fulfillment))]
    (is (str/includes? dot "subgraph cluster_s1 {"))
    (is (str/includes? dot "style=\"rounded,dashed\""))
    (is (str/includes? dot "s2 -> s6 [label=\"cancel\", ltail=\"cluster_s0\"]"))
    (is (str/includes? dot "start -> s2 [lhead=\"cluster_s0\"]")
        "the start goes to the first state's initial innermost state")))

(deftest initial-test
  (testing "no start without the machine's :initial, so existing diagrams don't change"
    (is (nil? (:initial (d/model machine))))
    (is (not (str/includes? (mermaid/transform machine) "[*]"))))
  (testing "the start is the machine's :initial"
    (is (= "s1" (:initial (d/model (assoc machine :initial :review)))))
    (is (= "unknown:nope" (:initial (d/model (assoc machine :initial :nope)))))
    (is (str/includes? (mermaid/transform (assoc machine :initial :draft)) "\n  [*] --> s0\n"))
    (is (str/includes? (plantuml/transform (assoc machine :initial :draft)) "\n[*] --> s0\n"))
    (is (str/includes? (dot/transform (assoc machine :initial :draft)) "\n  start -> s0\n"))))

(deftest escaping-test
  (testing "colons are escaped in Mermaid, as a colon starts a label"
    (is (str/includes? (mermaid/transform {:states [{:name :a, :transitions [{:on "x:y", :to :a}]}]})
                       "s0 --> s0 : x#58;y"))))

(def eventless
  {:states [{:name        :submitted
             :transitions [{:on :check, :to :checking, :guards [:reviewer?]}]}
            {:name   :checking
             :always [{:to :approved, :guards [:small?], :actions [:approve]}
                      {:to :manual-review}]}
            {:name :approved}
            {:name :manual-review}]})

(deftest guards-option-test
  (is (= ["check [reviewer?]" "[small?] / approve" ""]
         (map :label (:transitions (d/model eventless)))))
  (is (= ["check" "/ approve" ""]
         (map :label (:transitions (d/model eventless {:guards? false})))))
  (testing ":guards? :eventless shows only the eventless transitions' guards"
    (is (= ["check" "[small?] / approve" ""]
           (map :label (:transitions (d/model eventless {:guards? :eventless})))))
    (is (= [[]] (distinct (map :details (:states (d/model {:states [{:name :a, :enter {:guards [:g]}}]}
                                                          {:guards? :eventless})))))
        "nor a state's :enter guards")))

(deftest no-states-test
  (is (= "stateDiagram-v2\n" (mermaid/transform {:states []}))))
