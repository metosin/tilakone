# Which signals to offer

```clj
(require '[tilakone.core :as tk]
         '[tilakone.registry :as registry])
```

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
  [document_workflow.clj](../examples/example/document_workflow.clj) does with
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
[`tilakone.registry`](registry.md), e.g. an `:input?` key on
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
[design notes](design-notes.md#offering-signals-a-query-flag-for-guards).
