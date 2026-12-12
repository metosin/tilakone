(ns tilakone.core
  (:refer-clojure :exclude [compile])
  (:require [tilakone.util :as u]
            [tilakone.validation :as v]))


(def _
  "Special value to denote that the transition matches any signal"
  ::_)


(defn validate
  "Checks that the parts of the FSM fit together. Returns a seq of errors, or
  `nil` if there are none. Each error is a map with `:type`, `:message` and data
  about where the error is. Checks:

  - `:states` is a vector of maps, each with a `:name`
  - no two states have the same name (`:tilakone.core/duplicate-state`)
  - every transition's `:to` is a defined state (`:tilakone.core/unknown-target-state`)
  - the current `:state`, if given, is a defined state (`:tilakone.core/unknown-state`)

  Only the data is checked, so a definition without the `:guard?` and `:action!`
  functions (e.g. loaded from a database, before attaching them) can be
  validated. Running a guard without `:guard?` or an action without `:action!`
  throws `:tilakone.core/missing-guard-fn` / `:tilakone.core/missing-action-fn`.

  The shape of the data (keys and types) can be checked with the optional
  tilakone.schema or tilakone.malli modules."
  [fsm]
  (v/errors fsm))


(defn compile
  "Compiles the FSM for repeated use and returns it. The result is the same map,
  so it prints, compares and stores like the uncompiled FSM. The compiled data
  (e.g. an index of the states by name) is attached to it internally (currently
  as metadata); don't rely on how.

  All functions accept both compiled and uncompiled FSMs, and compile an
  uncompiled FSM on each call. Compile once if you apply many signals or run many
  queries on the same machine. `apply-signal` returns a compiled FSM, so a
  `reduce` over signals compiles only once.

  The compiled data stays valid while `:states` is the same: changing `:state`,
  `:value` or the callbacks keeps the FSM compiled, `merge` keeps the metadata of
  its first argument, and replacing `:states` makes the FSM compile again on the
  next call.

  Compiling validates the FSM (see `validate`) and throws an `ex-info` with
  `:type` `:tilakone.core/invalid-fsm` and the `:errors` if it's invalid. As
  uncompiled FSMs are compiled on each call, they are also validated on each
  call.

  Options:

  - `:guard?`, `:action!`, `:match?`: the functions, added to the FSM. Useful
    when the definition is data, e.g. from a database.
  - `:validate`: a function of the FSM that throws if it's invalid, run before
    the checks of `validate`. E.g. `tilakone.malli/validator` or
    `tilakone.schema/validator` to check the shape and your own data.

  The functions are added first, so `:validate` sees them. An FSM that is
  already compiled is not validated again: only the functions are added.

  `apply-signal`, `apply-guards` and `transfers-to` take the same options as an
  optional last argument, and give them to `compile`."
  ([fsm] (compile fsm nil))
  ([fsm options]
   (let [fsm (merge fsm (select-keys options [:guard? :action! :match?]))]
     (if (u/compiled? fsm)
       fsm
       (do (when-let [validate (:validate options)]
             (validate fsm))
           (-> fsm (v/validate!) (u/compile-fsm)))))))


(defn apply-signal
  "Accepts a FSM (Finite State Machine) and a signal, applies the signal to the FSM
  and returns (possibly) updated FSM: the new `:state`, and the `:value` returned
  by the actions. The `options` are given to `compile`."
  ([fsm signal] (apply-signal fsm signal nil))
  ([fsm signal options]
   (let [fsm        (compile fsm options)
         from-state (-> fsm :state)
         transition (-> fsm (u/get-transition signal))
         to-state   (-> transition :to (or from-state))]
     (assoc fsm
            :value (u/apply-actions fsm signal transition)
            :state to-state))))


(defn apply-guards
  "Accepts a FSM and a signal, resolves all transitions that are possible with given
  signal, returns seq of tuples of `[transition guard-results]`, where `guard-results` is
  a seq of results reported by guards, each result is a map with `:allow?` (boolean
  indicating guard verdict), `:guard` (the guard data from fsm), and `:result` (the
  return value of guard, or an exception). The `options` are given to `compile`."
  ([fsm signal] (apply-guards fsm signal nil))
  ([fsm signal options]
   (let [fsm (compile fsm options)]
     (->> (u/get-transitions fsm signal)
          (map (fn [transition]
                 [transition (u/apply-guards fsm signal transition)]))))))


(defn transfers-to
  "Accepts a FSM and a signal, returns the name of the state the signal would
  transfer the FSM if applied. Returns `nil` if signal is not allowed. The
  `options` are given to `compile`."
  ([fsm signal] (transfers-to fsm signal nil))
  ([fsm signal options]
   (->> (apply-guards fsm signal options)
        (u/find-first (fn [[_ guard-results]]
                        (every? :allow? guard-results)))
        first
        :to)))


(comment

  ;
  ; The FSM looks like this:
  ;

  (def FSM
    {:state   Any ;                                     Current state
     :states  [{:name        Any ;                      State name (can be string, keyword, symbol, any clojure value)
                :desc        Str ;                      Optional state description
                :transitions [{:name    Any ;           Transition name
                               :desc    Str ;           Transition description
                               :to      Any ;           Name of the next state
                               :on      Matcher ;       Data for match?, does the signal match this transition?
                               :guards  [Guard] ;       Data for guard?, is this transition allowed?
                               :actions [Action]}] ;    Actions to be performed on this transition
                ; Guards and actions used when state is transferred to this state:
                :enter       {:guards  [Guard]
                              :actions [Action]}
                ; Guards and actions used when state is transferred from this state:
                :leave       {:guards  [Guard]
                              :actions [Action]}
                ; Guards and actions used when state transfer is not made:
                :stay        {:guards  [Guard]
                              :actions [Action]}}]
     :value   Any ;                                     Application data, updated by the actions
     :match?  (fn [signal on] ... true/false) ;         Signal matching predicate
     ; The guard? and action! get the FSM, without :value, with the :signal and the
     ; :guard or :action data, and the value as the second argument:
     :guard?  (fn [{:keys [signal guard] :as fsm} value] ... true/false) ;   Guard function
     :action! (fn [{:keys [signal action] :as fsm} value] ... value)}) ;     Action function, returns the new value

  )
