(ns example.insurance-claim
  "Insurance claims, as a statechart: states with substates, parallel states,
  and final states.

  - An open claim is reported, assessed and decided. `:withdraw` is defined
    once, on `:open`, and works from any state inside it, however deep.
  - The assessment is a parallel state: the inspection, the coverage check
    and the fraud check run side by side, each in its own region. One signal
    can move several regions: `:documents-received` starts both the coverage
    and the fraud check.
  - The fraud check can turn into an investigation, a state with its own
    substates. A confirmed fraud leaves the whole assessment at once, straight
    to `:rejected`.
  - New evidence restarts every check: a transition of the assessment to
    itself enters each region's first state again.
  - Each check ends in a final state (`:type :final`). When all three have
    ended, the assessment is done, and its `:done` transitions decide the
    clear cases without a signal: a small covered claim is approved, a claim
    the policy doesn't cover is rejected.
  - Other claims wait for a handler's decision. `:decide` checks the regions
    itself: its guards look at the other regions' states (`:active`), a guard
    per check. `tk/explain-signal` runs them all, so `why-not` tells every
    check that is still missing.
  - A final state has no transitions of its own: `:reinspect` is on the
    inspection region, with a guard that allows it once the inspection has
    ended.
  - A closed or withdrawn claim is done: `tk/done?`.
  - A claim keeps its innermost states as a set under `:states`, e.g.
    `#{:inspected :covered :cleared}`, like an array column in a database.
    `tk/leaves->state` and `tk/state->leaves` turn it into the current state
    map and back.
  - Value schemas are merged from the top: an inspected claim has a damage
    estimate, an approved one a payout.

  The claims are kept in an atom."
  (:require [tilakone.core :as tk]
            [tilakone.malli :as tkm]
            [tilakone.mermaid :as mermaid]))

;;
;; The process
;;

(def claim-process
  {:value-schema  [:map
                   [:id :int]
                   [:claimed pos-int?]
                   [:states [:set :keyword]]
                   [:damage-estimate {:optional true} pos-int?]
                   [:payout {:optional true} pos-int?]
                   [:evidence {:optional true} [:vector :string]]
                   [:history {:optional true} [:vector :map]]]
   :signal-schema [:multi {:dispatch :type}
                   [:inspection-report [:map [:type :keyword] [:estimate pos-int?]]]
                   [:policy-checked [:map [:type :keyword] [:covered? :boolean]]]
                   [:new-evidence [:map [:type :keyword] [:note :string]]]
                   [:malli.core/default [:map [:type :keyword]]]]
   :states        [{:name        :open
                    :transitions [{:on :withdraw, :to :withdrawn}]
                    :states      [{:name        :reported
                                   :desc        "Reported by the customer"
                                   :transitions [{:on :start-assessment, :to :assessment}]}

                                  {:name        :assessment
                                   :type        :parallel
                                   :desc        "Inspection, coverage and fraud checks, side by side"
                                   :done        [{:to :approved, :guards [:covered :small-claim], :actions [:calculate-payout]}
                                                 {:to :rejected, :guards [:not-covered]}]
                                   :transitions [{:on :new-evidence, :to :assessment, :actions [:record-evidence]}
                                                 {:on      :decide
                                                  :to      :approved
                                                  :guards  [:inspected :policy-checked :cleared :covered]
                                                  :actions [:calculate-payout]}
                                                 {:on :decide, :to :rejected, :guards [:inspected :policy-checked :cleared]}]
                                   :states      [{:name        :inspection
                                                  :transitions [{:on :reinspect, :to :awaiting-inspection, :guards [:inspected]}]
                                                  :states      [{:name        :awaiting-inspection
                                                                 :transitions [{:on :inspection-report, :to :inspected, :actions [:record-estimate]}]}
                                                                {:name         :inspected
                                                                 :type         :final
                                                                 :value-schema [:map [:damage-estimate pos-int?]]}]}
                                                 {:name   :coverage
                                                  :states [{:name        :awaiting-documents
                                                            :transitions [{:on :documents-received, :to :checking-policy}]}
                                                           {:name        :checking-policy
                                                            :transitions [{:on :policy-checked, :to :covered, :guards [:policy-covers]}
                                                                          {:on :policy-checked, :to :not-covered}]}
                                                           {:name :covered, :type :final}
                                                           {:name :not-covered, :type :final}]}
                                                 {:name   :fraud-check
                                                  :states [{:name        :waiting-for-documents
                                                            :transitions [{:on :documents-received, :to :screening}]}
                                                           {:name        :screening
                                                            :transitions [{:on :screening-passed, :to :cleared}
                                                                          {:on :fraud-suspected, :to :investigation}]}
                                                           {:name        :investigation
                                                            :desc        "A special investigator looks into it"
                                                            :transitions [{:on :fraud-confirmed, :to :rejected}]
                                                            :states      [{:name        :gathering-evidence
                                                                           :transitions [{:on :evidence-gathered, :to :under-review}]}
                                                                          {:name        :under-review
                                                                           :transitions [{:on :suspicion-cleared, :to :cleared}]}]}
                                                           {:name :cleared, :type :final}]}]}

                                  {:name   :decision
                                   :states [{:name         :approved
                                             :value-schema [:map [:payout pos-int?]]
                                             :transitions  [{:on :payment-made, :to :closed}]}
                                            {:name        :rejected
                                             :transitions [{:on :appeal, :to :assessment}]}]}]}
                   {:name :closed, :type :final}
                   {:name :withdrawn, :type :final}]})

;;
;; What the guards and actions mean
;;

(def deductible 300)

(def small-claim
  "Covered claims up to this are approved without a handler."
  1000)

(defn match? [signal on]
  (= (:type signal) on))

(defn guard?
  "The guards get the active states as `:active`, so they can check the other
  regions."
  [{:keys [guard signal active]} claim]
  (case guard
    :policy-covers  (:covered? signal)
    :small-claim    (<= (:claimed claim) small-claim)
    :not-covered    (contains? active :not-covered)
    :inspected      (contains? active :inspected)
    :policy-checked (or (contains? active :covered) (contains? active :not-covered))
    :cleared        (contains? active :cleared)
    :covered        (contains? active :covered)))

(defn action! [{:keys [action signal]} claim]
  (case action
    :record-estimate  (assoc claim :damage-estimate (:estimate signal))
    :record-evidence  (update claim :evidence (fnil conj []) (:note signal))
    :calculate-payout (assoc claim :payout (max 1 (- (min (:claimed claim) (:damage-estimate claim)) deductible)))))

;; The claim keeps its innermost states, so the state map is built from them,
;; and back:
(def process
  (tk/compile claim-process
              {:match?     match?
               :guard?     guard?
               :action!    action!
               :get-state  (fn [machine claim] (tk/leaves->state machine (:states claim)))
               :set-state  (fn [machine claim state] (assoc claim :states (tk/state->leaves machine state)))
               :validation (tkm/create)}))

;;
;; Claims
;;

(def claims (atom {}))

(defn report-claim!
  "A new claim, started in the process's first state, `:open`, and so in its
  initial substate. The process's `:set-state` stores it as innermost states:
  `:states #{:reported}`."
  [id claimed]
  (let [claim (tk/start process {:id id, :claimed claimed})]
    (swap! claims assoc id claim)
    claim))

(defn handle-signal!
  "Applies a signal to the claim, with a history entry, and saves it. A signal
  can move several regions at once: the entry tells how many transitions were
  taken."
  [id signal]
  (let [claim                          (get @claims id)
        {:keys [value to transitions]} (tk/transition process claim signal)
        claim'                         (update value :history (fnil conj [])
                                               {:signal      (:type signal)
                                                :to          to
                                                :transitions (count transitions)})]
    (swap! claims assoc id claim')
    claim'))

(defn claims-in
  "The ids of the claims in the state, or in a substate of it, e.g.
  `:awaiting-inspection` for an inspector's work list, or `:investigation`."
  [state-name]
  (sort (for [[id claim] @claims
              :when (tk/in-state? process claim state-name)]
          id)))

(defn next-steps
  "The signals the claim's current states have transitions for, in every
  region and their parents."
  [id]
  (vec (distinct (map :on (tk/current-transitions process (get @claims id))))))

(defn why-not
  "`nil` if the signal would be applied to the claim, or why not. When guards
  reject it, the guards that reject each transition, by its target state,
  e.g. every check a decision still waits for. Else the error, e.g. an invalid
  signal."
  [id signal]
  (let [error (tk/explain-signal process (get @claims id) signal)]
    (if (= ::tk/rejected-by-guard (:type error))
      (into {} (for [{:keys [transition rejected-by-guards]} (:transitions error)]
                 [(:to transition) (mapv :guard rejected-by-guards)]))
      error)))

(defn diagram
  "The process as a Mermaid diagram. With a claim id, the claim's states are
  marked."
  ([] (diagram nil))
  ([id]
   (mermaid/transform process {:value (some->> id (get @claims))})))

;;
;; Try it:
;;

(comment

  (report-claim! 1 2000)
  (handle-signal! 1 {:type :start-assessment})
  ;=> {:id 1, :claimed 2000
  ;    :states #{:awaiting-inspection :awaiting-documents :waiting-for-documents}
  ;    :history [{:signal :start-assessment
  ;               :to {:open {:assessment {:inspection :awaiting-inspection
  ;                                        :coverage :awaiting-documents
  ;                                        :fraud-check :waiting-for-documents}}}
  ;               :transitions 1}]}

  (tk/active-states process (get @claims 1))
  ;=> [:open :assessment :inspection :awaiting-inspection :coverage :awaiting-documents
  ;    :fraud-check :waiting-for-documents]

  ;; One signal, two regions:
  (handle-signal! 1 {:type :documents-received})
  ;=> {... :states #{:awaiting-inspection :checking-policy :screening}
  ;    :history [... {:signal :documents-received, :to {...}, :transitions 2}]}

  ;; What a decision still waits for: every guard that rejects it, not just
  ;; the first:
  (why-not 1 {:type :decide})
  ;=> {:approved [:inspected :policy-checked :cleared :covered]
  ;    :rejected [:inspected :policy-checked :cleared]}

  (claims-in :awaiting-inspection)
  ;=> (1)

  (handle-signal! 1 {:type :inspection-report, :estimate 1500})
  (handle-signal! 1 {:type :policy-checked, :covered? true})

  ;; Not all checks are done:
  (why-not 1 {:type :decide})
  ;=> {:approved [:cleared], :rejected [:cleared]}
  (handle-signal! 1 {:type :decide})
  ;=> throws: transition from state [[:inspected :covered :screening]] with signal
  ;   [{:type :decide}] forbidden by guard(s)

  ;; All checks have ended, but the claim is too big to approve without a
  ;; handler: the assessment is done, and waits for :decide.
  (handle-signal! 1 {:type :screening-passed})
  ;=> {... :states #{:inspected :covered :cleared} ...}
  (handle-signal! 1 {:type :decide})
  ;=> {... :states #{:approved}, :damage-estimate 1500, :payout 1200 ...}

  (handle-signal! 1 {:type :payment-made})
  ;=> {... :states #{:closed} ...}
  (tk/done? process (get @claims 1))
  ;=> true

  ;; A small covered claim is approved when its last check ends, without
  ;; :decide. The :done transition is a second step of the same signal:
  (report-claim! 4 600)
  (handle-signal! 4 {:type :start-assessment})
  (handle-signal! 4 {:type :documents-received})
  (handle-signal! 4 {:type :inspection-report, :estimate 500})
  (handle-signal! 4 {:type :policy-checked, :covered? true})
  (handle-signal! 4 {:type :screening-passed})
  ;=> {... :states #{:approved}, :payout 200
  ;    :history [... {:signal :screening-passed, :to {:open {:decision :approved}}, :transitions 2}]}

  ;; A claim the policy doesn't cover is rejected the same way, whatever its
  ;; size:
  (report-claim! 5 5000)
  (handle-signal! 5 {:type :start-assessment})
  (handle-signal! 5 {:type :documents-received})
  (handle-signal! 5 {:type :inspection-report, :estimate 4000})
  (handle-signal! 5 {:type :screening-passed})
  (handle-signal! 5 {:type :policy-checked, :covered? false})
  ;=> {... :states #{:rejected} ...}

  ;; New evidence restarts every check:
  (report-claim! 2 5000)
  (handle-signal! 2 {:type :start-assessment})
  (handle-signal! 2 {:type :documents-received})
  (handle-signal! 2 {:type :inspection-report, :estimate 4000})
  (handle-signal! 2 {:type :new-evidence, :note "Photos of earlier damage"})
  ;=> {... :states #{:awaiting-inspection :awaiting-documents :waiting-for-documents}
  ;    :evidence ["Photos of earlier damage"] ...}

  ;; A fraud investigation, and a confirmed fraud leaves the whole assessment:
  (handle-signal! 2 {:type :documents-received})
  (handle-signal! 2 {:type :fraud-suspected})
  (claims-in :investigation)
  ;=> (2)
  (handle-signal! 2 {:type :fraud-confirmed})
  ;=> {... :states #{:rejected} ...}

  ;; An appeal starts the assessment again:
  (handle-signal! 2 {:type :appeal})
  ;=> {... :states #{:awaiting-inspection :awaiting-documents :waiting-for-documents} ...}

  ;; :withdraw works from anywhere in an open claim:
  (handle-signal! 2 {:type :withdraw})
  ;=> {... :states #{:withdrawn} ...}

  ;; An inspection report needs an estimate:
  (report-claim! 3 800)
  (handle-signal! 3 {:type :start-assessment})
  (why-not 3 {:type :inspection-report})
  ;=> {:type :tilakone.core/invalid-signal, ...}
  (handle-signal! 3 {:type :inspection-report})
  ;=> throws: invalid signal

  (println (diagram 3)))
