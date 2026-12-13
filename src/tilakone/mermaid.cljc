(ns tilakone.mermaid
  "State machines as Mermaid state diagrams. GitHub and many other tools render
  Mermaid in Markdown, in a ```mermaid code block."
  (:require [clojure.string :as str]
            [tilakone.diagram :as d]))

(defn- text [s]
  ; Mermaid uses #...; for entity codes, a colon starts a label, and a new
  ; line ends a statement:
  (str/escape (str s) {\" "#quot;", \# "#35;", \; "#59;", \: "#58;", \newline " "}))

(defn transform
  "Returns the machine as a Mermaid state diagram (`stateDiagram-v2`). States
  are labelled with their name, and described with their `:desc` and `:enter`,
  `:stay` and `:leave` guards and actions. Transitions are labelled with their
  signal (`*` for `tilakone.core/_`), guards and actions. A final state
  (`:type :final`) has a transition to `[*]`.

  Options, as in `tilakone.diagram/model`:

  - `:initial`: the state the values start in, drawn as a transition
    from `[*]`.
  - `:value`: the current value, whose current state is highlighted.
  - `:guards?`, `:actions?`: show guards and actions, default `true`.
    `:guards? :eventless` shows only the guards of `:always` and `:done`
    transitions.
  - `:desc?`: show the states' `:desc`, default `true`.
  - `:label`: a function that returns the text for a state name, signal, guard
    or action, default `tilakone.diagram/label`."
  ([machine] (transform machine nil))
  ([machine options]
   (let [{:keys [states transitions] :as model} (d/model machine options)]
     (with-out-str
       (println "stateDiagram-v2")
       (letfn [(print-state [indent {:keys [id label details initial parallel? final?]}]
                 (println (str indent "state \"" (text label) "\" as " id))
                 (when final?
                   (println (str indent id " --> [*]")))
                 (if (or initial parallel?)
                   ; A state with substates is a composite state, which can't
                   ; have a description, so its details are in a note:
                   (do (println (str indent "state " id " {"))
                       (if parallel?
                         ; Its regions, separated by --:
                         (doseq [[i region] (map-indexed vector (d/children model id))]
                           (when (pos? i) (println (str indent "  --")))
                           (print-state (str indent "  ") region))
                         (do (println (str indent "  [*] --> " initial))
                             (doseq [child (d/children model id)]
                               (print-state (str indent "  ") child))))
                       (println (str indent "}"))
                       (when (seq details)
                         (println (str indent "note right of " id))
                         (doseq [detail details]
                           (println (str indent "  " (text detail))))
                         (println (str indent "end note"))))
                   (doseq [detail details]
                     (println (str indent id " : " (text detail))))))]
         (doseq [state (d/children model nil)]
           (print-state "  " state)))
       (when-let [initial (:initial model)]
         (println (str "  [*] --> " initial)))
       (doseq [{:keys [from to label]} transitions]
         (println (str "  " from " --> " to (when-not (str/blank? label) (str " : " (text label))))))
       (when-let [current (seq (filter :current? states))]
         (println "  classDef current stroke:#f0a030,stroke-width:4px")
         (doseq [{:keys [id]} current]
           (println (str "  class " id " current"))))))))
