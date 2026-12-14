# Guards and actions by name

`tilakone.registry` is an optional helper for the usual case: each guard and
action has a name, and a function that implements it. The registry maps the
names to entries, each with a `:fn`, and optional `:desc` and `:schema`:

```clj
(require '[tilakone.core :as tk]
         '[tilakone.registry :as registry])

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
[order_fulfillment.clj](../examples/example/order_fulfillment.clj) uses a
registry this way.
