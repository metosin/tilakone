# tilakone

Minimalistic finite state machine (FSM) in Clojure.

Status: maintained again, preparing a new release.

> [!WARNING]
> This README documents **unreleased** changes on the default branch. The latest
> release on Clojars, `0.0.4`, has a different API, and the examples below won't
> work with it. **Using 0.0.4? See [README-0.0.4.md](README-0.0.4.md).** See
> [CHANGELOG.md](CHANGELOG.md) for the differences. The next release, which brings
> tilakone back to maintained status, will be a new major version (likely `0.2.0` or
> `1.0.0`).

> **Tilakone (_eng._ State machine)**
> 
> Noun
>  
>   state machine (plural state machines)
>  
>      (computing theory) A formalism for describing computation, consisting of a set of 
>      states and a transition function describing when to move from one state to another.
>
>    _source: [wiktionary.org](https://en.wiktionary.org/wiki/state_machine)_

[![Clojars Project](https://img.shields.io/clojars/v/metosin/tilakone.svg)](https://clojars.org/metosin/tilakone)
[![testsuite](https://github.com/metosin/tilakone/actions/workflows/tests.yml/badge.svg)](https://github.com/metosin/tilakone/actions/workflows/tests.yml)

## Usage

Tested with Clojure `1.12` on Java 11, 17, 21 and 25. The core also compiles with ClojureScript.

The next version isn't released yet. To try it, install it to your local Maven
repository with `./scripts/lein-modules install`.

All bundled:

```clj
[metosin/tilakone "1.0.0-SNAPSHOT"]
```

Optionally, the modules can be required separately:

```clj
[metosin/tilakone.core "1.0.0-SNAPSHOT"]
[metosin/tilakone.schema "1.0.0-SNAPSHOT"]  ; Prismatic Schema for the FSM shape
[metosin/tilakone.malli "1.0.0-SNAPSHOT"]   ; Malli schemas for the FSM shape
```

`metosin/tilakone` bundles the core and the Schema module; the Malli module is
added separately.

## Intro

In _tilakone_ the whole state machine is plain data: states, transitions,
guards and actions. There are no macros, and the guards and actions are data
too: your `:guard?` and `:action!` functions decide what they mean. So a state
machine can be stored in a database (e.g. a different process per customer),
sent over the wire, validated, or drawn as a diagram.

```clj
(require '[tilakone.core :as tk])

(def document
  {:states  [{:name        :draft
              :transitions [{:on :submit, :to :submitted
                             :guards [:has-title?], :actions [:mark-submitted]}]}
             {:name        :submitted
              :transitions [{:on :approve, :to :approved}
                            {:on :reject, :to :draft}]}
             {:name        :approved
              :transitions []}]
   :guard?  (fn [{:keys [guard]} doc]
              (case guard
                :has-title? (some? (:title doc))))
   :action! (fn [{:keys [action]} doc]
              (case action
                :mark-submitted (assoc doc :submitted? true)))
   :state   :draft
   :value   {:title "Quarterly report"}})

(-> document
    (tk/apply-signal :submit)
    (tk/apply-signal :approve)
    (select-keys [:state :value]))
;=> {:state :approved, :value {:title "Quarterly report", :submitted? true}}

; Would :submit be allowed for a document without a title?
(tk/transfers-to (assoc document :value {}) :submit)
;=> nil
```

- `:states` are the states and their transitions. A transition moves to the
  state in `:to` when the signal matches `:on`; without `:to` it stays in the
  current state. `tk/_` as `:on` matches any signal.
- `:state` is the current state, and `:value` is your application data, any
  Clojure value.
- `tk/apply-signal` returns the FSM with the new `:state`, and the `:value` as
  updated by the actions. A signal that has no matching transition, or whose
  transitions the guards reject, throws an `ex-info`.

More examples are in [examples/](examples/example).

## Compiling

All functions accept the FSM as plain data. If you apply many signals or run
many queries on the same machine, compile it once with `tk/compile`:

```clj
;; e.g. a definition stored in a database, as data:
(def machine
  (tk/compile (load-definition db)
              {:guard?  guard?      ; the functions are added to the FSM
               :action! action!}))

;; and an entity's state:
(tk/apply-signal (merge machine {:state :draft, :value entity}) :submit)
```

The compiled FSM is the same map, so it prints, compares and stores like the
uncompiled one. It stays compiled when `:state` or `:value` change, and
`apply-signal` returns a compiled FSM.

`apply-signal`, `apply-guards` and `transfers-to` also take the options of
`tk/compile` as an optional last argument, e.g.
`(tk/apply-signal fsm :submit {:guard? guard?, :action! action!})`.

## Validation

`tk/explain` checks that the parts of an FSM fit together, and returns a seq of
errors, or `nil` (`tk/validate` returns `true` or `false`): duplicate state
names, transitions to undefined states, and an undefined current state. It
checks only the data, so a definition loaded from a database can be checked
before the `:guard?` and `:action!` functions are attached. Running a guard or
action without its function throws `:tilakone.core/missing-guard-fn` or
`:tilakone.core/missing-action-fn`.

```clj
(tk/explain {:states [{:name :a, :transitions [{:on :x, :to :b}]}]})
;=> ({:type       :tilakone.core/unknown-target-state
;     :message    "state [:a] has transition [on :x] to unknown state [:b]"
;     :state      :a
;     :to         :b
;     :transition {:on :x, :to :b}})
```

`tk/compile`, and so every function given an uncompiled FSM, throws an
`ex-info` with `:type` `:tilakone.core/invalid-fsm` and the same `:errors` if
the FSM is invalid.

The shape of the data (which keys, which types) can be checked with the
optional schema modules, `tilakone.malli` (Malli) or `tilakone.schema`
(Prismatic Schema). The core doesn't depend on either. Like reitit coercion,
their `create` returns a validation for the `:validation` option. Its errors
are reported first, and its fast validator is used, with the explainer only
when the FSM is invalid:

```clj
(require '[tilakone.malli :as tkm])

(def validation (tkm/create))

;; e.g. before storing a definition: errors as data
(tk/explain definition {:validation validation})

;; when loading it: throws if it's invalid
(tk/compile definition {:guard?     guard?
                        :action!    action!
                        :validation validation})
```

By default the schemas accept any value, guards, actions, state names and
signals, as those are your data. Describe them with the options of `create`,
e.g. to catch a misspelled guard in a stored definition:

```clj
(def validation
  (tkm/create {:value  [:map [:title :string]]
               :guard  [:enum :has-title?]
               :action [:enum :mark-submitted :notify-reviewer]
               :state  [:enum :draft :submitted :approved]
               :signal [:enum :submit :approve :reject]}))

(tk/explain definition {:validation validation})
;=> ({:type          :tilakone.core/schema-error
;     :message       "FSM does not match schema"
;     :schema-errors {:states [{:transitions [{:guards [["should be :has-title?"]]}]}]}
;     ...})
```

As Malli schemas are data, these options can be stored together with the
definition, e.g. per customer in a database, and given to `create` when
loading it. `tkm/fsm-schema` returns the whole FSM schema built from the same
options, and `(tkm/create {:schema ...})` takes a ready-made one.

`tilakone.schema/create` takes the same options as Prismatic schemas, which are
code, so they can't be stored as data.

For a one-off check, `:validation` can also be a plain function of the FSM
that returns a seq of errors (maps with `:type` and `:message`) or `nil`.

## Guards and actions

Transitions, and the `:enter`, `:leave` and `:stay` of a state, can have
`:guards` and `:actions`. They are data too: tilakone calls the `:guard?` and
`:action!` functions of the FSM with them.

```clj
{:guard?  (fn [{:keys [signal guard] :as fsm} value] ... truthy/falsey)
 :action! (fn [{:keys [signal action] :as fsm} value] ... new-value)}
```

- The first argument is the FSM (without `:value`), with the `:signal` and the
  `:guard` or `:action` being run.
- The second argument is the current value. Guards return truthy to allow the
  transition, actions return the new value.
- Your application data lives under `:value`, so it never mixes with tilakone's
  own keys.

If no transition matches the signal, or guards reject every matching
transition, `apply-signal` throws an `ex-info` with `:type`
`:tilakone.core/missing-transition` or `:tilakone.core/rejected-by-guard`.

## Compared to reduce-fsm

[cdorrat/reduce-fsm](https://github.com/cdorrat/reduce-fsm) is an excellent,
older and more widely used FSM library. It defines the FSM with macros, and
actions are functions:

```clj
(fsm/defsm count-ab
  [[:start
    \a -> :found-a]
   [:found-a
    \a -> :found-a
    \b -> {:action inc-val} :start
    _ -> :start]])

(map (partial count-ab 0) ["abaaabc" "aaacb" "bbbcab"])
;=> (2 0 1)
```

The same with tilakone (from [examples/](examples/example/count_ab_example.clj)):

```clj
(def count-ab
  {:states  [{:name        :start
              :transitions [{:on \a, :to :found-a}
                            {:on tk/_}]}
             {:name        :found-a
              :transitions [{:on \a}
                            {:on \b, :to :start, :actions [:inc-val]}
                            {:on tk/_, :to :start}]}]
   :action! (fn [{:keys [action]} value]
              (case action
                :inc-val (inc value)))
   :state   :start
   :value   0})

(->> ["abaaabc" "aaacb" "bbbcab"]
     (map (partial reduce tk/apply-signal count-ab))
     (map :value))
;=> (2 0 1)
```

- reduce-fsm stays in the current state when no transition matches the signal;
  tilakone treats that as an error. That's why the tilakone version has the
  extra `{:on tk/_}` transition in `:start`.
- reduce-fsm machines are code, so they are less suitable if you need to
  serialize, store or generate them. Tilakone machines are pure data.
- reduce-fsm has more features and may be faster; tilakone is smaller and has
  no macros.

## Status

Tilakone is being brought back to maintained status. The plans for the next
release are in the
[Next major release](https://github.com/metosin/tilakone/milestone/1)
milestone.

## License

Copyright &copy; 2019 [Metosin Oy](https://www.metosin.fi/)

Distributed under the Eclipse Public License, the same as Clojure.
