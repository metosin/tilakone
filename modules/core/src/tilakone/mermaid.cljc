(ns tilakone.mermaid
  "FSMs as Mermaid state diagrams. GitHub and many other tools render Mermaid
  in Markdown, in a ```mermaid code block."
  (:require [clojure.string :as str]
            [tilakone.diagram :as d]))

(defn- text [s]
  ; Mermaid uses #...; for entity codes, and a new line ends a statement:
  (str/escape (str s) {\" "#quot;", \# "#35;", \; "#59;", \newline " "}))

(defn transform
  "Returns the FSM as a Mermaid state diagram (`stateDiagram-v2`). States are
  labelled with their name, and described with their `:desc` and `:enter`,
  `:stay` and `:leave` guards and actions. Transitions are labelled with their
  signal (`*` for `tilakone.core/_`), guards and actions. Options as in
  `tilakone.diagram/model`, e.g. `:value` to highlight the value's current
  state."
  ([fsm] (transform fsm nil))
  ([fsm options]
   (let [{:keys [states transitions] :as model} (d/model fsm options)]
     (with-out-str
       (println "stateDiagram-v2")
       ((fn print-states [indent parent-id]
          (doseq [{:keys [id label details initial]} (d/children model parent-id)]
            (println (str indent "state \"" (text label) "\" as " id))
            (if initial
              ; A state with substates is a composite state, which can't have
              ; a description, so its details are in a note:
              (do (println (str indent "state " id " {"))
                  (println (str indent "  [*] --> " initial))
                  (print-states (str indent "  ") id)
                  (println (str indent "}"))
                  (when (seq details)
                    (println (str indent "note right of " id))
                    (doseq [detail details]
                      (println (str indent "  " (text detail))))
                    (println (str indent "end note"))))
              (doseq [detail details]
                (println (str indent id " : " (text detail)))))))
        "  " nil)
       (doseq [{:keys [from to label]} transitions]
         (println (str "  " from " --> " to " : " (text label))))
       (when-let [current (seq (filter :current? states))]
         (println "  classDef current stroke:#f0a030,stroke-width:4px")
         (doseq [{:keys [id]} current]
           (println (str "  class " id " current"))))))))
