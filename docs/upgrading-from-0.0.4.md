# Upgrading from 0.0.4

1.0.0-alpha1 is a new API: almost every function changed. This guide covers
the code changes first, then the data you may have stored with 0.0.4: state
machine definitions, and the current state of your entities. The
[CHANGELOG](../CHANGELOG.md) lists every change, and
[README-0.0.4.md](../README-0.0.4.md) documents the old API.

If you used the unreleased `master` from before the rewrite, the same steps
apply, with fewer changes: the machine had no `::tk/process` key to unwrap, the
state was already at the top level as `::tk/state`, `match?` already worked
like the new API, only with qualified keys, and `apply-guards` returned
`[transition guard-results]` tuples instead of maps.
`guard?` and `action!` took one argument, the machine, with the signal and the
guard or action under `::tk/signal`, `::tk/guard` and `::tk/action`.

## Dependencies

1.0 is a single artifact, `metosin/tilakone`, without dependencies. Replace
`metosin/tilakone.core` and `metosin/tilakone.schema` with it: they stay at
0.0.4, and with either of them on the classpath too, the old and the new
namespaces would collide. `tilakone.schema` needs `prismatic/schema`, which
you now add yourself.

1.0 isn't released yet, so use it as a git dependency in `deps.edn`, with the
SHA of the commit you want, or install it locally with `lein install` (see
[Usage](../README.md#usage)):

<!-- :test-doc-blocks/skip -->
```clj
io.github.metosin/tilakone {:git/sha "..."}
prismatic/schema {:mvn/version "1.4.2"}   ; if you use tilakone.schema
```

Check that no other dependency brings the 0.0.4 artifacts, e.g. with
`lein deps :tree` or `clj -X:deps tree`.

## Code

In 0.0.4 the machine, the "process", held everything: the states, the functions,
the current state and your data. Now the machine is only the definition, and the
current state lives in your own data, the value:

```clj
(require '[tilakone.core :as tk :refer [_]])

(def count-ab
  (tk/compile
    {:states  [{:name        :start
                :transitions [{:on \a, :to :found-a}
                              {:on _}]}
               {:name        :found-a
                :transitions [{:on \a}
                              {:on \b, :to :start, :actions [:inc-val]}
                              {:on _, :to :start}]}]
     :action! (fn [{:keys [action]} value]
                (case action
                  :inc-val (update value :count inc)))}))

(->> ["abaaabc" "aaacb" "bbbcab"]
     (map #(reduce (fn [value signal] (tk/apply-signal count-ab value signal))
                   {:state :start, :count 0}
                   %))
     (map :count))
;; => (2 0 1)
```

The definition is still plain data, so you can keep storing it in a
database: in a table of its own, or in the same entity as the state. Load
it, compile it and pass the entity as the value:

```clj
(def entity
  {:machine   {:states [{:name :start, :transitions [{:on :go, :to :done}]}
                    {:name :done}]}
   :state :start})

(tk/apply-signal (tk/compile (:machine entity)) entity :go)
;; => {:machine   {:states [{:name :start, :transitions [{:on :go, :to :done}]}
;;                      {:name :done}]}
;;     :state :done}
```

The actions get the whole entity, the definition included. `tk/compile`
validates the definition, so with many signals, keep the compiled machine
around, e.g. cached by the definition's id, rather than compiling it for every
signal.

| 0.0.4 | 1.0.0-alpha1 |
|---|---|
| `:tilakone.core/states`, `::tk/name`, `::tk/transitions`, ... | Plain keys: `:states`, `:name`, `:desc`, `:transitions`, `:on`, `:to`, `:guards`, `:actions`, `:enter`, `:leave`, `:stay`, `:match?`, `:guard?`, `:action!`. The any-signal marker `_` is still `:tilakone.core/_`. |
| `(tk/apply-signal process signal)` returns the process | `(tk/apply-signal machine value signal)` returns the value, updated by the actions and with the new state |
| The current state in the process, `::tk/state` | The current state in the value, `:state` by default; see the `:state-path`, `:get-state` and `:set-state` options |
| `::tk/guard?`: `(fn [{::tk/keys [process signal guard]}] ...)` | `:guard?`: `(fn [{:keys [signal guard]} value] ...)` |
| `::tk/action!` returns the context, with the updated `::tk/process` | `:action!`: `(fn [{:keys [signal action]} value] ...)` returns the new value |
| `::tk/match?`: `(fn [{::tk/keys [signal on]}] ...)` | `:match?`: `(fn [signal on] ...)` |
| `tk/apply-guards` returns `[transition guard-errors]`, only the rejecting guards | `tk/apply-guards` returns a map per transition, `{:transition :source :allow? :guard-results}`, with every guard's result: `:allow?`, `:guard` and `:result` |
| Errors: `{::tk/type ::tk/error, ::tk/error ::tk/missing-transition, ...}` | Errors: `{:type ::tk/missing-transition, :state ..., :signal ...}`, and `::tk/rejected-by-guard` |
| A guard that throws an `ex-info` (in ClojureScript, any error) rejects the transition | An exception thrown by a guard propagates to the caller |
| The machine is used as it is | Compile a definition once with `tk/compile`, and check it with `tk/explain` |

The guards and actions run as before for a machine without substates: a
transition to another state runs the `:leave` guards and actions of the
current state, then the transition's own, then the `:enter` ones of the next
state. A transition that stays in the state runs the transition's own, then
the `:stay` ones. The first transition that matches the signal and whose
guards allow it is taken.

## Stored data

The values that end up in a database don't change: state names, the `:on`
of transitions (your signals), and your guards and actions are all the same
data. What changes are the keys around them.

### Definitions

A definition stored as EDN, e.g. to edit machines without a deploy, has the
`:tilakone.core/*` keys. Rename them to plain keys:

```clj
(require '[clojure.set :as set]
         '[clojure.walk :as walk])

(def renamed-keys
  (into {}
        (map (fn [k] [(keyword "tilakone.core" (name k)) k]))
        [:states :name :desc :transitions :on :to :guards :actions :enter :leave :stay]))

(defn migrate-definition
  "A 0.0.4 definition with plain keys. Namespaces your own :id, as tilakone
  reports unknown plain keys, and drops the current state, which isn't part of
  the definition anymore."
  [definition]
  (walk/postwalk (fn [x]
                   (if (map? x)
                     (set/rename-keys x renamed-keys)
                     x))
                 (-> definition
                     (dissoc :tilakone.core/state)
                     (set/rename-keys {:id :workflow/id}))))

(def stored-0-0-4
  {:id                    42
   :tilakone.core/state   :start
   :tilakone.core/states  [{:tilakone.core/name        :start
                            :tilakone.core/transitions [{:tilakone.core/on      :go
                                                         :tilakone.core/to      :done
                                                         :tilakone.core/actions [:notify]}]}
                           {:tilakone.core/name :done}]})

(migrate-definition stored-0-0-4)
;; => {:workflow/id 42
;;     :states      [{:name        :start
;;                    :transitions [{:on :go, :to :done, :actions [:notify]}]}
;;                   {:name :done}]}

(tk/explain (migrate-definition stored-0-0-4))
;; => nil
```

`migrate-definition` renames these keys in every map of the definition, also
inside your guards, actions and signals. That only matters if they use
`:tilakone.core/*` keys of their own.

The machine, its states and transitions can have only the keys tilakone uses,
so `tk/explain` reports a misspelled key instead of ignoring it. Namespace your
own keys, like the `:id` above: `:workflow/id`.

Either migrate the stored definitions in the same deploy as the upgrade, or
migrate each one as it's loaded, which also works while old and new
definitions are mixed:

```clj
(defn load-definition [stored]
  (if (contains? stored :tilakone.core/states)
    (migrate-definition stored)
    stored))
```

Run `tk/explain` on the result before storing it, or pass the definition to
`tk/compile`, which throws if it's invalid. With
`{:validation (tilakone.malli/create)}` it also catches a key the migration
missed.

### The current state of your entities

In 0.0.4 the process map held the current state next to your data, so a
stored entity looks like `{:tilakone.core/state :start, :count 0}`. There are
two ways to upgrade.

**Keep the data as it is.** Tell tilakone where the state is with
`:state-path`:

```clj
(def legacy-machine
  (tk/compile {:states [{:name :start, :transitions [{:on :go, :to :done}]}
                        {:name :done}]}
              {:state-path [:tilakone.core/state]}))

(tk/apply-signal legacy-machine {:tilakone.core/state :start, :count 0} :go)
;; => {:tilakone.core/state :done, :count 0}
```

The same works if your code copied the state into a key or column of its
own, e.g. `{:state-path [:status]}`. For a state stored in another form, read
and write it with the `:get-state` and `:set-state` options. These options go
to `tk/compile`, or into the machine map
(`(assoc machine :state-path [:status])`): `apply-signal` and the other runtime
functions take only `:guard?`, `:action!`, `:match?` and `:unhandled`.

**Or rename the key** in each stored entity, then use the default `:state`:

```clj
(set/rename-keys {:tilakone.core/state :start, :count 0}
                 {:tilakone.core/state :state})
;; => {:state :start, :count 0}
```

If you stored the whole process, the entities also have the definition keys,
`:tilakone.core/states` and the like. Drop them: the definition comes from
your code or its own table now. Otherwise they stay in the value, and the
actions see them as your data.

### Later changes to the definition

The current state is still just the state's name while the machine has no
substates. A state that gets substates later changes the shape of the stored
state, see [Storing the state](../README.md#storing-the-state).
