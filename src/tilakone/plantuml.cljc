(ns tilakone.plantuml
  "State machines as PlantUML state diagrams, like `malli.plantuml`."
  (:require [clojure.string :as str]
            [tilakone.diagram :as d]))

(defn- text [s]
  ; PlantUML has no escape for double quotes in state names, and a new line
  ; ends a declaration:
  (str/escape (str s) {\" "'", \newline " "}))

(defn transform
  "Returns the machine as a PlantUML state diagram (`@startuml` ... `@enduml`).
  States are labelled with their name, and described with their `:desc` and
  `:enter`, `:stay` and `:leave` guards and actions. Transitions are labelled
  with their signal (`*` for `tilakone.core/_`), guards and actions. A final
  state (`:type :final`) has a transition to `[*]`.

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
   (let [{:keys [transitions] :as model} (d/model machine options)]
     (with-out-str
       (println "@startuml")
       (letfn [(print-state [indent {:keys [id label details current? initial parallel? final?]}]
                 (println (str indent "state \"" (text label) "\" as " id (when current? " #FFD966")
                               ; A state with substates is a composite state:
                               (when (or initial parallel?) " {")))
                 (when (or initial parallel?)
                   (if parallel?
                     ; Its regions, separated by --:
                     (doseq [[i region] (map-indexed vector (d/children model id))]
                       (when (pos? i) (println (str indent "  --")))
                       (print-state (str indent "  ") region))
                     (do (println (str indent "  [*] --> " initial))
                         (doseq [child (d/children model id)]
                           (print-state (str indent "  ") child))))
                   (println (str indent "}")))
                 ; After a composite state's block, not in it:
                 (doseq [detail details]
                   (println (str indent id " : " (text detail))))
                 (when final?
                   (println (str indent id " --> [*]"))))]
         (doseq [state (d/children model nil)]
           (print-state "" state)))
       (when-let [initial (:initial model)]
         (println (str "[*] --> " initial)))
       (doseq [{:keys [from to label]} transitions]
         (println (str from " --> " to (when-not (str/blank? label) (str " : " (text label))))))
       (println "@enduml")))))
