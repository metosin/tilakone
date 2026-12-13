(ns tilakone.validation
  "Structural checks of a state machine, without dependencies. The shape of the
  data (which keys, which types) is described by the optional schema namespaces
  (tilakone.schema, tilakone.malli); these checks are about how the parts fit
  together.")

(defn- error [type message data]
  (assoc data :type type :message message))

(defn- transition-label [transition]
  (cond
    (contains? transition :name) (pr-str (:name transition))
    (contains? transition :on) (str "on " (pr-str (:on transition)))
    :else (str "to " (pr-str (:to transition)))))

(defn- all-states
  "The states and their substates in `:states`, depth first, each as
  `[parent-name index state]`, where `index` is its index in its parent's
  `:states`."
  ([states] (all-states nil states))
  ([parent states]
   (when (sequential? states)
     (apply concat
            (map-indexed (fn [i state]
                           (cons [parent i state]
                                 (when (map? state)
                                   (all-states (:name state) (:states state)))))
                         states)))))

(defn- state-errors [states]
  (concat
    ; Every state is a map with a :name:
   (keep (fn [[parent i state]]
           (let [where (if (some? parent)
                         (str "substate of [" (pr-str parent) "] at index " i)
                         (str "state at index " i))
                 data  (cond-> {:index i}
                         (some? parent) (assoc :parent parent))]
             (cond
               (not (map? state))
               (error :tilakone.core/invalid-state (str where " is not a map") data)

               (not (contains? state :name))
               (error :tilakone.core/invalid-state (str where " has no :name") data))))
         (all-states states))
    ; No duplicate names, anywhere in the machine:
   (->> (all-states states)
        (map peek)
        (filter map?)
        (map :name)
        (frequencies)
        (keep (fn [[state-name n]]
                (when (> n 1)
                  (error :tilakone.core/duplicate-state
                         (str "state [" (pr-str state-name) "] is defined " n " times")
                         {:state state-name})))))
    ; :states of a state is a vector of states, and its :initial one of them:
   (for [[_ _ state] (all-states states)
         :when (map? state)
         :let [substates (:states state)
               error     (cond
                           (and (contains? state :states) (not (sequential? substates)))
                           (error :tilakone.core/invalid-states
                                  (str "the :states of state [" (pr-str (:name state)) "] must be a vector of states")
                                  {:state (:name state)})

                           (and (contains? state :type) (not (#{:parallel :final} (:type state))))
                           (error :tilakone.core/unknown-state-type
                                  (str "state [" (pr-str (:name state)) "] has unknown :type [" (pr-str (:type state)) "],"
                                       " the types are :parallel and :final")
                                  {:state      (:name state)
                                   :state-type (:type state)})

                           (and (= :final (:type state))
                                (some #(seq (get state %)) [:states :transitions :always :done]))
                           (error :tilakone.core/invalid-final-state
                                  (str "final state [" (pr-str (:name state)) "] has "
                                       (pr-str (filterv #(seq (get state %)) [:states :transitions :always :done]))
                                       ", but a final state has no substates or transitions")
                                  {:state (:name state)
                                   :keys  (filterv #(seq (get state %)) [:states :transitions :always :done])})

                           (and (seq (:done state)) (empty? substates))
                           (error :tilakone.core/done-without-substates
                                  (str "state [" (pr-str (:name state)) "] has :done transitions,"
                                       " but no substates, so it's never done")
                                  {:state (:name state)})

                           (and (= :parallel (:type state)) (empty? substates))
                           (error :tilakone.core/parallel-without-substates
                                  (str "parallel state [" (pr-str (:name state)) "] has no substates")
                                  {:state (:name state)})

                           (and (= :parallel (:type state)) (contains? state :initial))
                           (error :tilakone.core/initial-in-parallel-state
                                  (str "parallel state [" (pr-str (:name state)) "] has :initial,"
                                       " but it's in all its substates")
                                  {:state (:name state)})

                           (and (contains? state :initial)
                                (not (some #(and (map? %) (= (:initial state) (:name %))) substates)))
                           (error :tilakone.core/unknown-initial-state
                                  (str "state [" (pr-str (:name state)) "] has :initial [" (pr-str (:initial state)) "],"
                                       " which is not one of its substates")
                                  {:state   (:name state)
                                   :initial (:initial state)}))]
         :when error]
     error)
    ; The regions of a parallel state have substates, so that the current
    ; state can tell each region's current state:
   (for [[_ _ state] (all-states states)
         :when (and (map? state) (= :parallel (:type state)) (sequential? (:states state)))
         region (:states state)
         :when (and (map? region) (empty? (:states region)))]
     (error :tilakone.core/region-without-substates
            (str "region [" (pr-str (:name region)) "] of parallel state [" (pr-str (:name state)) "] has no substates")
            {:state  (:name state)
             :region (:name region)}))))

(defn- transition-errors [states]
  (let [states       (->> (all-states states) (map peek) (filter map?))
        known-state? (->> states (map :name) (set))]
    (concat
     (for [state      states
           transition (concat (:transitions state)
                              (when (sequential? (:always state)) (:always state))
                              (when (sequential? (:done state)) (:done state)))
           :let [to (:to transition)]
           ; A transition without :to (or with nil) stays in the current state:
           :when (and (some? to)
                      (not (known-state? to)))]
       (error :tilakone.core/unknown-target-state
              (str "state [" (pr-str (:name state)) "] has transition [" (transition-label transition) "]"
                   " to unknown state [" (pr-str to) "]")
              {:state      (:name state)
               :transition transition
               :to         to}))
     ; Eventless transitions are taken as long as their guards allow them, so
     ; one that stays in its state, or goes to it without guards, loops:
     (for [state      states
           k          [:always :done]
           :let [eventless (get state k)]
           :when (contains? state k)
           error      (if-not (sequential? eventless)
                        [(error (if (= :always k) :tilakone.core/invalid-always :tilakone.core/invalid-done)
                                (str "the " k " of state [" (pr-str (:name state)) "] must be a vector of transitions")
                                {:state (:name state)})]
                        (for [transition eventless]
                          (cond
                            (nil? (:to transition))
                            (error :tilakone.core/eventless-without-target
                                   (str "state [" (pr-str (:name state)) "] has " k
                                        " transition [" (transition-label transition) "] without :to")
                                   {:state      (:name state)
                                    :transition transition})

                            (and (= :always k) (= (:to transition) (:name state)) (empty? (:guards transition)))
                            (error :tilakone.core/eventless-loop
                                   (str "state [" (pr-str (:name state)) "] has :always transition to itself"
                                        " without guards, which would loop")
                                   {:state      (:name state)
                                    :transition transition}))))
           :when error]
       error))))

(defn- instance-errors [machine]
  ; Before 1.0, the machine held the current :state and the :value. Catch that
  ; early, as the current state now is in the user's own data:
  (when (or (contains? machine :state) (contains? machine :value))
    [(error :tilakone.core/instance-in-machine
            "the state machine has :state or :value; the current state is in your own data now, passed to apply-signal (see the :state-path option)"
            {:keys (vec (filter #(contains? machine %) [:state :value]))})]))

(defn- unhandled-errors [machine]
  (when (and (contains? machine :unhandled)
             (not (#{:throw :ignore} (:unhandled machine))))
    [(error :tilakone.core/invalid-unhandled
            (str ":unhandled must be :throw or :ignore, not " (pr-str (:unhandled machine)))
            {:unhandled (:unhandled machine)})]))

(defn- initial-errors [machine states]
  (when (and (contains? machine :initial)
             (not (some #(and (map? %) (= (:initial machine) (:name %))) states)))
    [(error :tilakone.core/unknown-initial-state
            (str "the state machine has :initial [" (pr-str (:initial machine)) "],"
                 " which is not one of its top-level states")
            {:initial (:initial machine)})]))

(defn errors
  "Returns a seq of errors in the machine, or `nil` if there are none. Each
  error is a map with `:type`, `:message` and data about where the error is."
  [machine]
  (let [states (:states machine)]
    (seq
     (if-not (sequential? states)
       [(error :tilakone.core/invalid-states
               ":states must be a vector of states"
               {})]
       (concat (state-errors states)
               (transition-errors states)
               (initial-errors machine states)
               (instance-errors machine)
               (unhandled-errors machine))))))

;;
;; Pluggable validation, like reitit coercion: tilakone.malli/create and
;; tilakone.schema/create return implementations that check the shape of the
;; data with their library, using its fast validator and its explainer.
;;

(defprotocol Validation
  (-validator [this]
    "Returns a function of a machine that returns `true` if it's valid. The fast path.")
  (-explainer [this]
    "Returns a function of a machine that returns a seq of errors (maps with `:type`
    and `:message`), or `nil` if it's valid."))

; A plain function is an explainer, for one-off checks:
(extend-protocol Validation
  #?(:clj clojure.lang.Fn :cljs function)
  (-validator [f] (fn [machine] (nil? (seq (f machine)))))
  (-explainer [f] f))

(defprotocol Checks
  (-checks [this machine]
    "Returns the checks of signals and values at runtime for the machine, or `nil`:
    a map with an optional `:signal`, a function of a signal, and `:value`, a
    function of a value (with its new state), each returning a seq of errors
    or `nil`. E.g. `tilakone.malli/create` builds them from the machine's
    `:signal-schema` and `:value-schema`s."))

; Validations without runtime checks, e.g. a plain function:
(extend-protocol Checks
  #?(:clj Object :cljs default)
  (-checks [_ _] nil))

(def runtime-option-keys
  "The options the runtime functions of `tilakone.core` take: they don't change
  what the machine is compiled from."
  [:guard? :action! :match? :unhandled])

(def compile-only-keys
  "The options only `tilakone.core/compile` (and `explain` and `validate`)
  take: they change how the machine is checked, or how the state is read and
  written."
  [:validation :state-path :get-state :set-state])

(def option-keys
  "The options of `tilakone.core/compile` that are added to the machine."
  (into runtime-option-keys [:state-path :get-state :set-state]))

(defn with-options
  "The machine with the options added. An option with a `nil` value isn't
  given."
  [machine options]
  (reduce (fn [machine k]
            (if-some [x (get options k)] (assoc machine k x) machine))
          machine
          option-keys))

(defn explain
  "The errors of the machine: from the `:validation` option first, and if it
  finds none, from `errors`. The functions in the options are added to the
  machine first."
  [machine options]
  (let [machine (with-options machine options)]
    (or (when-let [validation (:validation options)]
          (seq ((-explainer validation) machine)))
        (errors machine))))

(defn valid?
  "`true` if the machine is valid. Uses the fast validator of the `:validation`
  option."
  [machine options]
  (let [machine    (with-options machine options)
        validation (:validation options)]
    (and (or (nil? validation)
             (boolean ((-validator validation) machine)))
         (nil? (errors machine)))))

(defn throw-invalid! [errors]
  (throw (ex-info (str "invalid state machine: " (->> errors
                                                      (map :message)
                                                      (interpose ", ")
                                                      (apply str)))
                  {:type   :tilakone.core/invalid-machine
                   :errors (vec errors)})))
