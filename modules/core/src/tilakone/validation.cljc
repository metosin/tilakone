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

(defn- instance-errors [fsm]
  ; Before 1.0, the FSM held the current :state and the :value. Catch that
  ; early, as the current state now is in the user's own data:
  (when (or (contains? fsm :state) (contains? fsm :value))
    [(error :tilakone.core/instance-in-fsm
            "the FSM has :state or :value; the current state is in your own data now, passed to apply-signal (see the :state-path option)"
            {:keys (vec (filter #(contains? fsm %) [:state :value]))})]))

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
               (instance-errors fsm))))))

;;
;; Pluggable validation, like reitit coercion: tilakone.malli/create and
;; tilakone.schema/create return implementations that check the shape of the
;; data with their library, using its fast validator and its explainer.
;;

(defprotocol Validation
  (-validator [this]
    "Returns a function of an FSM that returns `true` if it's valid. The fast path.")
  (-explainer [this]
    "Returns a function of an FSM that returns a seq of errors (maps with `:type`
    and `:message`), or `nil` if it's valid."))

; A plain function is an explainer, for one-off checks:
(extend-protocol Validation
  #?(:clj clojure.lang.Fn :cljs function)
  (-validator [f] (fn [fsm] (nil? (seq (f fsm)))))
  (-explainer [f] f))

(defprotocol Checks
  (-checks [this fsm]
    "Returns the checks of signals and values at runtime for the FSM, or `nil`:
    a map with an optional `:signal`, a function of a signal, and `:value`, a
    function of a value (with its new state), each returning a seq of errors
    or `nil`. E.g. `tilakone.malli/create` builds them from the FSM's
    `:signal-schema` and `:value-schema`s."))

; Validations without runtime checks, e.g. a plain function:
(extend-protocol Checks
  #?(:clj Object :cljs default)
  (-checks [_ _] nil))

(def option-keys
  "The options of `tilakone.core/compile` that are added to the FSM."
  [:guard? :action! :match? :state-path :get-state :set-state])

(defn with-options [fsm options]
  (merge fsm (select-keys options option-keys)))

(defn explain
  "The errors of the FSM: from the `:validation` option first, and if it finds
  none, from `errors`. The functions in the options are added to the FSM first."
  [fsm options]
  (let [fsm (with-options fsm options)]
    (or (when-let [validation (:validation options)]
          (seq ((-explainer validation) fsm)))
        (errors fsm))))

(defn valid?
  "`true` if the FSM is valid. Uses the fast validator of the `:validation`
  option."
  [fsm options]
  (let [fsm        (with-options fsm options)
        validation (:validation options)]
    (and (or (nil? validation)
             (boolean ((-validator validation) fsm)))
         (nil? (errors fsm)))))

(defn throw-invalid! [errors]
  (throw (ex-info (str "invalid FSM: " (->> errors
                                            (map :message)
                                            (interpose ", ")
                                            (apply str)))
                  {:type   :tilakone.core/invalid-fsm
                   :errors (vec errors)})))
