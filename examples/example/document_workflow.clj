(ns example.document-workflow
  "A realistic workflow, where both the machine definitions and the entities
  they control live in a database:

  - Each customer has its own document approval process, stored as EDN. The
    definition describes its own data with Malli schemas: which guards, actions
    and signals it uses, and what a document must have in each state.
  - Guards and actions are data with parameters, interpreted by the code.
  - Signals carry data: who did it, and a comment.
  - Each document stores its current state, and the customer and version of the
    definition it follows, under `:workflow`, and a history of its transitions.
  - The compiled machine checks the signals and the documents: a document
    is never saved in a state it doesn't fit.

  The database is simulated with atoms."
  (:require [clojure.edn :as edn]
            [malli.core :as m]
            [malli.error :as me]
            [tilakone.core :as tk]
            [tilakone.malli :as tkm]
            [tilakone.mermaid :as mermaid]))

;;
;; Stored in the database: definitions per customer and version, as EDN.
;;
;; Guards are vectors, `[:has-role :reviewer]`, actions are maps,
;; `{:type :notify, :to :reviewer}`: any data works, as long as `guard?` and
;; `action!` know what it means. The definition's `:guard-schema` and
;; `:action-schema` say exactly what this process may use, so a misspelled guard
;; is caught when a definition is checked. Its `:signal-schema` describes the
;; signals, and each state's `:value-schema` what a document in that state must
;; have, on top of the `Document` schema in the code.
;;
;; The guard schema dispatches on `first`, a function. Malli evaluates it with
;; sci, so it can be stored as data too: add `org.babashka/sci` to your
;; dependencies. Without sci, use e.g. an `:or` of tuples instead. Malli
;; predicates are symbols in stored schemas: `'pos-int?`, not `pos-int?`.
;;

(def definition-v1
  (pr-str
   {:guard-schema  [:multi {:dispatch 'first}
                    [:has-role [:tuple [:= :has-role] [:enum :author :reviewer]]]
                    [:not-submitter [:tuple [:= :not-submitter]]]]
    :action-schema [:multi {:dispatch :type}
                    [:record [:map [:type [:= :record]] [:key :keyword]]]
                    [:notify [:map [:type [:= :notify]] [:to [:enum :reviewer :submitter]]]]
                    [:store-comment [:map [:type [:= :store-comment]]]]]
    :signal-schema [:map
                    [:type [:enum :submit :approve :reject :withdraw]]
                    [:by [:map [:id :string] [:roles [:set :keyword]]]]
                    [:comment {:optional true} :string]]
    :states        [{:name        :draft
                     :transitions [{:on      :submit
                                    :to      :in-review
                                    :actions [{:type :record, :key :submitted-by}
                                              {:type :notify, :to :reviewer}]}]}
                    {:name         :in-review
                     :value-schema [:map [:title :string] [:amount 'pos-int?] [:submitted-by :string]]
                     :transitions  [{:on      :approve
                                     :to      :approved
                                     :guards  [[:has-role :reviewer] [:not-submitter]]
                                     :actions [{:type :record, :key :approved-by}
                                               {:type :notify, :to :submitter}]}
                                    {:on      :reject
                                     :to      :draft
                                     :guards  [[:has-role :reviewer]]
                                     :actions [{:type :store-comment}
                                               {:type :notify, :to :submitter}]}]}
                    {:name         :approved
                     :value-schema [:map [:title :string] [:amount 'pos-int?] [:approved-by :string]]
                     :transitions  []}]}))

(def definition-v2
  "Version 2: the submitter can withdraw a document from review. Built from
  version 1 with `tk/update-state`."
  (-> definition-v1
      (edn/read-string)
      (tk/update-state :in-review update :transitions conj {:on      :withdraw
                                                            :to      :draft
                                                            :guards  [[:has-role :author]]
                                                            :actions [{:type :notify, :to :reviewer}]})
      (pr-str)))

(def definitions
  "[customer version] -> the stored definition"
  (atom {[:acme 1] definition-v1}))

(def documents
  "id -> document"
  (atom {}))

;;
;; In the code: the schema of all documents, and what the guards, actions and
;; signals mean.
;;

(def Document
  [:map
   [:id :int]
   [:title {:optional true} :string]
   [:amount {:optional true} pos-int?]
   [:workflow [:map [:customer :keyword] [:version pos-int?] [:state :keyword]]]
   [:submitted-by {:optional true} :string]
   [:approved-by {:optional true} :string]
   [:comment {:optional true} :string]
   [:notifications {:optional true} [:vector [:map [:to :keyword] [:about :keyword] [:by :string]]]]
   [:history {:optional true} [:vector [:map [:from :keyword] [:to :keyword] [:signal :keyword] [:by :string]]]]])

(def validation
  "Checks the definitions, and at runtime the signals and the documents:
  `Document`, with each state's own `:value-schema` on top."
  (tkm/create {:value-schema Document}))

(defn signal-type [signal] (:type signal))

(defn match? [signal on]
  (= (signal-type signal) on))

(defn guard? [{:keys [guard signal]} doc]
  (let [[guard-type arg] guard
        user             (:by signal)]
    (case guard-type
      :has-role      (contains? (:roles user) arg)
      :not-submitter (not= (:id user) (:submitted-by doc)))))

(defn action! [{:keys [action signal]} doc]
  (let [user (:by signal)]
    (case (:type action)
      :record        (assoc doc (:key action) (:id user))
      :store-comment (cond-> doc (:comment signal) (assoc :comment (:comment signal)))
      :notify        (update doc :notifications (fnil conj [])
                             {:to    (:to action)
                              :about (signal-type signal)
                              :by    (:id user)}))))

;;
;; Loading a definition: attach the code, check it, and compile it. Stored
;; versions never change, so the compiled machine can be cached forever per
;; customer and version.
;;

(def machine-for
  (memoize
   (fn [customer version]
     (tk/compile (edn/read-string (get @definitions [customer version]))
                 {:guard?     guard?
                  :action!    action!
                  :match?     match?
                  :state-path [:workflow :state]
                  :validation validation}))))

;;
;; Saving a new definition version: check it first, and report the errors as
;; data, e.g. to the person editing the process.
;;

(defn save-definition! [customer version machine-edn]
  (if-let [errors (tk/explain (edn/read-string machine-edn) {:validation validation})]
    {:errors (map #(select-keys % [:type :message :schema-errors]) errors)}
    (do (swap! definitions assoc [customer version] machine-edn)
        {:saved [customer version]})))

;;
;; Documents: each one follows the definition version it was created with.
;; Moving documents to a new version is an explicit migration, not something
;; that happens when a definition is edited.
;;

(defn create-document!
  "Creates a document in :draft, following the customer's newest definition.
  Throws if it doesn't match the value schema of :draft."
  [id customer fields]
  (let [version (->> (keys @definitions)
                     (filter (comp #{customer} first))
                     (map second)
                     (apply max))
        machine (machine-for customer version)
        doc     (assoc fields
                       :id id
                       :workflow {:customer customer, :version version, :state :draft})]
    (when-let [explain (m/explain (tkm/value-schema machine {:value-schema Document}) doc)]
      (throw (ex-info "invalid document" {:type ::invalid-document, :errors (me/humanize explain)})))
    (swap! documents assoc id doc)
    doc))

(defn machine-of [doc]
  (let [{:keys [customer version]} (:workflow doc)]
    (machine-for customer version)))

(defn handle-signal!
  "Applies the signal to the document, records the transition in its history,
  and saves it. Throws if the signal is not allowed, or the new document doesn't
  fit its new state; then nothing is saved."
  [id signal]
  (let [doc                              (get @documents id)
        {:keys [value from to]} (tk/transition (machine-of doc) doc signal)
        doc'                             (update value :history (fnil conj [])
                                                 {:from from, :to to, :signal (signal-type signal), :by (:id (:by signal))})]
    (swap! documents assoc id doc')
    doc'))

(def signal-types [:submit :approve :reject :withdraw])

(defn actions-for
  "The signal types the user could send for the document now, e.g. to decide
  which buttons to show."
  [id user]
  (let [doc (get @documents id)]
    (->> (tk/allowed-signals (machine-of doc) doc (for [t signal-types] {:type t, :by user}))
         (mapv signal-type))))

(defn why-not
  "`nil` if the signal would be applied to the document, or why not, e.g. to
  check a filled-in form before sending it. Unlike `actions-for`, it runs the
  actions and checks the new value, so the signal must be complete."
  [id signal]
  (let [doc (get @documents id)]
    (tk/explain-signal (machine-of doc) doc signal)))

(defn diagram
  "The document's process as a Mermaid diagram, its current state marked."
  [id]
  (let [doc (get @documents id)]
    (mermaid/transform (machine-of doc)
                       {:value  doc
                        :label  (fn [x]
                                  (cond
                                    (vector? x) (apply str (interpose " " (map name x)))
                                    (map? x)    (apply str (interpose " " (map name (vals x))))
                                    :else       (name x)))})))

;;
;; Try it:
;;

(def ann {:id "ann", :roles #{:author}})
(def rita {:id "rita", :roles #{:author :reviewer}})

(comment

  (create-document! 1 :acme {:title "Q3 budget", :amount 1200})
  ;=> {:title "Q3 budget", :amount 1200, :id 1
  ;    :workflow {:customer :acme, :version 1, :state :draft}}

  (actions-for 1 ann)
  ;=> [:submit]

  (handle-signal! 1 {:type :submit, :by ann})
  ;=> {... :workflow {... :state :in-review}
  ;    :submitted-by "ann"
  ;    :notifications [{:to :reviewer, :about :submit, :by "ann"}]
  ;    :history [{:from :draft, :to :in-review, :signal :submit, :by "ann"}]}

  (actions-for 1 ann)
  ;=> [], ann isn't a reviewer

  (actions-for 1 rita)
  ;=> [:approve :reject]

  (handle-signal! 1 {:type :reject, :by rita, :comment "Split the costs by quarter"})
  ;=> {... :workflow {... :state :draft}, :comment "Split the costs by quarter", ...}

  (println (diagram 1))
  ;; stateDiagram-v2
  ;;   state "draft" as s0
  ;;   state "in-review" as s1
  ;;   state "approved" as s2
  ;;   s0 --> s1 : submit / record submitted-by, notify reviewer
  ;;   s1 --> s2 : approve [has-role reviewer, not-submitter] / record approved-by, notify submitter
  ;;   s1 --> s0 : reject [has-role reviewer] / store-comment, notify submitter
  ;;   classDef current stroke:#f0a030,stroke-width:4px
  ;;   class s0 current

  ;; Rita can't approve a document she submitted herself:
  (create-document! 2 :acme {:title "Travel", :amount 300})
  (handle-signal! 2 {:type :submit, :by rita})
  (actions-for 2 rita)
  ;=> [:reject]
  (why-not 2 {:type :approve, :by rita})
  ;=> {:type :tilakone.core/rejected-by-guard
  ;    :transitions [{:rejected-by-guards [{:guard [:not-submitter], ...}], ...}], ...}
  (handle-signal! 2 {:type :approve, :by rita})
  ;=> throws: transition from state [:in-review] with signal [{:type :approve, ...}] forbidden by guard(s)
  ;   ex-data: {:type :tilakone.core/rejected-by-guard
  ;             :transitions [{:rejected-by-guards [{:guard [:not-submitter], ...}], ...}], ...}

  ;; A document without an amount can't enter review: the :in-review state's
  ;; value schema requires it. actions-for only runs the guards, so it still
  ;; offers :submit, but why-not applies the signal and says why it would fail:
  (create-document! 4 :acme {:title "No amount"})
  (actions-for 4 ann)
  ;=> [:submit]
  (why-not 4 {:type :submit, :by ann})
  ;=> {:type   :tilakone.core/invalid-value
  ;    :state  :in-review
  ;    :errors [{:schema-errors {:amount ["missing required key"]}, ...}]}

  ;; Sending it anyway throws the same. Nothing is saved, the document stays
  ;; in :draft:
  (handle-signal! 4 {:type :submit, :by ann})
  ;=> throws: invalid value in state :in-review
  ;   ex-data: {:type   :tilakone.core/invalid-value
  ;             :state  :in-review
  ;             :errors [{:type          :tilakone.core/schema-error
  ;                       :schema-errors {:amount ["missing required key"]}, ...}]}

  ;; Signals are checked too:
  (handle-signal! 1 {:type :submit, :by {:id "ann"}})
  ;=> throws: invalid signal ...
  ;   ex-data: {:type   :tilakone.core/invalid-signal
  ;             :errors [{:schema-errors {:by {:roles ["missing required key"]}}, ...}]}

  ;; A new version of the process with a typo is rejected before it's stored:
  (save-definition! :acme 2 (-> definition-v2
                                (edn/read-string)
                                (assoc-in [:states 1 :transitions 0 :guards 0] [:has-rol :reviewer])
                                (pr-str)))
  ;=> {:errors ({:type          :tilakone.core/schema-error
  ;              :message       "state machine does not match schema"
  ;              :schema-errors {:states [nil {:transitions [{:guards [["invalid dispatch value"]]}]}]}})}

  ;; The fixed version is stored. New documents follow it, and the existing ones
  ;; stay on version 1:
  (save-definition! :acme 2 definition-v2)
  ;=> {:saved [:acme 2]}

  (create-document! 3 :acme {:title "Laptops", :amount 4000})
  (handle-signal! 3 {:type :submit, :by ann})
  (actions-for 3 ann)
  ;=> [:withdraw]
  (handle-signal! 3 {:type :withdraw, :by ann})
  ;=> {... :workflow {:customer :acme, :version 2, :state :draft}, ...}

  (actions-for 2 ann)
  ;=> [], document 2 follows version 1, which has no :withdraw
  )
