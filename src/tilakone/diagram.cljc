(ns tilakone.diagram
  "The model shared by the diagram formats (`tilakone.dot`, `tilakone.plantuml`,
  `tilakone.mermaid`): the states and transitions of a state machine, with
  labels, in a form that's easy to print."
  (:require [clojure.string :as str]
            [tilakone.core :as tk]
            [tilakone.util :as u]))

(defn label
  "A readable label for a state name, signal, guard or action: keywords without
  the leading colon, strings as they are, `tilakone.core/_` as `*`, a set
  (e.g. an `:on` for a custom `:match?`) as its labels sorted and separated by
  ` | `, a vector (e.g. a parameterised action `[:create-task :review]`) as
  its labels separated by spaces, anything else printed as data."
  [x]
  (cond
    (= x tk/_)  "*"
    (keyword? x) (subs (str x) 1)
    (string? x) x
    (set? x)    (str/join " | " (sort (map label x)))
    (vector? x) (str/join " " (map label x))
    :else       (pr-str x)))

(defn- list-label [xs {:keys [label]}]
  (str/join ", " (map label xs)))

(defn- guards-and-actions-label
  "E.g. `[guard-1, guard-2] / action-1, action-2`, like UML transition labels.
  `eventless?` is true for an `:always` or `:done` transition, whose guards
  `:guards? :eventless` shows."
  [{:keys [guards actions]} {:keys [guards? actions?] :as options} eventless?]
  (->> [(when (and (if (= :eventless guards?) eventless? guards?) (seq guards))
          (str "[" (list-label guards options) "]"))
        (when (and actions? (seq actions)) (str "/ " (list-label actions options)))]
       (remove nil?)
       (str/join " ")))

(defn- transition-label [transition options]
  (->> [((:label options) (:on transition))
        (guards-and-actions-label transition options false)]
       (remove str/blank?)
       (str/join " ")))

(defn- state-details
  "The lines describing a state besides its name: its `:desc`, and its
  `:enter`, `:leave` and `:stay` guards and actions."
  [state options]
  (->> (concat
        [(when (:desc? options) (:desc state))]
        (for [k [:enter :stay :leave]
              :let [s (guards-and-actions-label (get state k) options false)]
              :when (seq s)]
          (str (name k) " " s)))
       (remove str/blank?)))

(defn model
  "Returns `{:states [...], :transitions [...], :initial \"s0\"}` for the
  machine:

  - each state: `{:id \"s0\", :name <the state name>, :label \"draft\",
    :details [\"...\"], :current? true/false}`, and for a substate the
    `:parent` id, for a state with substates the `:initial` substate's id,
    for a parallel state `:parallel? true`, its substates being its regions,
    and for a final state (`:type :final`) `:final? true`.
    Substates come after their parent, depth first.
  - each transition: `{:from \"s0\", :to \"s1\", :label \"submit [guard] / action\"}`.
    An eventless transition (`:always`) has no signal, so its label has only
    its guards and actions, and can be empty; a `:done` transition's label
    starts with `done`.
  - `:initial`: with the `:initial` option, that state's id.

  Ids are generated, as state names can be any values. Options:

  - `:initial`: the state the values start in, where the diagram starts. A
    machine has no initial state of its own, as your code creates the values.
  - `:value`: the current value, to mark its state as current. Read with
    `tilakone.core/current-state`, so the machine's `:state-path` etc. apply.
    With substates, the innermost current states are marked.
  - `:guards?`, `:actions?`: show guards and actions, default `true`.
    `:guards? :eventless` shows only the guards of the eventless transitions
    (`:always` and `:done`), where they are the decision, e.g. to hide a role
    check repeated on many signals.
  - `:desc?`: show the states' `:desc`, default `true`.
  - `:label`: a function that returns the text for a state name, signal, guard
    or action, e.g. to show `{:type :notify, :to :reviewer}` as
    `notify reviewer`. Default `label`."
  ([machine] (model machine nil))
  ([machine options]
   (let [options (merge {:guards? true, :actions? true, :desc? true, :label label} options)
         ; [parent-name state], depth first:
         states  ((fn walk [parent states]
                    (mapcat (fn [state]
                              (cons [parent state] (walk (:name state) (:states state))))
                            states))
                  nil (:states machine))
         ids     (into {} (map-indexed (fn [i [_ state]] [(:name state) (str "s" i)]) states))
         current (when (contains? options :value)
                   ; Indexes the states, without checking the machine, so an invalid machine can be drawn too:
                   (set (tk/active-states (u/compile-machine machine) (:value options))))]
     (cond->
      {:states      (vec (for [[parent state] states]
                           (cond-> {:id       (ids (:name state))
                                    :name     (:name state)
                                    :label    ((:label options) (:name state))
                                    :details  (vec (state-details state options))
                                    :current? (and (contains? options :value)
                                                   (not (u/compound? state))
                                                   (contains? current (:name state)))}
                             (some? parent) (assoc :parent (ids parent))
                             (u/parallel? state) (assoc :parallel? true)
                             (u/final? state) (assoc :final? true)
                             (and (u/compound? state) (not (u/parallel? state))) (assoc :initial (ids (u/initial-substate state))))))
       :transitions (vec (for [[_ state]  states
                               [kind transition] (concat (map vector (repeat :signal) (:transitions state))
                                                         (map vector (repeat :always) (:always state))
                                                         (map vector (repeat :done) (:done state)))
                               :let [to (get transition :to (:name state))]]
                           {:from  (ids (:name state))
                            :to    (or (ids to) (str "unknown:" ((:label options) to)))
                            :label (case kind
                                     :signal (transition-label transition options)
                                     :always (guards-and-actions-label transition options true)
                                     :done (->> ["done" (guards-and-actions-label transition options true)]
                                                (remove str/blank?)
                                                (str/join " ")))}))}
       (contains? options :initial)
       (assoc :initial (or (ids (:initial options))
                           (str "unknown:" ((:label options) (:initial options)))))))))

(defn children
  "The states of the model whose parent is the state with the id, or the
  top-level states for `nil`."
  [model parent-id]
  (filter #(= parent-id (:parent %)) (:states model)))
