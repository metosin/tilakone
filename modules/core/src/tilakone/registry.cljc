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

(defn- uses
  "Every guard or action of the FSM, with where it is."
  [fsm k]
  (for [state (:states fsm)
        :when (map? state)
        [where x] (concat (for [[i t] (map-indexed vector (:transitions state))
                                [j x] (map-indexed vector (get t k))]
                            [[:transitions i k j] x])
                          (for [hook [:enter :stay :leave]
                                [j x] (map-indexed vector (get-in state [hook k]))]
                            [[hook k j] x]))]
    {:state (:name state), :at where, :value x}))

(defn explain
  "The guards and actions of the FSM that aren't in the registry, as errors
  (`:tilakone.registry/unknown-guard`, `:tilakone.registry/unknown-action`),
  or `nil`."
  [fsm registry]
  (seq
   (for [[kind k type] [[:guards :guards ::unknown-guard] [:actions :actions ::unknown-action]]
         {:keys [state at value]} (uses fsm k)
         :when (not (entry registry kind value))]
     {:type    type
      :message (str "state " (pr-str state) " uses " (name kind) " " (pr-str value) ", not in the registry")
      :state   state
      :at      at})))

(defn options
  "The `:guard?` and `:action!` options of `tilakone.core/compile` for the
  registry."
  [registry]
  {:guard?  (guard? registry)
   :action! (action! registry)})

(defn compile
  "Compiles the FSM with the registry's `:guard?` and `:action!`, see
  `tilakone.core/compile`. Throws `:tilakone.core/invalid-fsm` with the
  `:errors` if the FSM uses guards or actions that aren't in the registry.
  Takes the other options of `tilakone.core/compile`, e.g. `:validation`."
  ([fsm registry] (compile fsm registry nil))
  ([fsm registry options]
   (when-let [errors (explain fsm registry)]
     (v/throw-invalid! errors))
   (tk/compile fsm (merge options (tilakone.registry/options registry)))))
