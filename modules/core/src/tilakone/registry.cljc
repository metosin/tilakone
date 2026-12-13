(ns tilakone.registry
  "Guards and actions by name, an optional helper on top of `tilakone.core`.

  A registry maps names to entries, each with the function that implements the
  guard or action, and optional `:desc` and `:schema`:

      (def registry
        {:guards  {:has-role {:desc \"The user has the role\"
                              :fn   (fn [{[_ role] :guard, :keys [signal]} value]
                                      (contains? (:roles (:user signal)) role))}}
         :actions {:notify   {:fn (fn [_ value] ...)}}})

  `compile` checks that every guard and action of the FSM is in the registry,
  and compiles the FSM with `:guard?` and `:action!` functions that call the
  entries' `:fn`s. Like `tilakone.core/guard?`, a `:fn` gets the FSM, with the
  whole guard (or action) under `:guard` (`:action`), and the value.

  The registry doesn't care how guards and actions look in the FSM: keywords
  (`:has-title?`), tuples (`[:has-role :reviewer]`) or maps
  (`{:type :has-role, :role :reviewer}`). It only needs their name, from the
  `:dispatch` function, default `default-dispatch`. Use `:guard-dispatch` and
  `:action-dispatch` if guards and actions differ. The entries' `:schema`s
  describe the whole guard or action; `tilakone.malli/registry-schemas` builds
  the FSM's `:guard-schema` and `:action-schema` from them."
  (:refer-clojure :exclude [compile])
  (:require [tilakone.core :as tk]
            [tilakone.util :as u]
            [tilakone.validation :as v]))

(defn default-dispatch
  "The name of a guard or action: a keyword itself, the first item of a vector,
  or the `:type` of a map."
  [x]
  (cond
    (keyword? x) x
    (vector? x) (first x)
    (map? x) (:type x)))

(defn dispatch
  "The dispatch function of the registry for `:guards` or `:actions`."
  [registry kind]
  (or (get registry (case kind :guards :guard-dispatch :actions :action-dispatch))
      (:dispatch registry)
      default-dispatch))

(defn- entry [registry kind x]
  (get-in registry [kind ((dispatch registry kind) x)]))

(defn- unknown! [type kind x fsm]
  (throw (ex-info (str "no " (name kind) " " (pr-str x) " in the registry")
                  {:type  type
                   :state (:state fsm)
                   kind   x})))

(defn guard?
  "A `:guard?` function that calls the guard's entry."
  [registry]
  (fn [fsm value]
    (let [guard (:guard fsm)]
      (if-let [f (:fn (entry registry :guards guard))]
        (f fsm value)
        (unknown! ::unknown-guard :guard guard fsm)))))

(defn action!
  "An `:action!` function that calls the action's entry."
  [registry]
  (fn [fsm value]
    (let [action (:action fsm)]
      (if-let [f (:fn (entry registry :actions action))]
        (f fsm value)
        (unknown! ::unknown-action :action action fsm)))))

(defn- items
  "The items of x if it's sequential, so that an FSM with the wrong shape
  doesn't throw here: its shape is the schema's job."
  [x]
  (when (sequential? x) x))

(defn- uses
  "Every guard or action of the FSM, substates included, with where it is in
  its state."
  [fsm k]
  (for [state (u/all-states (items (:states fsm)))
        :when (map? state)
        [where x] (concat (for [[i t] (map-indexed vector (items (:transitions state)))
                                :when (map? t)
                                [j x] (map-indexed vector (items (get t k)))]
                            [[:transitions i k j] x])
                          (for [hook [:enter :stay :leave]
                                :let [h (get state hook)]
                                :when (map? h)
                                [j x] (map-indexed vector (items (get h k)))]
                            [[hook k j] x]))]
    {:state (:name state), :at where, :value x}))

(defn explain
  "The guards and actions of the FSM that aren't in the registry
  (`:tilakone.registry/unknown-guard`, `:tilakone.registry/unknown-action`),
  or whose entry has no `:fn` (`:tilakone.registry/missing-fn`), as errors, or
  `nil`."
  [fsm registry]
  (seq
   (for [[kind k type] [[:guards :guards ::unknown-guard] [:actions :actions ::unknown-action]]
         {:keys [state at value]} (uses fsm k)
         :let [e (entry registry kind value)]
         :when (not (:fn e))]
     {:type    (if e ::missing-fn type)
      :message (str "state " (pr-str state) " uses " (name kind) " " (pr-str value)
                    (if e ", but its registry entry has no :fn" ", not in the registry"))
      :state   state
      :at      at})))

(defn validation
  "A validation for the `:validation` option of `tilakone.core/compile`,
  `explain` and `validate` that checks that the FSM uses only guards and
  actions in the registry (see `explain`). With another validation, e.g. from
  `tilakone.malli/create`, its errors are reported first, and its runtime
  checks are used:

      (tk/explain fsm {:validation (registry/validation registry (tkm/create))})

  Use it to check a definition before saving it, the same way `compile` will."
  ([registry] (validation registry nil))
  ([registry inner]
   (reify
     v/Validation
     (-validator [_]
       (let [valid? (if inner (v/-validator inner) (constantly true))]
         (fn [fsm] (and (valid? fsm) (nil? (explain fsm registry))))))
     (-explainer [_]
       (let [inner-errors (if inner (v/-explainer inner) (constantly nil))]
         (fn [fsm] (or (seq (inner-errors fsm)) (explain fsm registry)))))

     v/Checks
     (-checks [_ fsm]
       (when inner (v/-checks inner fsm))))))

(defn options
  "The options of `tilakone.core/compile` for the registry: `:guard?` and
  `:action!`, and `:validation` wrapped in `validation`. For `compile` only: the
  runtime functions throw for `:validation`, see `runtime-options`."
  ([registry] (tilakone.registry/options registry nil))
  ([registry options]
   (assoc options
          :guard?     (guard? registry)
          :action!    (action! registry)
          :validation (validation registry (:validation options)))))

(defn runtime-options
  "The runtime options of `tilakone.core/apply-signal` and the other runtime
  functions for the registry: `:guard?` and `:action!`, added to `options`.
  E.g. for a registry built for each request. An FSM compiled with `compile`
  already has them, and needs no options."
  ([registry] (runtime-options registry nil))
  ([registry options]
   (assoc options
          :guard?  (guard? registry)
          :action! (action! registry))))

(defn compile
  "Compiles the FSM with the registry, see `options` and
  `tilakone.core/compile`. Throws `:tilakone.core/invalid-fsm` with the
  `:errors` if the FSM uses guards or actions that aren't in the registry.
  Takes the other options of `tilakone.core/compile`, e.g. `:validation`."
  ([fsm registry] (compile fsm registry nil))
  ([fsm registry options]
   (tk/compile fsm (tilakone.registry/options registry options))))
