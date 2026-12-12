(ns tilakone.dot
  "FSMs as Graphviz DOT diagrams, like `malli.dot`. Render the result with
  Graphviz, e.g. `dot -Tsvg`."
  (:require [clojure.string :as str]
            [tilakone.diagram :as d]))


(defn- quoted [s]
  (str "\"" (str/escape (str s) {\" "\\\"", \\ "\\\\", \newline "\\n"}) "\""))


(defn- attrs [m]
  (str "[" (str/join ", " (for [[k v] m] (str (name k) "=" (quoted v)))) "]"))


(defn transform
  "Returns the FSM as a Graphviz DOT string. States are nodes, labelled with
  their name, `:desc` and `:enter`, `:stay` and `:leave` guards and actions.
  Transitions are edges, labelled with their signal (`*` for
  `tilakone.core/_`), guards and actions. Options as in
  `tilakone.diagram/model`, e.g. `:value` to highlight the value's current
  state."
  ([fsm] (transform fsm nil))
  ([fsm options]
   (let [{:keys [states transitions]} (d/model fsm options)]
     (with-out-str
       (println "digraph {")
       (println " " "node" (attrs {:shape "box", :style "rounded,filled", :fillcolor "#ffffff", :fontname "sans-serif"}))
       (println " " "edge" (attrs {:fontname "sans-serif", :fontsize "10"}))
       (doseq [{:keys [id label details current?]} states]
         (println " " id (attrs (cond-> {:label (str/join "\n" (cons label details))}
                                  current? (assoc :fillcolor "#ffd966")))))
       (doseq [{:keys [from to label]} transitions]
         (println " " from "->" to (attrs {:label label})))
       (println "}")))))
