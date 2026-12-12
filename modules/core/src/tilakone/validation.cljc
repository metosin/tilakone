(ns tilakone.validation
  "Structural checks of an FSM, without dependencies. The shape of the data
  (which keys, which types) is described by the optional schema modules
  (tilakone.schema, tilakone.malli); these checks are about how the parts fit
  together."
  #?@(:cljs
      [(:require [goog.string :as gstring]
                 [goog.string.format])]))


(defn- fmt [& args]
  #?(:clj  (apply format args)
     :cljs (apply gstring/format args)))


(defn- error [type message data]
  (assoc data :type type :message message))


(defn- transition-label [transition]
  (if (contains? transition :name)
    (pr-str (:name transition))
    (str "on " (pr-str (:on transition)))))


(defn- state-errors [states]
  (concat
    ; Every state is a map with a :name:
    (keep-indexed (fn [i state]
                    (cond
                      (not (map? state))
                      (error :tilakone.core/invalid-state
                             (fmt "state at index %d is not a map" i)
                             {:index i})

                      (not (contains? state :name))
                      (error :tilakone.core/invalid-state
                             (fmt "state at index %d has no :name" i)
                             {:index i})))
                  states)
    ; No duplicate names:
    (->> states
         (filter map?)
         (map :name)
         (frequencies)
         (keep (fn [[state-name n]]
                 (when (> n 1)
                   (error :tilakone.core/duplicate-state
                          (fmt "state [%s] is defined %d times" (pr-str state-name) n)
                          {:state state-name})))))))


(defn- transition-errors [states]
  (let [known-state? (->> states (filter map?) (map :name) (set))]
    (for [state      states
          :when (map? state)
          transition (:transitions state)
          :let [to (:to transition)]
          ; A transition without :to (or with nil) stays in the current state:
          :when (and (some? to)
                     (not (known-state? to)))]
      (error :tilakone.core/unknown-target-state
             (fmt "state [%s] has transition [%s] to unknown state [%s]"
                  (pr-str (:name state))
                  (transition-label transition)
                  (pr-str to))
             {:state      (:name state)
              :transition transition
              :to         to}))))


(defn- uses? [k states]
  (some (fn [state]
          (or (some (comp seq k) (:transitions state))
              (some (comp seq k) [(:enter state) (:leave state) (:stay state)])))
        (filter map? states)))


(defn- callback-errors [fsm states]
  (concat
    (when (and (uses? :guards states) (not (:guard? fsm)))
      [(error :tilakone.core/missing-guard-fn
              "the FSM has guards but no :guard? function"
              {})])
    (when (and (uses? :actions states) (not (:action! fsm)))
      [(error :tilakone.core/missing-action-fn
              "the FSM has actions but no :action! function"
              {})])))


(defn- current-state-errors [fsm states]
  (let [state-name (:state fsm)]
    (when (and (contains? fsm :state)
               (not-any? #(and (map? %) (= state-name (:name %))) states))
      [(error :tilakone.core/unknown-state
              (fmt "current state [%s] is not defined" (pr-str state-name))
              {:state state-name})])))


(defn errors
  "Returns a seq of errors in the FSM, or `nil` if there are none. Each error
  is a map with `:type`, `:message` and data about where the error is."
  [fsm]
  (let [states (:states fsm)]
    (seq
      (if-not (sequential? states)
        [(error :tilakone.core/invalid-states
                ":states must be a vector of states"
                {})]
        (concat (state-errors states)
                (transition-errors states)
                (callback-errors fsm states)
                (current-state-errors fsm states))))))


(defn validate!
  "Throws an `ex-info` with `:type` `:tilakone.core/invalid-fsm` and the
  `:errors` if the FSM has errors, otherwise returns the FSM."
  [fsm]
  (when-let [errors (errors fsm)]
    (throw (ex-info (str "invalid FSM: " (->> errors
                                              (map :message)
                                              (interpose ", ")
                                              (apply str)))
                    {:type   :tilakone.core/invalid-fsm
                     :errors (vec errors)})))
  fsm)
