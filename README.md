# tilakone

Simple finite state machines (FSM) and [statecharts](https://statecharts.dev/) in Clojure.

The machine is plain data, the current state lives in your own data, and
what the guards and actions mean is up to your functions. Tilakone has no
event loop and no runtime of its own: a signal goes in, a new value
comes out. It's built with the learnings from
[Malli](https://github.com/metosin/malli) and
[Reitit](https://github.com/metosin/reitit): definitions as data, compiled
once for speed, and validated with schemas.

Start with a flat FSM; add [substates and parallel states](#statecharts)
when the process needs them.

Status: maintained again, preparing a new release.

> [!WARNING]
> This README documents **unreleased** changes on the default branch. The latest
> release on Clojars, `0.0.4`, has a different API, and the examples below won't
> work with it. **Using 0.0.4? See [README-0.0.4.md](README-0.0.4.md).** To upgrade,
> including data stored with 0.0.4, see
> [docs/upgrading-from-0.0.4.md](docs/upgrading-from-0.0.4.md). The next release, which brings
> tilakone back to maintained status, will be `1.0.0-alpha1`: an alpha, so the API, mainly
> the statechart semantics, can still change based on use.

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

Tested with Clojure `1.12` on Java 11, 17, 21 and 25. Also tested with ClojureScript and on
[babashka](https://babashka.org) (`bb test`).

The next version isn't released yet. To try it, use it as a git dependency in
`deps.edn`, with the SHA of the commit you want:

<!-- :test-doc-blocks/skip -->
```clj
io.github.metosin/tilakone {:git/sha "..."}
```

Or install it to your local Maven repository with `lein install`:

<!-- :test-doc-blocks/skip -->
```clj
[metosin/tilakone "1.0.0-alpha1-SNAPSHOT"]
```

It has no dependencies. To check the shape of machines with schemas, add the
schema library you use; tilakone is tested with these versions:

<!-- :test-doc-blocks/skip -->
```clj
[metosin/malli "0.20.4"]      ; for tilakone.malli
[prismatic/schema "1.4.2"]    ; for tilakone.schema
```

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
;; => {:id 1, :state :approved, :title "Quarterly report", :submitted? true}

; Would :submit be allowed for a document without a title?
(tk/transfers-to document-fsm (dissoc doc :title) :submit)
;; => nil
```

- `:states` are the states and their transitions. A transition moves to the
  state in `:to` when the signal matches `:on`; without `:to` it stays in the
  current state. `tk/_` as `:on` matches any signal. A state can have its own
  `:states`, see [Statecharts](#statecharts).
- The value is your own data, any map, with the current state under `:state`.
  Use the `:state-path` key or `tk/compile` option for another key or a path (`:status`,
  `[:workflow :state]`), or `:get-state` and `:set-state` functions
  (`(fn [machine value] state)`, `(fn [machine value state] value)`) to store it
  another way, e.g. as a string.
- `tk/apply-signal` takes the machine, the value and the signal, and returns the
  value as updated by the actions, with the new state. A signal that has no
  matching transition, or whose transitions the guards reject, throws an
  `ex-info`.

More examples are in [examples/](examples/example):

- [document_workflow.clj](examples/example/document_workflow.clj): the machine
  definitions and the documents they control both live in a database. Each
  definition describes its own guards, actions, signals and documents with
  Malli schemas, and the compiled machine checks them. Guards and actions are
  data with parameters, signals carry data (who did it, a comment), each
  document follows the definition version it was created with and keeps a
  history, and a user is offered only the actions allowed for them. Its guard
  schema stores a function (`{:dispatch first}`), so it needs
  `org.babashka/sci`.
- [order_fulfillment.clj](examples/example/order_fulfillment.clj): a sales
  order process with variants per customer, built from a default process, and
  signals from other systems (payment, warehouse, carrier).
- [insurance_claim.clj](examples/example/insurance_claim.clj): an insurance
  claim as a statechart, see [Statecharts](#statecharts).
- [split_order.clj](examples/example/split_order.clj): an order split into
  suborders, one per contractor, so their number varies: each suborder is a
  value with a machine of its own, not a region. The order's actions ask for
  suborders to be created or cancelled, a small coordinator applies them in
  the same transaction and tells the order each suborder's new status, a
  projection of its state, and the order takes that signal in every state,
  final ones included. Its generative test sends random allowed signals and
  checks the invariants after each.
- [re_frame_contacts.cljc](examples/example/re_frame_contacts.cljc): a
  contact list in a [re-frame](https://github.com/day8/re-frame) app, where
  each contact is edited in a form of its own, so many forms are in app-db
  at once. One machine runs them all: its value is the effects map with the
  contact's id, `:get-state` and `:set-state` find the contact's state by the
  id, and the actions add effects (the save request, a timer). The guards
  see the whole app-db, e.g. to check that an email is unique among the
  contacts. Signals a form doesn't take now are ignored
  (`:unhandled :ignore`), old responses and timers are dropped by their id,
  and subscriptions ask the machine which inputs and buttons to enable.

Where to put guards and side effects, on the transitions or in your own
code, and how to store machines as data: see
[docs/design-notes.md](docs/design-notes.md).

## Compiling

All functions accept the machine as plain data. If you apply many signals or run
many queries with the same machine, compile it once with `tk/compile`, e.g. when
loading it:

<!-- :test-doc-blocks/skip -->
```clj
;; e.g. a definition stored in a database, as data:
(def document-fsm
  (tk/compile (load-definition db)
              {:guard?     guard?      ; the options are added to the machine
               :action!    action!
               :state-path :status}))

(tk/apply-signal document-fsm document :submit)
```

An uncompiled machine is compiled, and checked, on every call, and that costs
more than the signal itself: in the benchmarks (`lein perf`), a signal to a
50-state machine takes about 20 µs compiled and 300 µs uncompiled, and to a
200-state machine checked with `tilakone.malli/create`, 23 µs compiled and
1.4 ms uncompiled, 60 times as long. The cost grows with the size of the machine
and its validation.

The compiled machine is the same map, with the options added, so it prints,
compares and stores like the uncompiled one. The compiled data is kept in its
metadata, only as a cache: storing the machine in a database and reading it
back, `(into {} machine)`, or serializing it drops it, and the machine is
compiled again on each call, with the same behaviour, as the options,
`:validation` included, are in the map. Changing its `:states` (e.g. with
`tk/assoc-state`), its `:initial`, `:validation` or schemas, or how the state is
read makes it stale, so it's checked and compiled again. Compile the machine
after loading it, and keep the compiled one.

`apply-signal`, `transition`, `apply-guards`, `transfers-to`,
`explain-signal` and `allowed-signals` take the runtime options as an optional last argument:
`:guard?`, `:action!`, `:match?` and `:unhandled`, e.g.
`(tk/apply-signal machine document :submit {:guard? guard?, :action! action!})`.
They don't change what the machine is compiled from, so they cost nothing, also
when they're built anew for each call, e.g. with
`(registry/runtime-options registry)` in a request handler. The other options,
`:validation`, `:state-path`, `:get-state` and `:set-state`, change how the
machine is checked or how the state is read: give them to `tk/compile` once, or
put them in the machine. The runtime functions throw
`:tilakone.core/compile-only-option` for them.

## Validation

`tk/explain` checks that the parts of a machine fit together, and returns a seq
of errors, or `nil` (`tk/validate` returns `true` or `false`): duplicate state
names, transitions to undefined states, and the structure of substates (see
[Statecharts](#statecharts)). It checks only the machine, so a
definition loaded from a database can be checked before the `:guard?` and
`:action!` functions are attached. At runtime, a value whose current state
isn't defined throws `:tilakone.core/unknown-state`, and running a guard or
action without its function throws `:tilakone.core/missing-guard-fn` or
`:tilakone.core/missing-action-fn`.

```clj
(tk/explain {:states [{:name :a, :transitions [{:on :x, :to :b}]}]})
;; => ({:type       :tilakone.core/unknown-target-state
;     :message    "state [:a] has transition [on :x] to unknown state [:b]"
;     :state      :a
;     :to         :b
;     :transition {:on :x, :to :b}})
```

The machine, its states and transitions can have only the keys tilakone uses,
so a misspelled key isn't silently ignored: a transition with `:too` instead of
`:to` would otherwise stay in its state. Your own keys, e.g. for a UI, must be
namespaced, like `:ui/color`, which also leaves the plain keys free for the
keys tilakone adds later:

```clj
(->> (tk/explain {:states [{:name :a, :transitions [{:on :x, :too :a}]}]})
     (map (juxt :type :keys)))
;; => ([:tilakone.core/unknown-key [:too]])

(tk/explain {:states [{:name :a, :ui/color "grey", :transitions [{:on :x, :ui/button "Go"}]}]})
;; => nil
```

`tk/compile`, and so every function given an uncompiled machine, throws an
`ex-info` with `:type` `:tilakone.core/invalid-machine` and the same `:errors`
if the machine is invalid.

A value of the wrong kind is reported too, e.g. `:enter [:notify]` instead of
`:enter {:actions [:notify]}`, which would run nothing: nothing in a definition
is silently ignored. The types of the values, e.g. that a `:desc` is a string,
and your own data can be checked with the optional schema namespaces, `tilakone.malli` (Malli) or `tilakone.schema`
(Prismatic Schema). Tilakone doesn't depend on either: add the one you use. Like reitit coercion,
their `create` returns a validation for the `:validation` option. Its errors
are reported first, and its fast validator is used, with the explainer only
when the machine is invalid:

<!-- :test-doc-blocks/skip -->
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

### The machine describes its own data

Guards, actions, signals and values are your data. A machine can describe them
with schemas, as part of the definition:

<!-- :test-doc-blocks/skip -->
```clj
{:guard-schema  [:enum :has-title?]
 :action-schema [:enum :mark-submitted :notify-reviewer]
 :signal-schema [:map [:type [:enum :submit :approve :reject]] [:by :string]]
 :value-schema  [:map [:title :string]]
 :states        [{:name :draft, ...}
                 {:name         :in-review
                  :value-schema [:map [:amount pos-int?]]   ; on top of the machine's :value-schema
                  ...}]}
```

- `:guard-schema` and `:action-schema` are checked with the machine, e.g. to
  catch a misspelled guard in a stored definition.
- `:signal-schema` and `:value-schema` are checked at runtime by a machine
  compiled with the `:validation`: a signal that doesn't match throws
  `:tilakone.core/invalid-signal` (and isn't allowed by `transfers-to`), and
  `apply-signal` never returns a value that doesn't match its new state's
  schema: it throws `:tilakone.core/invalid-value`. A state's own
  `:value-schema` is merged on top of the machine's: what a value must have in
  that state. `tkm/value-schema` returns the whole value schema, a `:multi`
  on the value's state.

As Malli schemas are data, they're stored with the definition, e.g. per
customer in a database. `create` takes defaults for them, e.g.
`(tkm/create {:value-schema Document})` for a base schema in code. In stored
schemas, Malli predicates are symbols (`'pos-int?`), and a function like
`{:dispatch first}` needs [sci](https://github.com/babashka/sci) on the
classpath.

`tilakone.schema/create` does the same with Prismatic schemas, which are code,
so such definitions can't be stored as data.

For a one-off check, `:validation` can also be a plain function of the machine
that returns a seq of errors (maps with `:type` and `:message`) or `nil`.

## Guards and actions

Transitions, and the `:enter`, `:leave` and `:stay` of a state, can have
`:guards` and `:actions`. They are data too: tilakone calls the `:guard?` and
`:action!` functions of the machine with them.

<!-- :test-doc-blocks/skip -->
```clj
{:guard?  (fn [{:keys [signal state transition to-state guard machine] :as ctx} value] ... truthy/falsey)
 :action! (fn [{:keys [signal state transition to-state action machine] :as ctx} value] ... new-value)}
```

- The first argument is the context of the call, a map with the `:signal`, the
  name of the current `:state`, the `:transition` being taken and its target state as `:to-state`
  (the current state when the transition stays in it), and the `:guard` or
  `:action` being run. All guards and actions of a transition (the `:leave`,
  the transition's own, and the `:enter` or `:stay` ones) see the same
  transition. With [substates](#statecharts), `:state` is the innermost
  state the transition was found from, `:source` the state whose transition
  it is (e.g. a parent's), and `:active` the set of all active states,
  parents included: for the signal's transitions as they were before the
  signal, and for an [eventless](#eventless-transitions) step as the step
  before it left them. The value's own state is written only after the last
  step, so read the states from the context, not the value. `tk/explain-signal`
  calls them with `:dry-run? true`, as it throws the new value away. The
  machine is under `:machine`, so its own keys never collide with the
  context's.
- The second argument is the value. Guards return truthy to allow the
  transition, actions return the new value. After the actions, tilakone sets
  the new state in the value. An action that returns `nil` for a value that
  isn't `nil` throws `:tilakone.core/invalid-action-result`, as the value
  would be lost: after a side effect, return the value,
  `(do (send-email! doc) doc)`.
- An exception thrown by a guard or action propagates to the caller, the
  same way on the JVM and in ClojureScript. A guard that fails, e.g. because
  its database is down, is an error, not a rejected transition.

If no transition matches the signal, or guards reject every matching
transition, `apply-signal` throws an `ex-info` with `:type`
`:tilakone.core/missing-transition` or `:tilakone.core/rejected-by-guard`.

Where such signals are expected, e.g. in a UI with double clicks and
responses that arrive late, compile the machine with `:unhandled :ignore`:
`apply-signal` then returns the value unchanged, and `tk/transition`
returns `nil`.

```clj
(tk/apply-signal (tk/compile document-fsm {:unhandled :ignore}) doc :approve)
;; => {:id 1, :state :draft, :title "Quarterly report"}
```

### Timers and late signals

tilakone has no clock: a timer is a signal that a scheduled job sends later.
E.g. an action adds a message to the value, which you save with the state,
and a job reads it and sends the signal when it's due:

<!-- :test-doc-blocks/skip -->
```clj
:action! (fn [{:keys [action]} doc]
           (case action
             :schedule-reminder (update doc :outbox conj {:signal :remind, :after "PT4H"})))
```

A timer fires late by nature: by then the value may be in a state that
doesn't take the signal. Give `:unhandled :ignore` as a runtime option to the
calls that send timer signals, and keep the default `:throw` for signals from
users and other systems, where an unhandled signal is a bug:

```clj
(tk/apply-signal document-fsm doc :remind {:unhandled :ignore})
;; => {:id 1, :state :draft, :title "Quarterly report"}
```

### Guards and actions by name

`tilakone.registry` is an optional helper for the usual case: each guard and
action has a name, and a function that implements it. The registry maps the
names to entries, each with a `:fn`, and optional `:desc` and `:schema`:

```clj
(require '[tilakone.registry :as registry])

(def guards-and-actions
  {:guards  {:has-role        {:desc "The user who sent the signal has the role"
                               :fn   (fn [{[_ role] :guard, :keys [signal]} _doc]
                                       (contains? (:roles signal) role))}}
   :actions {:record-approver {:fn (fn [{:keys [signal]} doc]
                                     (assoc doc :approved-by (:user signal)))}}})

(def review-definition
  {:states [{:name        :in-review
             :transitions [{:on      :approve, :to :approved
                            :guards  [[:has-role :reviewer]]
                            :actions [:record-approver]}]}
            {:name :approved}]})

(def review-process
  (registry/compile review-definition guards-and-actions
                    {:match? (fn [signal on] (= (:type signal) on))}))

(tk/apply-signal review-process {:state :in-review}
                 {:type :approve, :user "Ann", :roles #{:reviewer}})
;; => {:state :approved, :approved-by "Ann"}
```

- The registry only needs the name of a guard or action, so they can look
  like anything: a keyword (`:has-title?`), a vector with parameters
  (`[:has-role :reviewer]`) or a map (`{:type :has-role, :role :reviewer}`).
  `registry/default-dispatch` takes the keyword, the first item or the
  `:type`; give your own with `:dispatch`, or `:guard-dispatch` and
  `:action-dispatch`.
- `registry/compile` compiles the machine with `:guard?` and `:action!` that
  call the entries, and checks that the machine uses only guards and actions in
  the registry. It takes the other options of `tk/compile`. The compiled machine
  has the functions, so the runtime functions need no options. For a registry
  built for each call, `registry/runtime-options` gives the runtime options.
- `registry/validation` does the same check as a `:validation`, e.g. to check
  a definition before saving it:

```clj
(tk/explain (assoc-in review-definition [:states 0 :transitions 0 :guards] [[:has-roel :reviewer]])
            {:validation (registry/validation guards-and-actions)})
;; => ({:type    :tilakone.registry/unknown-guard
;;      :message "state :in-review uses guards [:has-roel :reviewer], not in the registry"
;;      :state   :in-review
;;      :at      [:transitions 0 :guards 0]})
```

An entry's `:schema` describes the whole guard or action, e.g.
`[:tuple [:= :has-role] [:enum :author :reviewer]]`, and
`tilakone.malli/registry-schemas` builds the machine's `:guard-schema` and
`:action-schema` from them, to also check the parameters:
`(registry/compile machine registry {:validation (tkm/create (tkm/registry-schemas registry))})`.
[order_fulfillment.clj](examples/example/order_fulfillment.clj) uses a
registry this way.

## Transitions, queries and variants

- `tk/transition` applies a signal like `apply-signal`, and returns what
  happened: `{:value … :signal … :from … :to … :transition …}`, e.g. to record
  it in the value's history.
- `tk/current-transitions` returns the transitions of the value's current state.
- `tk/allowed-signals` returns the given signals that would be allowed now,
  e.g. to decide which buttons to show a user:
  `(tk/allowed-signals machine doc [{:type :approve, :by user} {:type :reject, :by user}])`.
  Like `tk/transfers-to`, it only runs the guards (and the `:signal-schema`
  check), so the signals can be incomplete, e.g. before the user has filled
  in a form: see [Which signals to offer](#which-signals-to-offer).
- `tk/explain-signal` returns `nil` if a signal would be applied, or why not:
  the ex-data `tk/transition` would throw. It runs the actions and checks the
  new value, so it also catches a value its new state's `:value-schema`
  rejects, which the guards-only queries don't. It runs every guard of a
  rejected transition and reports all that rejected it, e.g. to show a user
  every unmet condition. The guards and actions get `:dry-run? true`, so an
  action with side effects can skip them.
  E.g. the guards that rejected each transition:

  ```clj
  (tk/explain-signal document-fsm (dissoc doc :title) :submit)
  ;; => {:type        :tilakone.core/rejected-by-guard
  ;;     :state       :draft
  ;;     :states      [:draft]
  ;;     :signal      :submit
  ;;     :transitions [{:allow?             false
  ;;                    :transition         {:on :submit, :to :submitted, :guards [:has-title?], :actions [:mark-submitted]}
  ;;                    :rejected-by-guards [{:allow? false, :guard :has-title?, :result false}]}]}

  (->> (tk/explain-signal document-fsm (dissoc doc :title) :submit)
       :transitions
       (mapcat :rejected-by-guards)
       (map :guard))
  ;; => (:has-title?)
  ```
- `tk/assoc-state`, `tk/update-state`, `tk/remove-states` and
  `tk/merge-states` build variants of a definition, e.g. a customer's version
  of a default process. States stay in order, and a variant is checked like
  any machine when it's compiled.

[order_fulfillment.clj](examples/example/order_fulfillment.clj) builds
per-customer variants of a sales order process, with signals from other
systems (payment, warehouse, carrier).

### Which signals to offer

`tk/allowed-signals` runs the guards on the candidate signals you give it.
With the runtime checks of a `:validation`, a candidate must first match the
machine's `:signal-schema`, which can't be turned off per call: make the
fields the user fills in later optional there, and check them in a guard or
in your command layer. How you build the candidates depends on what the
guards read:

- Guards that read only the value (and the active states) work with bare
  signals, `{:type :approve}`. This is the simplest if the checks on the
  sender and the payload (roles, required fields) are in your command layer,
  and the guards decide only whether the process can move on.
- Guards that read the signal need its data. Give the data you already have,
  e.g. the user and their roles, as
  [document_workflow.clj](examples/example/document_workflow.clj) does with
  `{:type t, :by user}`. Don't make up data the user hasn't entered yet, e.g.
  a form's fields: skip those guards when asking what to offer. As the
  `:guard?` function is a runtime option, give a version that allows them:

```clj
(defn review-guard? [{:keys [guard signal]} _doc]
  (case guard
    :reviewer?    (contains? (:roles signal) :reviewer)
    :has-comment? (some? (:comment signal))))

(def review-machine
  (tk/compile
    {:states [{:name        :in-review
               :transitions [{:on :approve, :to :approved, :guards [:reviewer?]}
                             {:on :reject, :to :draft, :guards [:reviewer? :has-comment?]}]}
              {:name :approved}
              {:name :draft}]
     :match? (fn [signal on] (= (:type signal) on))
     :guard? review-guard?}))

(defn offer-guard?
  "The form fills in the comment, so it doesn't decide what to offer."
  [ctx doc]
  (or (= :has-comment? (:guard ctx))
      (review-guard? ctx doc)))

(tk/allowed-signals review-machine {:state :in-review}
                    [{:type :approve, :roles #{:reviewer}}
                     {:type :reject, :roles #{:reviewer}}]
                    {:guard? offer-guard?})
;; => [{:type :approve, :roles #{:reviewer}} {:type :reject, :roles #{:reviewer}}]

;; With the real guards, :reject waits for the comment:
(tk/allowed-signals review-machine {:state :in-review}
                    [{:type :approve, :roles #{:reviewer}}
                     {:type :reject, :roles #{:reviewer}}])
;; => [{:type :approve, :roles #{:reviewer}}]
```

Rather than list the guards to skip in the wrapper, where a renamed guard
goes unnoticed, mark them in your own data, next to the guard. With
[`tilakone.registry`](#guards-and-actions-by-name), e.g. an `:input?` key on
the entry, and the runtime options of a registry where those entries allow:

```clj
(def review-guards
  {:guards {:has-role     {:fn (fn [{[_ role] :guard, :keys [signal]} _doc]
                                 (contains? (:roles signal) role))}
            :has-comment? {:input? true ; the form fills in the comment
                           :fn     (fn [{:keys [signal]} _doc]
                                     (some? (:comment signal)))}}})

(def reviewed-machine
  (registry/compile
    {:states [{:name        :in-review
               :transitions [{:on :approve, :to :approved, :guards [[:has-role :reviewer]]}
                             {:on :reject, :to :draft, :guards [[:has-role :reviewer] :has-comment?]}]}
              {:name :approved}
              {:name :draft}]}
    review-guards
    {:match? (fn [signal on] (= (:type signal) on))}))

(defn offer-options
  "The runtime options for what to offer: the guards on input allow."
  [registry]
  (registry/runtime-options
    (update registry :guards update-vals
            #(cond-> % (:input? %) (assoc :fn (constantly true))))))

(tk/allowed-signals reviewed-machine {:state :in-review}
                    [{:type :approve, :roles #{:reviewer}}
                     {:type :reject, :roles #{:reviewer}}]
                    (offer-options review-guards))
;; => [{:type :approve, :roles #{:reviewer}} {:type :reject, :roles #{:reviewer}}]
```

- A skipped guard can change which transition is taken, and so the state
  `tk/transfers-to` returns: of two transitions on the same signal, the first
  one with a skipped guard wins.
- The guards run for real each time you ask, without `:dry-run?`: keep them
  free of side effects.
- When the user sends the filled-in signal, `apply-signal` runs every guard
  and checks the signal, and `tk/explain-signal` tells why it's rejected.

Why the queries don't tell the guards they're a query, e.g. with a
`:query? true`: see the
[design notes](docs/design-notes.md#offering-signals-a-query-flag-for-guards).

## Statecharts

A flat FSM gets big when many states share transitions (`:cancel` from
every open state), or when independent things happen at the same time
(payment and shipping). [Statecharts](https://statecharts.dev/) solve both
with two additions, and tilakone has them: substates and parallel states.
The rest stays the same: the chart is data, the state is in your value, and
the same functions work on it.

### Substates

A state can have its own `:states`. Entering it enters its `:initial`
substate, by default the first. The current state is then a map from the
state to its current substate:

```clj
(def review-machine
  (tk/compile
    {:states [{:name        :draft
               :transitions [{:on :submit, :to :in-review}]}
              {:name        :in-review
               :transitions [{:on :withdraw, :to :draft}]
               :states      [{:name        :pending
                              :transitions [{:on :approve, :to :approved}
                                            {:on :request-changes, :to :changes-requested}]}
                             {:name        :changes-requested
                              :transitions [{:on :resubmit, :to :pending}]}]}
              {:name :approved}]}))

(tk/apply-signal review-machine {:state :draft} :submit)
;; => {:state {:in-review :pending}}

; :withdraw is defined once, on :in-review, and works from all its substates:
(tk/apply-signal review-machine {:state {:in-review :changes-requested}} :withdraw)
;; => {:state :draft}

(tk/active-states review-machine {:state {:in-review :changes-requested}})
;; => [:in-review :changes-requested]

(tk/in-state? review-machine {:state {:in-review :changes-requested}} :in-review)
;; => true
```

- A signal goes to the innermost state first, then to its parent, up to the
  top. A parent's transition is also taken when the substate's transitions
  for the signal are rejected by their guards.
- State names are unique in the whole chart, so `:to` is just a name, even to
  a state in another branch. Two regions can't both have a `:pending`.
- A transition to a state with substates enters its `:initial` substate. A
  state's own transition to itself, e.g. `{:on :restart, :to :in-review}` on
  `:in-review`, starts its substates over without leaving it.
- States are left and entered as in
  [XState v5](https://stately.ai/docs/transitions): `:leave` actions run
  innermost first, then the transitions' own actions, then `:enter` actions
  outermost first. A transition between substates doesn't leave their
  parent.
- `tk/active-states` returns the current state and all the states it's in,
  parents first, and `tk/in-state?` checks one, e.g. "is the document in
  review, whatever the step".

### Parallel states

A state with `:type :parallel` is in all its substates at once. Each
substate is a region, with its own substates:

```clj
(def order-machine
  (tk/compile
    {:states  [{:name        :new
                :transitions [{:on :place, :to :fulfillment}]}
               {:name        :fulfillment
                :type        :parallel
                :transitions [{:on :cancel, :to :cancelled}]
                :states      [{:name   :payment
                               :states [{:name        :unpaid
                                         :transitions [{:on :pay, :to :paid}]}
                                        {:name :paid}]}
                              {:name   :shipping
                               :states [{:name        :packing
                                         :transitions [{:on :ship, :to :shipped, :guards [:paid?]}]}
                                        {:name :shipped}]}]}
               {:name :cancelled}]
     ; Guards and actions get the active states of all regions as :active
     :guard?  (fn [{:keys [guard active]} _order]
                (case guard
                  :paid? (contains? active :paid)))}))

(def order (tk/apply-signal order-machine {:state :new} :place))

order
;; => {:state {:fulfillment {:payment :unpaid, :shipping :packing}}}

(tk/transfers-to order-machine order :ship)
;; => nil

(as-> order order
  (tk/apply-signal order-machine order :pay)
  (tk/apply-signal order-machine order :ship))
;; => {:state {:fulfillment {:payment :paid, :shipping :shipped}}}
```

- A signal goes to every region. If several regions have a transition for
  it, each takes its own, and `tk/transition` returns them all under
  `:transitions`. Of two transitions that would leave the same states, only
  one is taken: a substate's before its parent's, otherwise the first.
- The guards and actions get all active states as `:active`, so a region can
  wait for another.
- A transition within one region doesn't leave or reset the other regions.
  Neither does a transition to the region itself: it starts the region's
  substates over without leaving the region.
- A transition of the parallel state itself, like `:cancel` above, leaves all
  regions. So does a transition from one region to a state in another.

### Starting a new value

`tk/start` creates a new value in the machine's `:initial` state, by default
its first top-level state, as a state's `:initial` is its first substate. It
writes the state where the machine reads it, at its `:state-path` or with its
`:set-state`, so the code that creates entities doesn't repeat how the state is
stored, or the chart's structure:

```clj
(defn new-order [id customer]
  (tk/start order-machine {:id id, :customer customer}))

(new-order 1 :acme)
;; => {:id 1, :customer :acme, :state :new}

; Another state, with its substates entered, and for a substate, its parents
; and the other regions' initial states:
(tk/start order-machine {:id 2} :fulfillment)
;; => {:id 2, :state {:fulfillment {:payment :unpaid, :shipping :packing}}}

(tk/start order-machine {:id 3} :paid)
;; => {:id 3, :state {:fulfillment {:payment :paid, :shipping :packing}}}
```

It runs the `:enter` actions of the states entered, and takes the eventless
transitions, see [Eventless transitions](#eventless-transitions).

For a simple FSM, writing the state yourself is still fine, as most examples
here do: `{:state :draft}`. Use `tk/start` when the first state has substates,
`:enter` actions or `:always` transitions, or the machine stores its state
with `:get-state` and `:set-state`.

`report-claim!` in [insurance_claim.clj](examples/example/insurance_claim.clj)
starts a claim that stores its innermost states, `#{:reported}`, with its
`:set-state`, and `create-order` in
[split_order.clj](examples/example/split_order.clj) an order in its parent
state's initial substate.

### Eventless transitions

A state's `:always` transitions have no signal: they are taken as soon as
their guards allow, after a signal's transitions, in the same
`apply-signal`. E.g. a state that decides where to go by the value:

```clj
(def claim-machine
  (tk/compile
    {:states  [{:name        :submitted
                :transitions [{:on :check, :to :checking}]}
               {:name   :checking
                :always [{:to :approved, :guards [:small?]}
                         {:to :manual-review}]}
               {:name :approved}
               {:name :manual-review}]
     :guard?  (fn [{:keys [guard]} claim]
                (case guard
                  :small? (< (:amount claim) 1000)))}))

(tk/apply-signal claim-machine {:state :submitted, :amount 200} :check)
;; => {:state :approved, :amount 200}

(tk/apply-signal claim-machine {:state :submitted, :amount 5000} :check)
;; => {:state :manual-review, :amount 5000}
```

- After each step, the `:always` transitions of the active states are
  selected as a signal's would be: from the innermost state up, the first
  one whose guards allow it, one per region. This repeats until none is
  allowed, and more than 100 steps throw `:tilakone.core/eventless-loop`.
- Their guards and actions get the signal that started it, and see the value
  as the earlier actions left it.
- The new state is written to the value, and checked against its value
  schema, only at the end: `:checking` above is never stored.
  `tk/transition` returns each step under `:steps`.
- `tk/transfers-to` follows them, but doesn't run actions, so their guards see
  the value as it is before the signal. `tk/explain-signal` runs everything.
- A value's state isn't checked on its own: the `:always` transitions run
  after a signal, or when a value starts with `tk/start`.

A new value can start in a state like `:checking` that decides where it goes.
`tk/start` enters the state as if from outside the machine: it runs the
`:enter` actions of the states entered, and takes the eventless transitions.
`tk/start-transition` returns what happened, as `tk/transition` does:

```clj
(tk/start claim-machine {:amount 200} :checking)
;; => {:amount 200, :state :approved}

(tk/start claim-machine {:amount 5000} :checking)
;; => {:amount 5000, :state :manual-review}
```

The guards and actions get a `nil` `:signal`, and for the start itself, a
`nil` `:state` and no `:active` states. An `:enter` guard that rejects the
start throws `:tilakone.core/rejected-by-guard`.

[order_fulfillment.clj](examples/example/order_fulfillment.clj) records part
payments, and an `:always` transition moves the order on when they cover the
total. In a customer's variant, a big order goes to approval instead.

### Final states

A state with `:type :final` is where its parent is done. A state with
substates is done when its active substate is final, and a parallel state
when all its regions are done. Then its `:done` transitions are taken, after
the `:always` transitions:

```clj
(def shipment-machine
  (tk/compile
    {:states [{:name        :new
               :transitions [{:on :place, :to :fulfillment}]}
              {:name   :fulfillment
               :type   :parallel
               :done   [{:to :completed}]
               :states [{:name   :payment
                         :states [{:name :unpaid, :transitions [{:on :pay, :to :paid}]}
                                  {:name :paid, :type :final}]}
                        {:name   :shipping
                         :states [{:name :packing, :transitions [{:on :ship, :to :shipped}]}
                                  {:name :shipped, :type :final}]}]}
              {:name :completed, :type :final}]}))

(def placed (tk/apply-signal shipment-machine {:state :new} :place))

(tk/apply-signal shipment-machine placed :pay)
;; => {:state {:fulfillment {:payment :paid, :shipping :packing}}}

(def completed
  (as-> placed order
    (tk/apply-signal shipment-machine order :pay)
    (tk/apply-signal shipment-machine order :ship)))

completed
;; => {:state :completed}

(tk/done? shipment-machine completed)
;; => true
```

- A final state has no substates or transitions. `tk/done?` is true for a
  value in a top-level final state, and a signal to it throws
  `:tilakone.core/missing-transition`, as there's no transition to take.
- The `:done` transitions run after the final state's `:enter` actions, in
  the same `apply-signal`, and their guards and actions get the signal.
- The `:done` transitions are checked once, when the state becomes done, as
  in SCXML and XState, where a done event is raised once: if their guards
  reject them all, they aren't checked again on later signals, while the
  state is still done. Entering the final state again, e.g. with a
  transition of the parent to it, makes the state done again.
- They're checked after the `:always` transitions, once none of those is
  allowed, as SCXML processes a done event after the eventless transitions.

A `:done` transition's guards and actions see the final state that made the
parent done: it's the `:state`, and in `:active`. E.g. a task that ends
either way:

```clj
(def task-machine
  (tk/compile
    {:states [{:name   :work
               :done   [{:to :succeeded, :guards [:completed?]}
                        {:to :failed}]
               :states [{:name        :in-progress
                         :transitions [{:on :complete, :to :completed}
                                       {:on :decline, :to :declined}]}
                        {:name :completed, :type :final}
                        {:name :declined, :type :final}]}
              {:name :succeeded, :type :final}
              {:name :failed, :type :final}]
     :guard? (fn [{:keys [guard active]} _task]
               (case guard
                 :completed? (contains? active :completed)))}))

(tk/apply-signal task-machine {:state {:work :in-progress}} :complete)
;; => {:state :succeeded}

(tk/apply-signal task-machine {:state {:work :in-progress}} :decline)
;; => {:state :failed}
```

Read the states from the machine: the value's state is written only after
the last step, so in the `:done` guard it's still `{:work :in-progress}`.

In [insurance_claim.clj](examples/example/insurance_claim.clj), each check
of the assessment ends in a final state, and `:done` transitions decide the
clear cases: a small covered claim is approved, an uncovered one rejected.
The others wait for a handler's decision.

### Storing the state

`tk/state->leaves` and `tk/leaves->state` turn the current state into its
innermost states, a set, and back:

```clj
(tk/state->leaves order-machine {:fulfillment {:payment :paid, :shipping :packing}})
;; => #{:paid :packing}
```

A set fits in a database column (e.g. an array), and it survives changes to
the chart better than the map. "Start flat, add substates later" changes the
shape of the current state: when `:draft` and `:in-review` are wrapped in a
new parent `:open`, a stored `{:state :draft}` must become
`{:state {:open :draft}}`, but a stored `#{:draft}` still works, as names are
unique in the whole chart.

Some changes break both shapes: a state that gets substates of its own (a
state with substates can't be the current state on its own), a new parallel
region (it needs a state of its own), and a renamed or removed state. A value
stored before such a change isn't valid anymore: `tk/apply-signal` throws
`:tilakone.core/compound-state` or `:tilakone.core/unknown-state`, and
`tk/active-states` returns `nil`. Migrate the stored values together with
the change, e.g. in the same deploy, or when a definition stored in a
database is saved:

```clj
; :in-review got substates, so a document stored as {:state :in-review}
; isn't valid anymore:
(tk/active-states review-machine {:state :in-review})
;; => nil

; Migrate it to the substate it's in now:
(defn migrate [document]
  (cond-> document
    (= :in-review (:state document)) (assoc :state {:in-review :pending})))

(tk/active-states review-machine (migrate {:state :in-review}))
;; => [:in-review :pending]
```

The person changing the chart knows what changed, so the migration is
explicit, and tilakone keeps rejecting values whose state isn't complete.
`tk/active-states` finds the values that still need migrating.

To store the set, read and write it with the `:get-state` and `:set-state`
options. They get the machine too, for the conversion:

```clj
(def stored-order-machine
  (tk/compile order-machine
              {:get-state (fn [machine order] (tk/leaves->state machine (:states order)))
               :set-state (fn [machine order state] (assoc order :states (tk/state->leaves machine state)))}))

(tk/apply-signal stored-order-machine {:states #{:unpaid :packing}} :pay)
;; => {:states #{:paid :packing}}
```

The same works for any shape, e.g. a boolean column per state.
`tk/state-names` lists all states, `tk/leaf-names` the innermost ones, and
`tk/state->active` gives the active states of a state, parents included:

```clj
(defn flag [state-name] (keyword (str (name state-name) "?")))

(def flagged-order-machine
  (tk/compile order-machine
              {:get-state (fn [machine order]
                            (tk/leaves->state machine (set (filter (comp order flag) (tk/leaf-names machine)))))
               :set-state (fn [machine order state]
                            (let [active (set (tk/state->active machine state))]
                              (reduce #(assoc %1 (flag %2) (contains? active %2))
                                      order
                                      (tk/state-names machine))))}))

(tk/apply-signal flagged-order-machine {:new? true} :place)
;; => {:new? false, :fulfillment? true, :payment? true, :unpaid? true, :paid? false
;;     :shipping? true, :packing? true, :shipped? false, :cancelled? false}
```

[insurance_claim.clj](examples/example/insurance_claim.clj) is a bigger
statechart: an insurance claim whose assessment runs the inspection, coverage
and fraud checks in parallel regions, with a fraud investigation that has its
own substates. One signal moves several regions, the checks end in final
states and the clear cases are decided when the last one ends, the
decision's guards check the other regions, new evidence restarts every check, `:withdraw` works from
any open state, and a claim stores its innermost states as a set.

Value schemas, diagrams, queries and variants all work with substates: a
substate's `:value-schema` is merged on top of its parents', in a parallel
state the schemas of every region apply, and `tk/update-state` and friends
find substates by name. `tk/explain` also checks the chart's structure: an
`:initial` that isn't a substate, or for the machine, a top-level state
(`:tilakone.core/unknown-initial-state`), a
parallel state without regions (`:tilakone.core/parallel-without-substates`)
or a region without substates (`:tilakone.core/region-without-substates`),
an `:initial` on a parallel state, an unknown `:type`, `:always` and
`:done` transitions without `:to`, an `:always` transition to its own state
without guards, a final state with substates or transitions, and `:done` on
a state without substates.

Not supported: history states, delayed (`after`) transitions, and invoked services. Delays and services need a
clock or a running process, which tilakone leaves to you: e.g. a scheduled
job that sends a `:timeout` signal, see [Timers and late signals](#timers-and-late-signals).
For child machines, see [split_order.clj](examples/example/split_order.clj).

## Diagrams

As a machine is data, it can be drawn. Like `malli.dot` and `malli.plantuml`,
these return the diagram as a string in each format:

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

Substates are drawn inside their parent, and the regions of a parallel state
side by side.

The machine's `:initial` state, if it has one, has a start transition from
`[*]`.

Options: `:value` highlights the value's current state (in a statechart, its
innermost states), `:guards?`,
`:actions?` and `:desc?` hide parts, and `:label` turns state names, signals,
guards and actions into text, e.g. `{:type :notify, :to :reviewer}` into
`notify reviewer`. `:guards? :eventless` shows only the guards of the
eventless transitions (`:always`, `:done`), where they are the decision, and
hides e.g. a role check repeated on many signals. By default, a parameterised
guard or action `[:create-task :review]` is drawn as `create-task review`, and
a set as `:on` (for a custom `:match?`) as `eta-changed | note-added`.

## Compared to other libraries

### reduce-fsm

[cdorrat/reduce-fsm](https://github.com/cdorrat/reduce-fsm) is an excellent,
older and more widely used FSM library. It defines the machine with macros, and
actions are functions:

<!-- :test-doc-blocks/skip -->
```clj
(fsm/defsm count-ab
  [[:start
    \a -> :found-a]
   [:found-a
    \a -> :found-a
    \b -> {:action inc-val} :start
    _ -> :start]])

(map (partial count-ab 0) ["abaaabc" "aaacb" "bbbcab"])
;; => (2 0 1)
```

The same with tilakone (from [examples/](examples/example/count_ab_example.clj)):

```clj
(def count-ab
  (tk/compile
   {:states  [{:name        :start
               :transitions [{:on \a, :to :found-a}
                             {:on tk/_}]}
              {:name        :found-a
               :transitions [{:on \a}
                             {:on \b, :to :start, :actions [:inc-val]}
                             {:on tk/_, :to :start}]}]
    :action! (fn [{:keys [action]} value]
               (case action
                 :inc-val (update value :count inc)))}))

(->> ["abaaabc" "aaacb" "bbbcab"]
     (map (partial reduce #(tk/apply-signal count-ab %1 %2) {:state :start, :count 0}))
     (map :count))
;; => (2 0 1)
```

- reduce-fsm stays in the current state when no transition matches the signal;
  tilakone treats that as an error by default. That's why the tilakone version
  has the extra `{:on tk/_}` transition in `:start`; the `:unhandled :ignore`
  option would do the same for every state.
- The tilakone machine is compiled once with `tk/compile`, as it's applied to
  every character. An uncompiled machine is checked and compiled on each call.
- reduce-fsm machines are code, so they are less suitable if you need to
  serialize, store or generate them. Tilakone machines are pure data.
- reduce-fsm has more features and may be faster; tilakone is smaller and has
  no macros.

### Statechart libraries

If you need the full statechart toolkit, look at these:

- [fulcrologic/statecharts](https://github.com/fulcrologic/statecharts)
  follows the W3C [SCXML](https://www.w3.org/TR/scxml/) algorithm: history
  and final states, eventless transitions, delayed events, invoked child
  charts, and an event queue to run them. Its working memory is data, with
  pluggable storage.
- [lucywang000/clj-statecharts](https://github.com/lucywang000/clj-statecharts)
  is inspired by [XState](https://stately.ai/docs/xstate). It has a pure
  API, where a transition returns the new state, an optional service that
  runs delayed transitions, and a re-frame integration.

In both, the chart's guards and actions are functions inside the chart.
Tilakone has fewer features: substates, parallel states, final states and
eventless transitions, but no history states, delays or invocations. What differs is where things live:

- The guards and actions are data, which your `:guard?` and `:action!`
  functions interpret. So the whole chart is plain data that can be stored
  per customer, checked with `tk/explain` and schemas, varied with
  `tk/update-state` and drawn.
- The state is in your own data, next to the rest of the entity the process
  is about. Tilakone defines the state's shape, a state name or a map of
  substates, and you choose where and how it's stored.

## Status

1.0 is a rewrite, and it isn't released yet: use it as a git dependency (see
[Usage](#usage)). It stays unreleased until it has been validated, so the
API, mainly the statechart semantics, can still change, and breaking changes
are listed in the [CHANGELOG](CHANGELOG.md).
0.0.4, the last release, is documented in [README-0.0.4.md](README-0.0.4.md).

## License

Copyright &copy; 2019 [Metosin Oy](https://www.metosin.fi/)

Distributed under the Eclipse Public License, the same as Clojure.
