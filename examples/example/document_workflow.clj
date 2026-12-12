(ns example.document-workflow
  "A realistic workflow, where both the FSM definitions and the entities they
  control live in a database:

  - Each customer has its own document approval process, stored as EDN together
    with Malli schema options that describe its guards and actions.
  - Guards and actions are data with parameters, interpreted by the code.
  - Signals carry data: who did it, and a comment.
  - Each document stores its current state, and the customer and version of the
    definition it follows, under `:workflow`.
  - The documents have a schema in the code, and each state can add its own
    entry requirements, stored with the definition: a document can only enter
    review with a title and an amount. A guard checks them before the
    transition, using the target state it gets from tilakone.

  The database is simulated with atoms."
  (:require [clojure.edn :as edn]
            [malli.core :as m]
            [malli.error :as me]
            [tilakone.core :as tk]
            [tilakone.malli :as tkm]))

;;
;; Stored in the database: definitions per customer and version, as EDN.
;;
;; Guards are vectors, `[:has-role :reviewer]`, actions are maps,
;; `{:type :notify, :to :reviewer}`: any data works, as long as `guard?` and
;; `action!` know what it means. The schema options describe exactly what this
;; customer's process may use, so a misspelled guard is caught when the
;; definition is checked.
;;
;; States can carry their own data too: here a `:schema` with what a document
;; must have to enter the state. The `[:matches-state-schema]` guard in the
;; state's `:enter` checks it before the transition. As guards run before the
;; actions, it can only require what the document has before the transition,
;; not fields that the actions set, like `:submitted-by`.
;;
;; The guard schema dispatches on `first`, a function. Malli evaluates it with
;; sci, so it can be stored as data too: add `org.babashka/sci` to your
;; dependencies. Without sci, use e.g. an `:or` of tuples instead.
;;

(def schema-options
  (pr-str
   {:guard  [:multi {:dispatch 'first}
             [:has-role [:tuple [:= :has-role] [:enum :author :reviewer]]]
             [:not-submitter [:tuple [:= :not-submitter]]]
             [:matches-state-schema [:tuple [:= :matches-state-schema]]]]
    :action [:multi {:dispatch :type}
             [:record [:map [:type [:= :record]] [:key :keyword]]]
             [:notify [:map [:type [:= :notify]] [:to [:enum :reviewer :submitter]]]]
             [:store-comment [:map [:type [:= :store-comment]]]]]
    :signal [:enum :submit :approve :reject :withdraw]}))

(def definition-v1
  (pr-str
   {:states [{:name        :draft
              :transitions [{:on      :submit
                             :to      :in-review
                             :actions [{:type :record, :key :submitted-by}
                                       {:type :notify, :to :reviewer}]}]}
             {:name        :in-review
              :schema      [:map [:title :string] [:amount 'pos-int?]]
              :enter       {:guards [[:matches-state-schema]]}
              :transitions [{:on      :approve
                             :to      :approved
                             :guards  [[:has-role :reviewer] [:not-submitter]]
                             :actions [{:type :record, :key :approved-by}
                                       {:type :notify, :to :submitter}]}
                            {:on      :reject
                             :to      :draft
                             :guards  [[:has-role :reviewer]]
                             :actions [{:type :store-comment}
                                       {:type :notify, :to :submitter}]}]}
             {:name        :approved
              :schema      [:map [:title :string] [:amount 'pos-int?]]
              :enter       {:guards [[:matches-state-schema]]}
              :transitions []}]}))

(def definition-v2
  "Version 2: the submitter can withdraw a document from review."
  (-> definition-v1
      (edn/read-string)
      (update-in [:states 1 :transitions] conj {:on      :withdraw
                                                :to      :draft
                                                :guards  [[:has-role :author]]
                                                :actions [{:type :notify, :to :reviewer}]})
      (pr-str)))

(def definitions
  "[customer version] -> the stored definition"
  (atom {[:acme 1] {:fsm definition-v1, :schema schema-options}}))

(def documents
  "id -> document"
  (atom {}))

;;
;; In the code: the schema of all documents. The states add their own entry
;; requirements on top of it.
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
   [:notifications {:optional true} [:vector [:map [:to :keyword] [:about :keyword] [:by :string]]]]])

(def ^:private explainer (memoize m/explainer))

(defn- state-schema [fsm state-name]
  (some #(when (= state-name (:name %)) (:schema %)) (:states fsm)))

(defn check-document!
  "Throws if the document doesn't match `Document`, or the schema of its
  current state."
  [fsm doc]
  (let [state-name (tk/current-state fsm doc)]
    (when-let [explain (or ((explainer Document) doc)
                           (some-> (state-schema fsm state-name) (explainer) (as-> e (e doc))))]
      (throw (ex-info (str "invalid document in state " (pr-str state-name))
                      {:type   ::invalid-document
                       :state  state-name
                       :errors (me/humanize explain)})))
    doc))

;;
;; In the code: what the guards, actions and signals mean.
;;

(defn signal-type [signal] (:type signal))

(defn match? [signal on]
  (= (signal-type signal) on))

(defn guard?
  "`:to-state` is the target state of the transition being taken."
  [{:keys [guard signal to-state] :as fsm} doc]
  (let [[guard-type arg] guard
        user             (:by signal)]
    (case guard-type
      :has-role             (contains? (:roles user) arg)
      :not-submitter        (not= (:id user) (:submitted-by doc))
      :matches-state-schema (if-let [schema (state-schema fsm to-state)]
                              (nil? ((explainer schema) doc))
                              true))))

(defn action! [{:keys [action signal]} doc]
  (let [user (:by signal)]
    (case (:type action)
      :record        (assoc doc (:key action) (:id user))
      :store-comment (assoc doc :comment (:comment signal))
      :notify        (update doc :notifications (fnil conj [])
                             {:to    (:to action)
                              :about (signal-type signal)
                              :by    (:id user)}))))

;;
;; Loading a definition: attach the code, check it against its own schema
;; options, and compile it. Stored versions never change, so the compiled FSM
;; can be cached forever per customer and version.
;;

(def fsm-for
  (memoize
   (fn [customer version]
     (let [{:keys [fsm schema]} (get @definitions [customer version])]
       (tk/compile (edn/read-string fsm)
                   {:guard?     guard?
                    :action!    action!
                    :match?     match?
                    :state-path [:workflow :state]
                    :validation (tkm/create (edn/read-string schema))})))))

;;
;; Saving a new definition version: check it first, and report the errors as
;; data, e.g. to the person editing the process.
;;

(defn- state-schema-errors
  "The states' own schemas must be valid Malli schemas."
  [fsm]
  (for [{state-name :name, schema :schema} (:states fsm)
        :when schema
        :let [error (try (m/schema schema) nil
                         (catch Exception e (ex-message e)))]
        :when error]
    {:type    ::invalid-state-schema
     :message (str "state " (pr-str state-name) " has an invalid :schema: " error)}))

(defn save-definition! [customer version fsm-edn]
  (let [schema (:schema (get @definitions [customer 1]))
        fsm    (edn/read-string fsm-edn)
        errors (or (tk/explain fsm {:validation (tkm/create (edn/read-string schema))})
                   (seq (state-schema-errors fsm)))]
    (if errors
      {:errors (map #(select-keys % [:type :message :schema-errors]) errors)}
      (do (swap! definitions assoc [customer version] {:fsm fsm-edn, :schema schema})
          {:saved [customer version]}))))

;;
;; Documents: each one follows the definition version it was created with.
;; Moving documents to a new version is an explicit migration, not something
;; that happens when a definition is edited.
;;

(defn create-document! [id customer fields]
  (let [version (->> (keys @definitions)
                     (filter (comp #{customer} first))
                     (map second)
                     (apply max))
        doc     (assoc fields
                       :id id
                       :workflow {:customer customer, :version version, :state :draft})]
    (check-document! (fsm-for customer version) doc)
    (swap! documents assoc id doc)
    doc))

(defn fsm-of [doc]
  (let [{:keys [customer version]} (:workflow doc)]
    (fsm-for customer version)))

(defn handle-signal!
  "Applies the signal to the document, checks the result against the schemas,
  and saves it. Throws if the signal is not allowed, or the document isn't
  valid in its new state; then nothing is saved."
  [id signal]
  (let [doc  (get @documents id)
        fsm  (fsm-of doc)
        doc' (check-document! fsm (tk/apply-signal fsm doc signal))]
    (swap! documents assoc id doc')
    doc'))

(defn allowed?
  "Would the signal be allowed? E.g. to decide which buttons to show."
  [id signal]
  (let [doc (get @documents id)]
    (some? (tk/transfers-to (fsm-of doc) doc signal))))

;;
;; Try it:
;;

(def ann {:id "ann", :roles #{:author}})
(def rita {:id "rita", :roles #{:author :reviewer}})

(comment

  (create-document! 1 :acme {:title "Q3 budget", :amount 1200})
  ;=> {:title "Q3 budget", :amount 1200, :id 1
  ;    :workflow {:customer :acme, :version 1, :state :draft}}

  (allowed? 1 {:type :approve, :by rita})
  ;=> false, there's no :approve transition in :draft

  (handle-signal! 1 {:type :submit, :by ann})
  ;=> {... :workflow {... :state :in-review}
  ;    :submitted-by "ann"
  ;    :notifications [{:to :reviewer, :about :submit, :by "ann"}]}

  (allowed? 1 {:type :approve, :by ann})
  ;=> false, ann isn't a reviewer

  (handle-signal! 1 {:type :reject, :by rita, :comment "Split the costs by quarter"})
  ;=> {... :workflow {... :state :draft}, :comment "Split the costs by quarter", ...}

  ;; Rita can't approve a document she submitted herself:
  (create-document! 2 :acme {:title "Travel", :amount 300})
  (handle-signal! 2 {:type :submit, :by rita})
  (handle-signal! 2 {:type :approve, :by rita})
  ;=> throws: transition from state [:in-review] with signal [{:type :approve, ...}] forbidden by guard(s)
  ;   ex-data: {:type :tilakone.core/rejected-by-guard
  ;             :transitions [{:rejected-by-guards [{:guard [:not-submitter], ...}], ...}], ...}

  ;; A document without an amount can't enter review: the :in-review state's
  ;; schema requires it. The guard checks it before the transition, so the
  ;; :submit button isn't offered, and the document stays in :draft.
  (create-document! 4 :acme {:title "No amount"})

  (allowed? 4 {:type :submit, :by ann})
  ;=> false

  (handle-signal! 4 {:type :submit, :by ann})
  ;=> throws: transition from state [:draft] with signal [{:type :submit, ...}] forbidden by guard(s)
  ;   ex-data: {:type :tilakone.core/rejected-by-guard
  ;             :transitions [{:rejected-by-guards [{:guard [:matches-state-schema], ...}], ...}], ...}

  ;; The documents' own schema is checked too:
  (create-document! 5 :acme {:title "Lots", :amount "lots"})
  ;=> throws: invalid document in state :draft
  ;   ex-data: {... :errors {:amount ["should be a positive int"]}}

  ;; A new version of the process with a typo is rejected before it's stored:
  (save-definition! :acme 2 (clojure.string/replace definition-v2 ":has-role" ":has-rol"))
  ;=> {:errors ({:type          :tilakone.core/schema-error
  ;              :message       "FSM does not match schema"
  ;              :schema-errors {:states [nil {:transitions [{:guards [["invalid dispatch value"]]}
  ;                                                          ...]}]}})}

  ;; The fixed version is stored. New documents follow it, and the existing ones
  ;; stay on version 1:
  (save-definition! :acme 2 definition-v2)
  ;=> {:saved [:acme 2]}

  (create-document! 3 :acme {:title "Laptops", :amount 4000})
  (handle-signal! 3 {:type :submit, :by ann})
  (handle-signal! 3 {:type :withdraw, :by ann})
  ;=> {... :workflow {:customer :acme, :version 2, :state :draft}, ...}

  (allowed? 2 {:type :withdraw, :by rita})
  ;=> false, document 2 follows version 1
  )

