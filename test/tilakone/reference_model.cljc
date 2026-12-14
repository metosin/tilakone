(ns tilakone.reference-model
  "A naive reference interpreter for statecharts, for `tilakone.generative-test`
  to compare `tilakone.core/transition` with. It's written from the documented
  rules (the README's Statecharts section, and the docstrings of
  `transition-domain`, `transition-plan` and `select-transitions` in
  `tilakone.util`), not from the code: it works on the raw `:states` tree and
  sets of state names, and uses nothing of tilakone.

  It covers what the generator makes: `:on` matched with `=`, eventless
  `:always` transitions, final states and `:done` transitions, guards on the transitions only (`[:in s]` and
  `[:not-in s]`), and `:enter`, `:leave` and `:stay` actions on the states."
  (:require [clojure.set :as set]))

;;
;; The chart, from the raw definition:
;;

(defn chart [machine]
  (let [walk    (fn walk [states parent]
                  (mapcat (fn [s] (cons [s parent] (walk (:states s) (:name s)))) states))
        entries (walk (:states machine) nil)]
    {:top    (mapv :name (:states machine))
     :state  (into {} (map (fn [[s _]] [(:name s) s])) entries)
     :parent (into {} (map (fn [[s p]] [(:name s) p])) entries)
     :order  (zipmap (map (comp :name first) entries) (range))}))

(defn parent [c s] (get-in c [:parent s]))

(defn- ancestors*
  "The proper ancestors of the state, innermost first."
  [c s]
  (take-while some? (rest (iterate #(parent c %) s))))

(defn children [c s] (mapv :name (get-in c [:state s :states])))

(defn compound? [c s] (boolean (seq (children c s))))

(defn parallel? [c s] (and (compound? c s) (= :parallel (get-in c [:state s :type]))))

(defn final? [c s] (= :final (get-in c [:state s :type])))

(defn- done?
  "A state with substates is done when its active substate is final, a
  parallel state when all its regions are done."
  [c active s]
  (cond
    (parallel? c s) (every? #(done? c active %) (children c s))
    (compound? c s) (boolean (some #(and (final? c %) (contains? active %)) (children c s)))
    :else false))

(defn- below?
  "`true` if `s` is a proper descendant of `a`. Everything is below `nil`."
  [c s a]
  (or (nil? a) (boolean (some #{a} (ancestors* c s)))))

(defn- in-or-below? [c s a] (or (= s a) (below? c s a)))

(defn- by-order [c states] (sort-by #(get-in c [:order %]) states))

;;
;; Entering:
;;

(defn- entry
  "The state and the states entered below it when entering it: its `:initial`
  substate (default the first) and that one's, or for a parallel state all
  its regions."
  [c s]
  (cond
    (parallel? c s) (into #{s} (mapcat #(entry c %)) (children c s))
    (compound? c s) (into #{s} (entry c (or (get-in c [:state s :initial]) (first (children c s)))))
    :else #{s}))

(defn initial-active
  "The active states of the initial state: the first top-level state, entered."
  [c]
  (entry c (first (:top c))))

;;
;; One transition:
;;

(defn- narrow
  "A transition within one region doesn't leave or reset the other regions: a
  parallel domain narrows to the region that has the target."
  [c d t]
  (if-let [region (when (parallel? c d)
                    (first (filter #(in-or-below? c t %) (children c d))))]
    (recur c region t)
    d))

(defn- domain
  "The state below which the transition leaves and enters states, itself
  staying; `nil` for the top."
  [c s t]
  (if (in-or-below? c t s)
    ; A target in the source, or the source itself:
    (narrow c s t)
    ; The nearest ancestor of the target that contains the source:
    (let [lca (first (filter #(below? c s %) (ancestors* c t)))]
      (if (and lca
               (parallel? c lca)
               (not-any? #(and (in-or-below? c s %) (in-or-below? c t %)) (children c lca)))
        ; Between the regions of a parallel state: leaves the whole parallel
        ; state, up to the nearest state around it that isn't parallel:
        (first (remove #(parallel? c %) (ancestors* c lca)))
        (narrow c lca t)))))

(defn- plan
  "`{:exit #{...}, :enter #{...}, :stay #{...}}` of taking the transition of
  `source`, found from the innermost active state `leaf`."
  [c active leaf source transition]
  (let [t (:to transition)]
    (if (or (nil? t) (= t leaf source))
      ; Stays: the source and its active substates.
      {:exit  #{}
       :enter #{}
       :stay  (set (filter #(in-or-below? c % source) active))}
      (let [d    (domain c source t)
            ; The target and its ancestors below the domain:
            path (take-while #(not= d %) (cons t (ancestors* c t)))]
        {:exit  (set (filter #(below? c % d) active))
         ; The target itself only if it's below the domain: a transition to
         ; the source itself starts its substates over without leaving it.
         :enter (into (disj (entry c t) t)
                      (concat path
                              ; The other regions of the parallel states on the way:
                              (for [p     path
                                    :when (and (not= p t) (parallel? c p))
                                    r     (children c p)
                                    :when (not (in-or-below? c t r))
                                    s     (entry c r)]
                                s)))
         :stay  #{}}))))

;;
;; A signal:
;;

(defn- allowed? [active transition]
  (every? (fn [[kind s]]
            (case kind
              :in (contains? active s)
              :not-in (not (contains? active s))))
          (:guards transition)))

(defn- candidates
  "The transitions matching the signal, found from the leaf: the leaf's first,
  then its parent's, up to the top."
  [c leaf signal]
  (for [source     (cons leaf (ancestors* c leaf))
        [i transition] (map-indexed vector (get-in c [:state source :transitions]))
        :when      (= signal (:on transition))]
    {:leaf leaf, :source source, :key [source i], :transition transition}))

(defn- resolve-conflicts
  "Of two transitions that leave some state both, the earlier is taken, or the
  substate's over its parent's."
  [c selected]
  (reduce (fn [chosen x]
            (let [conflicts (filter #(seq (set/intersection (:exit (:plan %)) (:exit (:plan x)))) chosen)]
              (cond
                (empty? conflicts) (conj chosen x)
                (every? #(and (not= (:source %) (:source x)) (below? c (:source x) (:source %))) conflicts)
                (conj (vec (remove (set conflicts) chosen)) x)
                :else chosen)))
          []
          selected))

(defn- always-candidates
  "The `:always` transitions found from the leaf: the leaf's first, then its
  parent's, up to the top."
  [c leaf]
  (for [source           (cons leaf (ancestors* c leaf))
        [i transition]   (map-indexed vector (get-in c [:state source :always]))]
    {:leaf leaf, :source source, :key [source :always i], :transition transition}))

(defn- done-candidates
  "The `:done` transitions of the states in `done`, found from the leaf like
  `always-candidates`."
  [c done leaf]
  (for [source           (cons leaf (ancestors* c leaf))
        :when (contains? done source)
        [i transition]   (map-indexed vector (get-in c [:state source :done]))]
    {:leaf leaf, :source source, :key [source :done i], :transition transition}))

(defn- became-done
  "The states with `:done` transitions that a step with the log `log` made
  done: it entered a state in or below them, and they're done now."
  [c active log]
  (let [entered (keep (fn [[k s]] (when (= :enter k) s)) log)]
    (set (filter #(and (seq (get-in c [:state % :done]))
                       (done? c active %)
                       (some (fn [e] (or (= e %) (contains? (set (ancestors* c e)) %))) entered))
                 active))))

(defn- leaves-of [c active]
  (by-order c (remove #(compound? c %) active)))

(defn- micro-step
  "Takes the transitions found from each leaf (`found`, in the leaves' order),
  see `step`."
  [c active found]
  (if (every? empty? found)
    {:outcome :missing}
    (let [; From each leaf, the first allowed candidate; each transition once:
          selected (->> found
                        (keep #(first (filter (comp (partial allowed? active) :transition) %)))
                        (reduce (fn [acc x] (if (some #(= (:key x) (:key %)) acc) acc (conj acc x))) [])
                        (mapv #(assoc % :plan (plan c active (:leaf %) (:source %) (:transition %)))))]
      (if (empty? selected)
        {:outcome :rejected}
        (let [taken (resolve-conflicts c selected)
              exit  (into #{} (mapcat (comp :exit :plan)) taken)
              enter (into #{} (mapcat (comp :enter :plan)) taken)]
          {:outcome :ok
           :active  (into (set/difference active exit) enter)
           :log     (vec (concat
                          (map #(vector :leave %) (reverse (by-order c exit)))
                          (mapcat (fn [{:keys [transition plan]}]
                                    (concat (:actions transition)
                                            (map #(vector :stay %)
                                                 (reverse (by-order c (remove exit (:stay plan)))))))
                                  taken)
                          (map #(vector :enter %) (by-order c enter))))})))))

(defn step
  "Applies the signal to the active states. Returns `{:outcome :missing}` if
  no transition matches it, `{:outcome :rejected}` if the guards reject every
  one, or `{:outcome :ok, :active #{...}, :log [...], :steps n}`, with the
  actions in the order they run: in each step, `[:leave s]` innermost and
  last first, then each transition's own actions and the `[:stay s]` of the
  states it stays in (and no other transition leaves), innermost first, then
  `[:enter s]` outermost and first first. After the signal's step, the
  allowed `:always` transitions are taken, a step at a time, until none is;
  then the `:done` transitions of the states that became done, each checked
  once, and again the `:always` ones. `{:outcome :loop}` after 100 eventless
  steps."
  [c active signal]
  (let [result (micro-step c active (map #(candidates c % signal) (leaves-of c active)))]
    (if (not= :ok (:outcome result))
      result
      (loop [result (assoc result :steps 1), n 0, done (became-done c (:active result) (:log result))]
        (let [active    (:active result)
              always    (micro-step c active (map #(always-candidates c %) (leaves-of c active)))
              eventless (if (or (= :ok (:outcome always)) (empty? done))
                          always
                          (micro-step c active (map #(done-candidates c done %) (leaves-of c active))))]
          (cond
            (not= :ok (:outcome eventless)) result
            (= n 100) {:outcome :loop}
            :else (recur {:outcome :ok
                          :active  (:active eventless)
                          :log     (into (:log result) (:log eventless))
                          :steps   (inc (:steps result))}
                         (inc n)
                         (into (if (= :ok (:outcome always)) (set (filter (:active eventless) done)) #{})
                               (became-done c (:active eventless) (:log eventless))))))))))
