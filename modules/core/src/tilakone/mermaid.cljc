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
   (let [{:keys [states transitions]} (d/model fsm options)]
     (with-out-str
       (println "stateDiagram-v2")
       (doseq [{:keys [id label details]} states]
         (println (str "  state \"" (text label) "\" as " id))
         (doseq [detail details]
           (println (str "  " id " : " (text detail)))))
       (doseq [{:keys [from to label]} transitions]
         (println (str "  " from " --> " to " : " (text label))))
       (when-let [current (seq (filter :current? states))]
         (println "  classDef current stroke:#f0a030,stroke-width:4px")
         (doseq [{:keys [id]} current]
           (println (str "  class " id " current"))))))))
