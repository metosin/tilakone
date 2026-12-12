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

The FSM is only the definition. The current state is in your own data, e.g.
the document the process is about:

```clj
(require '[tilakone.core :as tk])

(def document-fsm
  (tk/compile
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
                  :mark-submitted (assoc doc :submitted? true)))}))

(def doc {:id 1, :state :draft, :title "Quarterly report"})

(as-> doc doc
  (tk/apply-signal document-fsm doc :submit)
  (tk/apply-signal document-fsm doc :approve))
;=> {:id 1, :state :approved, :title "Quarterly report", :submitted? true}

; Would :submit be allowed for a document without a title?
(tk/transfers-to document-fsm (dissoc doc :title) :submit)
;=> nil
```

- `:states` are the states and their transitions. A transition moves to the
  state in `:to` when the signal matches `:on`; without `:to` it stays in the
  current state. `tk/_` as `:on` matches any signal.
- The value is your own data, any map, with the current state under `:state`.
  Use the `:state-path` option for another key or a path (`:status`,
  `[:workflow :state]`), or `:get-state` and `:set-state` functions.
- `tk/apply-signal` takes the FSM, the value and the signal, and returns the
  value as updated by the actions, with the new state. A signal that has no
  matching transition, or whose transitions the guards reject, throws an
  `ex-info`.

More examples are in [examples/](examples/example).
[document_workflow.clj](examples/example/document_workflow.clj) is a realistic
one: the FSM definitions and the documents they control both live in a
database, guards and actions are data with parameters, signals carry data (who
did it, a comment), each document follows the definition version it was created
with, a new version is checked against its stored Malli schema before it's
saved, and each state can require fields of the documents in it, with a schema
stored in the definition. Its schema stores a function (`{:dispatch first}`), which Malli evaluates
with [sci](https://github.com/babashka/sci), so it needs `org.babashka/sci` as a
dependency.

## Compiling

All functions accept the FSM as plain data. If you apply many signals or run
many queries with the same FSM, compile it once with `tk/compile`, e.g. when
loading it:

```clj
;; e.g. a definition stored in a database, as data:
(def document-fsm
  (tk/compile (load-definition db)
              {:guard?     guard?      ; the options are added to the FSM
               :action!    action!
               :state-path :status}))

(tk/apply-signal document-fsm document :submit)
```

The compiled FSM is the same map, so it prints, compares and stores like the
uncompiled one. An uncompiled FSM is compiled, and checked, on every call.

`apply-signal`, `apply-guards` and `transfers-to` also take the options of
`tk/compile` as an optional last argument, e.g.
`(tk/apply-signal fsm document :submit {:guard? guard?, :action! action!})`.

## Validation

`tk/explain` checks that the parts of an FSM fit together, and returns a seq of
errors, or `nil` (`tk/validate` returns `true` or `false`): duplicate state
names, and transitions to undefined states. It checks only the FSM, so a
definition loaded from a database can be checked before the `:guard?` and
`:action!` functions are attached. At runtime, a value whose current state
isn't defined throws `:tilakone.core/unknown-state`, and running a guard or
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

By default the schemas accept any guards, actions, state names and signals, as
those are your data. Describe them with the options of `create`, e.g. to catch
a misspelled guard in a stored definition:

```clj
(def validation
  (tkm/create {:guard  [:enum :has-title?]
               :action [:enum :mark-submitted :notify-reviewer]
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
{:guard?  (fn [{:keys [signal state transition to-state guard] :as fsm} value] ... truthy/falsey)
 :action! (fn [{:keys [signal state transition to-state action] :as fsm} value] ... new-value)}
```

- The first argument is the FSM, with the `:signal`, the name of the current
  `:state`, the `:transition` being taken and its target state as `:to-state`
  (the current state when the transition stays in it), and the `:guard` or
  `:action` being run. All guards and actions of a transition (the `:leave`,
  the transition's own, and the `:enter` or `:stay` ones) see the same
  transition.
- The second argument is the value. Guards return truthy to allow the
  transition, actions return the new value. After the actions, tilakone sets
  the new state in the value.

If no transition matches the signal, or guards reject every matching
transition, `apply-signal` throws an `ex-info` with `:type`
`:tilakone.core/missing-transition` or `:tilakone.core/rejected-by-guard`.

## Diagrams

As an FSM is data, it can be drawn. Like `malli.dot` and `malli.plantuml`, these
return the diagram as a string in each format:

- `tilakone.dot/transform`: [Graphviz](https://graphviz.org/) DOT, e.g. for
  `dot -Tsvg`
- `tilakone.plantuml/transform`: [PlantUML](https://plantuml.com/state-diagram)
- `tilakone.mermaid/transform`: [Mermaid](https://mermaid.js.org/syntax/stateDiagram.html),
  which GitHub and many other tools render in Markdown

```clj
(require '[tilakone.mermaid :as mermaid])

(println (mermaid/transform document-fsm {:value doc}))
```

```mermaid
stateDiagram-v2
  state "draft" as s0
  state "submitted" as s1
  state "approved" as s2
  s0 --> s1 : submit [has-title?] / mark-submitted
  s1 --> s2 : approve
  s1 --> s0 : reject
  classDef current stroke:#f0a030,stroke-width:4px
  class s0 current
```

Options: `:value` highlights the value's current state, `:guards?`,
`:actions?` and `:desc?` hide parts, and `:label` turns state names, signals,
guards and actions into text, e.g. `{:type :notify, :to :reviewer}` into
`notify reviewer`.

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
                :inc-val (update value :count inc)))})

(->> ["abaaabc" "aaacb" "bbbcab"]
     (map (partial reduce #(tk/apply-signal count-ab %1 %2) {:state :start, :count 0}))
     (map :count))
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
