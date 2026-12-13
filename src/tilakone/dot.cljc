(ns tilakone.dot
  "State machines as Graphviz DOT diagrams, like `malli.dot`. Render the result
  with Graphviz, e.g. `dot -Tsvg`."
  (:require [clojure.string :as str]
            [tilakone.diagram :as d]))

(defn- quoted [s]
  (str "\"" (str/escape (str s) {\" "\\\"", \\ "\\\\", \newline "\\n"}) "\""))

(defn- attrs [m]
  (str "[" (str/join ", " (for [[k v] m] (str (name k) "=" (quoted v)))) "]"))

(defn transform
  "Returns the machine as a Graphviz DOT string. States are nodes, labelled with
  their name, `:desc` and `:enter`, `:stay` and `:leave` guards and actions.
  Transitions are edges, labelled with their signal (`*` for
  `tilakone.core/_`), guards and actions. A final state (`:type :final`) has a
  double border.

  Options, as in `tilakone.diagram/model`:

  - `:initial`: the state the values start in, drawn as an edge from a
    dot.
  - `:value`: the current value, whose current state is highlighted.
  - `:guards?`, `:actions?`: show guards and actions, default `true`.
    `:guards? :eventless` shows only the guards of `:always` and `:done`
    transitions.
  - `:desc?`: show the states' `:desc`, default `true`.
  - `:label`: a function that returns the text for a state name, signal, guard
    or action, default `tilakone.diagram/label`."
  ([machine] (transform machine nil))
  ([machine options]
   (let [{:keys [states transitions] :as model} (d/model machine options)
         by-id    (into {} (map (juxt :id identity)) states)
         ; Edges can't end at a cluster, so an edge to or from a state with
         ; substates goes to its initial innermost state, clipped at the
         ; cluster's border:
         node     (fn node [id]
                    (let [{:keys [initial parallel?]} (by-id id)]
                      (cond
                        initial (node initial)
                        ; A parallel state's first region:
                        parallel? (node (:id (first (d/children model id))))
                        :else id)))
         composite? #(let [{:keys [initial parallel?]} (by-id %)] (or initial parallel?))
         cluster  #(str "cluster_" %)
         inside?  (fn [id ancestor-id]
                    (loop [id id]
                      (cond
                        (nil? id) false
                        (= id ancestor-id) true
                        :else (recur (get-in by-id [id :parent])))))
         nested?  (some #(or (:initial %) (:parallel? %)) states)]
     (with-out-str
       (println "digraph {")
       (when nested?
         (println " " "compound=true"))
       (println " " "node" (attrs {:shape "box", :style "rounded,filled", :fillcolor "#ffffff", :fontname "sans-serif"}))
       (println " " "edge" (attrs {:fontname "sans-serif", :fontsize "10"}))
       ((fn print-states [indent parent-id]
          (doseq [{:keys [id label details current? initial parallel? final?]} (d/children model parent-id)]
            (if (or initial parallel?)
              (do (println indent "subgraph" (cluster id) "{")
                  (println indent " " "graph" (attrs {:label     (str/join "\n" (cons label details))
                                                       ; The regions of a parallel state are dashed:
                                                      :style     (if (get-in by-id [parent-id :parallel?]) "rounded,dashed" "rounded")
                                                      :fontname "sans-serif"}))
                  (print-states (str indent "  ") id)
                  (println indent "}"))
              (println indent id (attrs (cond-> {:label (str/join "\n" (cons label details))}
                                          current? (assoc :fillcolor "#ffd966")
                                          ; A double border, like UML's final state:
                                          final? (assoc :peripheries "2")))))))
        " " nil)
       (when-let [initial (:initial model)]
         (println " " "start" (attrs {:shape "point", :width "0.15"}))
         (if (composite? initial)
           (println " " "start" "->" (node initial) (attrs {:lhead (cluster initial)}))
           (println " " "start" "->" initial)))
       (doseq [{:keys [from to label]} transitions]
         (println " " (node from) "->" (node to)
                  (attrs (cond-> {:label label}
                           (and (composite? from) (not (inside? to from))) (assoc :ltail (cluster from))
                           (and (composite? to) (not (inside? from to))) (assoc :lhead (cluster to))))))
       (println "}")))))
