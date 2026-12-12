(ns tilakone.plantuml
  "FSMs as PlantUML state diagrams, like `malli.plantuml`."
  (:require [clojure.string :as str]
            [tilakone.diagram :as d]))


(defn- text [s]
  ; PlantUML has no escape for double quotes in state names, and a new line
  ; ends a declaration:
  (str/escape (str s) {\" "'", \newline " "}))


(defn transform
  "Returns the FSM as a PlantUML state diagram (`@startuml` ... `@enduml`).
  States are labelled with their name, and described with their `:desc` and
  `:enter`, `:stay` and `:leave` guards and actions. Transitions are labelled
  with their signal (`*` for `tilakone.core/_`), guards and actions. Options as
  in `tilakone.diagram/model`, e.g. `:value` to highlight the value's current
  state."
  ([fsm] (transform fsm nil))
  ([fsm options]
   (let [{:keys [states transitions]} (d/model fsm options)]
     (with-out-str
       (println "@startuml")
       (doseq [{:keys [id label details current?]} states]
         (println (str "state \"" (text label) "\" as " id (when current? " #FFD966")))
         (doseq [detail details]
           (println (str id " : " (text detail)))))
       (doseq [{:keys [from to label]} transitions]
         (println (str from " --> " to " : " (text label))))
       (println "@enduml")))))
