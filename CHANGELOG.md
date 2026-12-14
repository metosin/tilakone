# 1.0.0-alpha1  (unreleased)  Breaking changes

An alpha: the API, mainly the statechart semantics, can still change based on use.

Upgrading from 0.0.4? See [docs/upgrading-from-0.0.4.md](docs/upgrading-from-0.0.4.md): the code changes, and how to
migrate definitions and entities stored in a database.

## Changes

- **Breaking:** One artifact, `metosin/tilakone`, without dependencies. It has the `tilakone.malli` and
  `tilakone.schema` namespaces too; add `metosin/malli` or `prismatic/schema` to your project to use them. The
  `metosin/tilakone.core` and `metosin/tilakone.schema` artifacts stay at 0.0.4: remove them.
- **Breaking:** The state machine is only the definition, and the current state is in your own data. `apply-signal`,
  `apply-guards` and `transfers-to` take the machine, the value and the signal: `(tk/apply-signal machine document :submit)`
  returns the document as updated by the actions, with the new state. The state is under `:state` by default; use the
  `:state-path` option for another key or a path, or `:get-state` / `:set-state` functions, `(fn [machine value] state)`
  and `(fn [machine value state] value)`. `tk/current-state` reads it. A value whose current state isn't defined throws `:tilakone.core/unknown-state`. A machine that still has `:state`
  or `:value` is reported by `tk/explain` as `:tilakone.core/instance-in-machine`.
  ([#31](https://github.com/metosin/tilakone/issues/31))
- **Breaking:** Plain keys instead of `:tilakone.core/*` keys, as in other Metosin libraries: `:states`,
  `:name`, `:desc`, `:transitions`, `:on`, `:to`, `:guards`, `:actions`, `:enter`, `:leave`, `:stay`, `:match?`,
  `:guard?`, `:action!`. The any-signal marker `_` is still `:tilakone.core/_`.
  ([#14](https://github.com/metosin/tilakone/issues/14))
- **Breaking:** `guard?` and `action!` are called as `(fn [ctx value] ...)`: the context of the call has the `:signal`,
  the name of the current `:state`, the `:transition` being taken and its target state as `:to-state`, the `:guard` or
  `:action`, and the machine under `:machine`, so the machine's own keys never collide with the context's. The second
  argument is the value. Actions return the new value instead of the machine.
  ([#33](https://github.com/metosin/tilakone/issues/33))
- **Breaking:** An exception thrown by a guard propagates to the caller. Before, a guard that threw an `ex-info` (in
  ClojureScript, any error) rejected the transition, so a failing guard, e.g. a database that is down, looked like a
  transition that isn't allowed, and the JVM and ClojureScript behaved differently. A guard that rejects returns
  falsey.
- **Breaking:** The machine data is no longer under the `:tilakone.core/process` key; it is at the top level. The "top
  level" was sometimes named `ctx`; it is now consistently named `machine` everywhere.
- **Breaking:** `match?` takes two arguments, the signal and the `:on` of the transition, and returns truthy if the
  signal matches the second argument.
- **Breaking:** `apply-guards` returns a map per matching transition instead of a `[transition guard-errors]` tuple:
  `{:transition :source :allow? :guard-results}`, with `:source` the state the transition belongs to (e.g. a parent of
  the current state) and `:allow?` whether every guard allowed it. `:guard-results` has a result for every guard, not
  only for the guards that rejected the transition, each a map with `:allow?`, `:guard` and `:result`.
- **Breaking:** Error data has plain keys and a namespaced `:type`: `{:type :tilakone.core/missing-transition, :state
  :b, :signal \x}` and `{:type :tilakone.core/rejected-by-guard, ...}`. This replaces the `:tilakone.core/type` and
  `:tilakone.core/error` pair. In both errors `:state` is the name of the current state (before, the rejected-by-guard
  error had the whole state map). The schema module's errors have `:type` `:tilakone.core/unknown-target-states` and
  `:tilakone.core/schema-error`.
- When guards reject every candidate transition, the `:tilakone.core/rejected-by-guard` error has `:transitions`: each
  candidate transition with `:allow?`, `:transition` and `:rejected-by-guards` (the result of the first guard that
  rejected it). Guards still stop at the first rejecting one; use `apply-guards` to get the results of all guards.
  Adapted from the [cloudpermit fork](https://github.com/cloudpermit/tilakone).
- `tk/compile` compiles a machine for repeated use (an index of the states by name), like `m/validator` in malli. All
  functions still accept uncompiled machines and compile them on each call, so compiling is only an optimization. The
  compiled machine is the same map, with the options added, `:validation` included, so a machine that loses the
  compiled data (in its metadata), e.g. after `(into {} machine)`, keeps its runtime checks. Changing what the
  machine is checked with, e.g. its `:states`, `:initial`, `:validation` or `:guard-schema`, makes the compiled data
  stale, so it's checked again. ([#24](https://github.com/metosin/tilakone/issues/24))
- `apply-signal`, `transition`, `apply-guards`, `transfers-to`, `explain-signal` and `allowed-signals` take only the runtime
  options: `:guard?`, `:action!`, `:match?` and `:unhandled`. They don't change what the machine is compiled from, so a compiled machine
  is never checked or compiled again for them, also when they're built for each call. `:validation`, `:state-path`,
  `:get-state` and `:set-state` go to `tk/compile`, or in the machine; the runtime functions throw
  `:tilakone.core/compile-only-option` for them. (A per-call `:validation`, e.g. from `registry/options`, checked and
  compiled the whole machine on every call, about 60 times as slow for a 200-state machine in the benchmarks.)
  `registry/runtime-options` gives a registry's `:guard?` and `:action!` for the runtime functions; `registry/options`
  is for `tk/compile`. `current-transitions`, `active-states`, `in-state?` and `done?` take no options. An option with a `nil` value
  isn't given, so `{:state-path nil}` keeps the default. ([#54](https://github.com/metosin/tilakone/issues/54))
- `tk/explain` checks that the parts of a machine fit together and returns the errors (`tk/validate` returns a boolean):
  duplicate states, transitions to undefined states. It checks only the data, so
  definitions without the functions (e.g. from a database) can be checked. `tk/compile`, and so every function given
  an uncompiled machine, throws `:tilakone.core/invalid-machine` with the `:errors` if the machine is invalid.
  ([#18](https://github.com/metosin/tilakone/issues/18))
- **Breaking:** `tk/explain` reports keys tilakone doesn't use in the machine, its states, transitions and `:enter`,
  `:leave` and `:stay` (`:tilakone.core/unknown-key`), so a misspelled key, e.g. `:too` instead of `:to`, isn't silently
  ignored. Your own keys must be namespaced, e.g. `:ui/color`. `tilakone.validation/known-keys` lists the keys. It also
  reports a transition without `:on` (`:tilakone.core/missing-key`), and `:transitions`, `:guards`, `:actions`, `:enter`,
  `:leave` and `:stay` of the wrong kind (`:tilakone.core/invalid-shape`), also without Malli or Schema. With a
  `:validation`, its errors are reported with the unknown keys.
- `tk/compile` takes options: `:guard?`, `:action!`, `:match?` and the state location options are added to the machine
  (handy for definitions stored as data), and `:validation` checks the shape and your own data first, like reitit coercion: e.g.
  `(tilakone.malli/create)`, any `tilakone.validation/Validation` (a fast validator and an explainer), or a plain
  function returning errors. `tk/explain`, `tk/validate`, `apply-signal`, `apply-guards` and `transfers-to` take the
  same options as an optional last argument.
- Running a guard without `:guard?` or an action without `:action!` throws `:tilakone.core/missing-guard-fn` /
  `:tilakone.core/missing-action-fn` with the state, signal and guard or action. Before, it failed with a
  NullPointerException, or in ClojureScript the guard silently rejected the transition.
- An action that returns `nil` for a value that isn't `nil` throws `:tilakone.core/invalid-action-result` with the
  action, state, signal and transition, and a `:set-state` that returns `nil` throws
  `:tilakone.core/invalid-set-state-result`. Before, the value was silently replaced with just the state, e.g.
  `{:state :sent}`, by an action that returned the result of a side effect.
- New namespace `tilakone.malli`: Malli schemas for state machines. Both schema namespaces have `create`, returning a
  validation for the `:validation` option, and `machine-schema`.
- A machine can describe its own data with schemas: `:guard-schema` and `:action-schema` are checked with the machine,
  `:signal-schema` and `:value-schema` (also per state, merged on top of the machine's) at runtime by a machine compiled with
  the `:validation`: `:tilakone.core/invalid-signal`, `:tilakone.core/invalid-value`. Malli's are data, so they're
  stored with the definition. `tilakone.malli/value-schema` returns the value schema, a `:multi` on the value's state.
  ([#34](https://github.com/metosin/tilakone/issues/34), [#35](https://github.com/metosin/tilakone/issues/35))
- `tk/transition` returns what happened: `{:value :signal :from :to :transition}`.
  ([#20](https://github.com/metosin/tilakone/issues/20))
- `tk/current-transitions` and `tk/allowed-signals`. ([#19](https://github.com/metosin/tilakone/issues/19))
- `tk/explain-signal` returns `nil` if a signal would be applied, or why not: the ex-data `transition` would throw.
  Unlike `transfers-to` and `allowed-signals`, which only run the guards, it runs the actions and checks the new value
  against its state's value schema, so it also reports `:tilakone.core/invalid-value`. It runs every guard of a
  rejected transition, so `:rejected-by-guards` lists all the guards that rejected it; `transition` still stops at the
  first. The guards and actions get `:dry-run? true`.
  ([#17](https://github.com/metosin/tilakone/issues/17), [#43](https://github.com/metosin/tilakone/issues/43))
- Statecharts: a state can have substates in `:states`, and its `:initial` substate (default the first) is entered
  with it. A state with `:type :parallel` is in all its substates, its regions, at once. The current state is then a
  map from each state to its current substate, e.g. `{:in-review :pending}` or
  `{:fulfillment {:payment :paid, :shipping :packing}}`; without substates it's still just the state's name. State
  names are unique in the whole chart. ([#42](https://github.com/metosin/tilakone/issues/42))
  - A signal goes to the innermost state first, then to its parent, up to the top; a parent's transition is also
    taken when the substate's guards reject theirs. In a parallel state each region takes its own transition, and
    `tk/transition` returns them all under `:transitions`. Of two transitions that would leave the same states, the
    substate's, or else the first, is taken.
  - States are left and entered as in XState v5: the `:leave` actions of all states left, innermost first, then the
    transitions' own actions and `:stay` actions, then the `:enter` actions, outermost first. A transition to a
    substate doesn't leave its parent, and a state's transition to itself starts its substates over.
  - Guards and actions also get `:source`, the state whose transition it is, and `:active`, all active states before
    the signal.
  - `tk/active-states` and `tk/in-state?` for a value, `tk/state->active` for a state. `tk/state->leaves` and
    `tk/leaves->state` convert between the current state and its innermost states, a set, e.g. to store it in a
    column. `tk/state-names` and `tk/leaf-names` list the states, e.g. to store a flag per state.
  - A machine can have an `:initial` state, a top-level one, default the first, as a state's `:initial` substate.
    `tk/start` creates a new value in it, or in a given state: `(tk/start machine {:id 1})`. It enters the state and
    its `:initial` substates, runs their `:enter` actions, takes the eventless transitions, e.g. for a first state
    that decides with `:always` where a new value goes, and writes the state at the machine's `:state-path` or with its
    `:set-state`. `tk/start-transition` returns what happened, as `tk/transition` does, with a first step of `:kind
    :start`. Diagrams start at the machine's `:initial` state, if it has one.
  - `tk/explain` checks the structure: `:tilakone.core/unknown-initial-state`,
    `:tilakone.core/initial-in-parallel-state`, `:tilakone.core/parallel-without-substates`, `:tilakone.core/region-without-substates` and
    `:tilakone.core/unknown-state-type`. A value whose current state has substates, but no current one, throws
    `:tilakone.core/compound-state`. The README's "Storing the state" describes which changes to a chart make stored
    values invalid, and how to migrate them.
  - The `:tilakone.core/missing-transition` and `:tilakone.core/rejected-by-guard` errors have `:states`, all innermost
    states.
  - A substate's `:value-schema` is merged on top of its parents', and in a parallel state every region's applies.
    The diagrams draw substates inside their parent and regions side by side. `tk/update-state` and the other variant
    helpers find substates by name.
  - Eventless transitions: `:always [{:to ..., :guards [...]}]` on a state, taken without a signal as soon as their
    guards allow, e.g. a state that routes to the next one by the value. After a signal's transitions, the active
    states' `:always` transitions are taken, selected as for a signal, until none is allowed, all in the same
    `apply-signal`. Their guards and actions get the signal. The new state is written to the value, and checked
    against its value schema, only after the last step. `tk/transition` returns the state after them all as `:to`,
    every transition taken in `:transitions`, and each step in `:steps`. More than 100 eventless steps throw
    `:tilakone.core/eventless-loop`; `tk/explain` reports an `:always` without `:to`
    (`:tilakone.core/eventless-without-target`) and one to its own state without guards
    (`:tilakone.core/eventless-loop`). `tk/transfers-to` follows them without running actions, so their guards see
    the value as it is. A new value's initial state is not checked for them.
    ([#53](https://github.com/metosin/tilakone/issues/53))
  - Final states: a state with `:type :final` has no substates or transitions. A state with substates is done when
    its active substate is final, and a parallel state when all its regions are done; its `:done [{:to ...}]`
    transitions are then checked once, after the final state's `:enter` actions and the `:always` transitions, as in
    SCXML and XState a done event is raised once: if their guards reject them, they aren't checked again on later
    signals. `tk/done?` is true for a value in a top-level final state. `tk/explain` reports a final state with
    substates or transitions (`:tilakone.core/invalid-final-state`) and `:done` on a state without substates
    (`:tilakone.core/done-without-substates`). Mermaid and PlantUML draw a final state with a transition to `[*]`,
    dot with a double border. ([#51](https://github.com/metosin/tilakone/issues/51))
  - Not supported: history states, delayed transitions, and invoked services.
  - New example `examples/example/insurance_claim.clj`.
- `tk/assoc-state`, `tk/update-state`, `tk/remove-states` and `tk/merge-states` build variants of a definition.
  ([#8](https://github.com/metosin/tilakone/issues/8))
- New namespace `tilakone.registry`: guards and actions by name. A registry maps each name to an entry with a `:fn`,
  and optional `:desc` and `:schema`. Guards and actions can be keywords, vectors with parameters or maps; the
  registry only needs their name, from `default-dispatch` or your own `:dispatch`. `registry/compile` compiles the machine
  with `:guard?` and `:action!` that call the entries, and checks that the machine uses only names in the registry
  (`:tilakone.registry/unknown-guard`, `:tilakone.registry/unknown-action`, `:tilakone.registry/missing-fn`), also in
  substates; `registry/validation` does the same check as a `:validation`. `tilakone.malli/registry-schemas` builds
  the `:guard-schema` and `:action-schema` from the entries' schemas.
  ([#34](https://github.com/metosin/tilakone/issues/34))
- Fixed: `transfers-to` returned `nil` for an allowed transition without `:to` (staying in the state).
- New example `examples/example/order_fulfillment.clj`: per-customer variants, signals from other systems.
- **Breaking:** `tilakone.schema` only describes the shape: `validate-machine` and `validate-states` are removed, use
  `(tk/explain machine {:validation (tilakone.schema/create)})` or the same options with `tk/compile`. `:transitions` is
  optional in the schema, and `:match?`, `:guard?` and `:action!` must be functions (a
  keyword no longer passes).
- Diagrams: `tilakone.dot/transform`, `tilakone.plantuml/transform` and `tilakone.mermaid/transform` return a machine as
  a Graphviz DOT, PlantUML or Mermaid state diagram, like `malli.dot` and `malli.plantuml`. The old, never released
  `graph` module (dorothy, Swing) is removed. ([#21](https://github.com/metosin/tilakone/issues/21)) The
  `:guards? :eventless` option shows only the guards of `:always` and `:done` transitions, and a
  parameterised guard or action `[:create-task :review]` is labelled `create-task review` and a set
  `#{:a :b}` `a | b`. ([#67](https://github.com/metosin/tilakone/issues/67),
  [#68](https://github.com/metosin/tilakone/issues/68))
- Fixed: error messages in ClojureScript use `goog.string/format` ([#1](https://github.com/metosin/tilakone/pull/1)).
- New example `examples/example/document_workflow.clj`: definitions and entities in a database, versioned definitions,
  guards and actions with parameters, signals with data, and schemas stored in the definition. The examples are run by
  tests. ([#30](https://github.com/metosin/tilakone/issues/30))
- `tilakone.util` is internal: no compatibility promise.
- `:unhandled :ignore`, an option of `tk/compile`: a signal that has no allowed transition leaves the value as it
  is, instead of throwing `:tilakone.core/missing-transition` or `:tilakone.core/rejected-by-guard`. `apply-signal`
  returns the value unchanged and `tk/transition` returns `nil`. E.g. in a UI, where double clicks and late responses
  are expected. The default is `:throw`.
- New example `examples/example/re_frame_contacts.cljc`: a contact list in a re-frame app, with a form per contact
  in app-db, all run by one machine. Its test runs it on the JVM.
- New example `examples/example/split_order.clj`: a parent machine with a varying number of child machines, an order
  split into suborders, with a generative test of their invariants.
  ([#66](https://github.com/metosin/tilakone/issues/66))
- Maintenance: CI on GitHub Actions (tests on Java 11–25, ClojureScript, clj-kondo), tests use
  matcher-combinators, LICENSE file added.
- Babashka: tested on babashka in CI (`bb test`).
- ClojureScript: `tilakone.schema` is a `.cljc` namespace and works in ClojureScript. All the tests but the examples,
  including the generative tests, run with ClojureScript on Node in CI.


# 0.0.4  (2019/01/19)  Breaking changes

All used keywords are now qualified keywords, using the `tilakone.core` namespace. For example, previously states
were under key `:states`, from this release onwards the states are under key `:tilakone.core/states`. This is
expected to make extending tilakone easier. 

Prior this release, the `:value` has special meaning. In this release `:value` is not significant. This is expected
to help using tilakone in cases that naturally use different keys for "value", like `:request` and `:response`.

The `:tilakone.core/action!` (previously `:action!`) was expected to return a new value for `:value`. From this release
onward `:tilakone.core/action!` is expected to return the same data structure as it receives, with some data possibly
updated.


# 0.0.3  (2019/01/16)  Breaking changes

Pre 0.0.3 release the guard?, action! and match? functions got three arguments, `value`, `signal` and the data of
the guard, action or signal. In this release all three functions are called with just one argument, and map with 
`:process`, `:signal` and either `:guard`, `:action`, or `:on`, respectively.

Previously, first transition that matched the signal was selected. If one or more guards rejected that transition, the 
signal was rejected. From 0.0.3 onward all possible transitions are considered, and the first transition that is 
accepted by all relevant guards is selected.
