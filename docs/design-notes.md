# Design notes

Tilakone leaves a lot to the application: what the guards and actions mean,
where the current state is stored, and when side effects run. These notes
cover the common choices and what each one costs.

## Guards and actions: on the transitions, or in your commands?

There are two ways to split the work between the machine and your code.

**A plain state graph.** The machine has only states and transitions. Your
application's commands (HTTP handlers, re-frame events, service functions)
check permissions, validate the input and run side effects, then ask the
machine for the new state:

```clj
(require '[tilakone.core :as tk])

(def invoice-machine
  (tk/compile
    {:states [{:name :draft, :transitions [{:on :send, :to :sent}]}
              {:name :sent, :transitions [{:on :pay, :to :paid}]}
              {:name :paid}]}))

(defn send-invoice! [user invoice]
  (when-not (contains? (:roles user) :billing)
    (throw (ex-info "Not allowed" {:user user})))
  ; ... send the email ...
  (tk/apply-signal invoice-machine invoice :send))

(send-invoice! {:roles #{:billing}} {:id 1, :state :draft})
;; => {:id 1, :state :sent}
```

This is easy to start with, and the rules are ordinary code. But the
machine only knows about the graph: `tk/allowed-signals` can't tell which buttons a
user may press, `tk/explain-signal` can't say why not, and the diagram
doesn't show the rules. The rules can't vary between definitions either, as
they're in the code, not in the data.

**Guards and actions on the transitions.** The rules are in the definition,
as data, and your `:guard?` and `:action!` functions (or a
[registry](../README.md#guards-and-actions-by-name)) implement them:

```clj
(def invoice-machine-with-guards
  (tk/compile
    {:states [{:name        :draft
               :transitions [{:on :send, :to :sent, :guards [[:has-role :billing]]}]}
              {:name        :sent
               :transitions [{:on :pay, :to :paid}]}
              {:name :paid}]
     :match?  (fn [signal on] (= (:type signal) on))
     :guard?  (fn [{[_ role] :guard, :keys [signal]} _invoice]
                (contains? (:roles (:user signal)) role))}))

(tk/allowed-signals invoice-machine-with-guards {:id 1, :state :draft}
                    [{:type :send, :user {:roles #{:billing}}}
                     {:type :send, :user {:roles #{:sales}}}])
;; => ({:type :send, :user {:roles #{:billing}}})
```

Now the machine answers what a user can do and why not, the diagram shows the
guards, and a customer's definition can have rules of its own. The cost is
indirection: a guard is a name in the data, and its code is elsewhere.

You don't have to pick one for everything. A good default:

- Put the **conditions** in guards: who may send the signal, what the value
  must have. These are what the queries and the UI need to know.
- Keep **side effects** (emails, payments, calls to other systems) in your
  command layer, around `tk/apply-signal`, or describe them in the value, see
  below.
- Validate the **shape** of the signals and values with schemas, not guards,
  see [Validation](../README.md#validation).

## Actions: pure functions or side effects?

`tk/apply-signal` returns the new value. It works best when the actions are
pure: they take the value and return a new one. Then applying a signal is
easy to test, safe to retry (e.g. in a database transaction that's retried
on conflict), and `tk/explain-signal` can run the actions to check the new
value without anything happening.

When a transition needs a side effect, there are three options:

- **Run it after the signal**, in your command layer. `tk/transition` returns
  `:from`, `:to` and the `:transition` taken, so the command can decide what
  to do, e.g. send an email when an invoice moved to `:sent`, after the new
  state is saved.
- **Describe it in the value**, and run it later. The actions add the effects
  as data, and your code runs them. The
  [re-frame example](../examples/example/re_frame_contacts.cljc) does this:
  its value is the re-frame effects map, and an action adds a save request
  to it.
- **Run it in the action.** It's the simplest, but then every signal applied
  is an effect run, and a failure halfway leaves the effect done but the
  state not saved. The queries that run actions call them with
  `:dry-run? true` in the machine, so check it and skip the effect.

Guards should have no side effects: they can read, e.g. from a database, but
not write. `tk/allowed-signals` runs
the guards of every candidate signal, so a guard that queries a database runs
once per signal and button. Pass the data the guards need in the value or the
signal instead, e.g. the user's roles in the signal. A guard that throws is an
error, not a rejected transition: the exception propagates to the caller.

## Storing machines as data

As a definition is plain data, it can be stored: a process per customer, or
even a machine of its own in each entity, next to its state. It can be edited
in an admin UI or built by another system. Some things make that work well:

- **Keep functions out of the definition.** Refer to guards and actions by
  name (`:has-title?`, `[:has-role :reviewer]`) and implement them in code,
  e.g. with `tilakone.registry`. The stored definition then is plain EDN, and
  only uses the guards and actions your code has.
- **Check a definition before saving it.** `tk/explain` returns the errors as
  data, and `registry/validation` adds the check that every guard and action
  is in the registry. Malli schemas are data too, so a definition can carry
  the schemas of its signals and values, see
  [The machine describes its own data](../README.md#the-machine-describes-its-own-data).
- **Compile once.** `tk/compile` checks the definition, so cache the compiled
  machine, e.g. by customer and version, rather than compiling it for every
  signal. With a machine in each entity, cache by the definition itself:
  stored definitions are plain data, so entities that share a definition
  share the compiled machine.
- **Version the definitions.** A stored value's state only makes sense with
  the definition it was created with. Either keep the old versions and let
  each entity follow its own, or migrate the stored states together with the
  change, see [Storing the state](../README.md#storing-the-state).
  [document_workflow.clj](../examples/example/document_workflow.clj) keeps
  every version and caches the compiled machines per customer and version.
- **Build variants in code.** When customers share a default process with
  small differences, store or build the differences, and use
  `tk/assoc-state`, `tk/update-state`, `tk/remove-states` and
  `tk/merge-states` to make each customer's machine, as
  [order_fulfillment.clj](../examples/example/order_fulfillment.clj) does.
