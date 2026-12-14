# Storing the state

The examples use these machines from the README's
[Substates](../README.md#substates) and
[Parallel states](../README.md#parallel-states):

```clj
(require '[tilakone.core :as tk])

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
```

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
