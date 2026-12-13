(ns example.re-frame-contacts
  "A contact list in a re-frame app, where each contact is edited in place,
  in a form of its own. Many forms are in app-db at once, each with its own
  state, and one machine runs them all:

  - The contacts are in app-db under `[:contacts id]`, each with its own
    `:state`: `:viewing`, `:editing` or `:saving`. Several contacts can be
    edited and saved at the same time. A save can be cancelled while it's in
    flight, which goes back to the draft.
  - After a save, the contact shows a note that it's saved, for a few seconds:
    `:viewing` has the substates `:idle` and `:just-saved`, whose `:enter`
    action starts a timer with `:dispatch-later`. `:edit` is a transition of
    `:viewing`, so it works from both.
  - The machine's value is the effects map with the contact's id,
    `{:db db, :id id}`, and the `:get-state` and `:set-state` options read and
    write the state of that contact. So the machine is compiled once, the guards
    and actions see the whole app-db (an email must be unique among all the
    contacts), and the actions can add effects. The handler takes the `:id`
    out before returning the effects.
  - Signals go to a contact with `[::signal id signal]`. The responses of the
    server are sent to the contact the request was for.
  - Each contact counts its own requests and timers, and the
    `[:current? :request-id]` and `[:current? :timer-id]` guards drop the
    signals of old ones: the response to a cancelled save, or the timeout of
    an earlier save's note, which would cut the next note short.
  - The machine is compiled with `:unhandled :ignore`, so e.g. a double click on
    save is ignored.
  - Subscriptions ask the machine about one contact (which signals are allowed
    now) or about all of them (how many are being edited).

  The views are hiccup for Reagent. The tests run it all on the JVM, with
  re-frame's JVM support and the effects replaced."
  (:require [clojure.string :as str]
            [re-frame.core :as rf]
            [tilakone.core :as tk]
            [tilakone.registry :as registry]))

;;
;; The contacts in app-db
;;

(defn- contact [fx] (get-in fx [:db :contacts (:id fx)]))

(defn- update-contact [fx f & args]
  (apply update-in fx [:db :contacts (:id fx)] f args))

(defn- add-fx [fx effect]
  (update fx :fx (fnil conj []) effect))

(defn draft-errors
  "What's wrong with the draft of the contact `id`. The email is checked
  against all the other contacts, so this needs the whole app-db."
  [db id]
  (let [{:keys [name email]} (get-in db [:contacts id :draft])
        taken?               (some (fn [[other c]]
                                     (and (not= id other)
                                          (= (str/lower-case email) (str/lower-case (:email c)))))
                                   (:contacts db))]
    (cond-> {}
      (str/blank? name)                           (assoc :name "Enter a name")
      (not (re-matches #"[^@\s]+@[^@\s]+" email)) (assoc :email "Enter an email address")
      taken?                                      (assoc :email "Another contact has this email"))))

;;
;; The machine, one for all the contacts
;;

(def chart
  {:states [{:name        :viewing
             ; From both substates:
             :transitions [{:on :edit, :to :editing, :actions [:start-draft]}]
             :states      [{:name :idle}
                           ; Shows a "Saved" note for a while:
                           {:name        :just-saved
                            :enter       {:actions [:start-timer]}
                            :transitions [{:on :timeout, :to :idle, :guards [[:current? :timer-id]]}]}]}
            {:name        :editing
             :transitions [{:on :change, :actions [:set-field]}
                           {:on :save, :to :saving, :guards [:valid?]}
                           ; An invalid draft stays, and shows what's wrong:
                           {:on :save, :actions [:show-errors]}
                           {:on :cancel, :to :viewing, :actions [:discard-draft]}]}
            {:name        :saving
             :enter       {:actions [:clear-error :send-save]}
             :transitions [{:on      :saved, :to :just-saved, :guards [[:current? :request-id]]
                            :actions [:apply-draft]}
                           ; Back to the draft; the response to the request is dropped:
                           {:on :cancel, :to :editing}
                           {:on      :failed, :to :editing, :guards [[:current? :request-id]]
                            :actions [:record-error]}]}]})

(def guards-and-actions
  {:guards  {:valid?   {:desc "The draft is valid"
                        :fn   (fn [_ fx] (empty? (draft-errors (:db fx) (:id fx))))}
             :current? {:desc "The signal is for the contact's latest request or timer, e.g. [:current? :request-id]"
                        :fn   (fn [{[_ k] :guard, :keys [signal]} fx]
                                (= (get signal k) (get (contact fx) k)))}}
   :actions {:start-draft   {:fn (fn [_ fx]
                                   (update-contact fx #(assoc % :draft (select-keys % [:name :email])
                                                              :show-errors? false
                                                              :error nil)))}
             :set-field     {:fn (fn [{{:keys [field value]} :signal} fx]
                                   (update-contact fx assoc-in [:draft field] value))}
             :show-errors   {:fn (fn [_ fx] (update-contact fx assoc :show-errors? true))}
             :discard-draft {:fn (fn [_ fx] (update-contact fx dissoc :draft :show-errors? :error))}
             :clear-error   {:fn (fn [_ fx] (update-contact fx assoc :error nil))}
             :record-error  {:fn (fn [{:keys [signal]} fx] (update-contact fx assoc :error (:message signal)))}
             :send-save     {:fn (fn [_ fx]
                                   (let [fx (update-contact fx update :request-id (fnil inc 0))
                                         {:keys [request-id draft]} (contact fx)]
                                     (add-fx fx [::save {:id         (:id fx)
                                                         :request-id request-id
                                                         :contact    draft}])))}
             :start-timer   {:fn (fn [_ fx]
                                   (let [fx       (update-contact fx update :timer-id (fnil inc 0))
                                         timer-id (:timer-id (contact fx))]
                                     (add-fx fx [:dispatch-later {:ms       3000
                                                                  :dispatch [::signal (:id fx) {:type     :timeout
                                                                                                :timer-id timer-id}]}])))}
             :apply-draft   {:fn (fn [_ fx]
                                   (update-contact fx #(-> %
                                                           (merge (:draft %))
                                                           (dissoc :draft :show-errors? :error))))}}})

(def contacts-machine
  (registry/compile chart guards-and-actions
                    {; The state of the contact whose id is in the value:
                     :get-state (fn [_ fx] (:state (contact fx)))
                     :set-state (fn [_ fx state] (update-contact fx assoc :state state))
                     :match?    (fn [signal on] (= (:type signal) on))
                     :unhandled :ignore}))

(defn- fx-for
  "The machine's value for the contact `id`."
  [db id]
  {:db db, :id id})

;;
;; Events and effects
;;

(def initial-state
  "`{:viewing :idle}`: a state with substates is current in one of them."
  (tk/leaves->state contacts-machine #{:idle}))

(defn handle-signal [{:keys [db]} [_ id signal]]
  (-> (tk/apply-signal contacts-machine (fx-for db id) signal)
      ; Not an effect:
      (dissoc :id)))

(rf/reg-event-db
 ::init
 (fn [db [_ contacts]]
   (assoc db :contacts (into {}
                             (for [c contacts]
                               [(:id c) (assoc c :state initial-state)])))))

(rf/reg-event-fx ::signal handle-signal)

(rf/reg-fx
 ::save
 (fn [{:keys [id request-id contact]}]
   #?(:cljs (let [failed #(rf/dispatch [::signal id {:type :failed, :request-id request-id, :message %}])]
              (-> (js/fetch (str "/api/contacts/" id) #js {:method  "PUT"
                                                           :headers #js {"Content-Type" "application/json"}
                                                           :body    (js/JSON.stringify (clj->js contact))})
                  (.then (fn [response]
                           (if (.-ok response)
                             (rf/dispatch [::signal id {:type :saved, :request-id request-id}])
                             (failed "The server didn't accept the changes"))))
                  (.catch (fn [_] (failed "Couldn't reach the server, try again")))))
      :clj  (throw (ex-info "::save only runs in the browser; replace it in tests"
                            {:id id, :request-id request-id, :contact contact})))))

;;
;; Subscriptions
;;

(rf/reg-sub
 ::contact-ids
 (fn [db _] (sort (keys (:contacts db)))))

(rf/reg-sub
 ::contact
 (fn [db [_ id]] (get-in db [:contacts id])))

(rf/reg-sub
 ::state
 (fn [db [_ id]] (tk/current-state contacts-machine (fx-for db id))))

(rf/reg-sub
 ::in-state?
 (fn [db [_ id state-name]] (tk/in-state? contacts-machine (fx-for db id) state-name)))

(rf/reg-sub
 ::draft-field
 (fn [[_ id] _] (rf/subscribe [::contact id]))
 (fn [contact [_ _ k]] (get-in contact [:draft k])))

(rf/reg-sub
 ::field-error
 (fn [db [_ id k]]
   (when (get-in db [:contacts id :show-errors?])
     (get (draft-errors db id) k))))

(rf/reg-sub
 ::error
 (fn [[_ id] _] (rf/subscribe [::contact id]))
 (fn [contact _] (:error contact)))

; Whether a signal of the type would be taken by the contact now.
(rf/reg-sub
 ::allowed?
 (fn [db [_ id type]]
   (some? (tk/transfers-to contacts-machine (fx-for db id) {:type type}))))

; A query over all the forms: how many contacts have unsaved changes.
(rf/reg-sub
 ::unsaved-count
 (fn [db _]
   (count (remove #(tk/in-state? contacts-machine (fx-for db %) :viewing)
                  (keys (:contacts db))))))

;;
;; Views
;;

(defn- target-value [e]
  #?(:cljs (.. e -target -value)
     :clj  e))

(defn- dispatcher [id type]
  #(rf/dispatch [::signal id {:type type}]))

(defn draft-input [id k label]
  (let [value     @(rf/subscribe [::draft-field id k])
        error     @(rf/subscribe [::field-error id k])
        editable? @(rf/subscribe [::allowed? id :change])]
    [:label label
     [:input {:value     value
              :disabled  (not editable?)
              :on-change #(rf/dispatch [::signal id {:type :change, :field k, :value (target-value %)}])}]
     (when error
       [:span.error error])]))

(defn contact-row [id]
  (let [{:keys [name email]} @(rf/subscribe [::contact id])]
    (if @(rf/subscribe [::in-state? id :viewing])
      [:li
       [:span.name name] [:span.email email]
       (when @(rf/subscribe [::in-state? id :just-saved])
         [:span.saved "Saved"])
       [:button {:on-click (dispatcher id :edit)} "Edit"]]
      [:li
       [draft-input id :name "Name"]
       [draft-input id :email "Email"]
       (when-let [error @(rf/subscribe [::error id])]
         [:p.error error])
       [:button {:disabled (not @(rf/subscribe [::allowed? id :save])), :on-click (dispatcher id :save)}
        (if @(rf/subscribe [::in-state? id :saving]) "Saving…" "Save")]
       [:button {:disabled (not @(rf/subscribe [::allowed? id :cancel])), :on-click (dispatcher id :cancel)}
        "Cancel"]])))

(defn contact-list []
  (let [unsaved @(rf/subscribe [::unsaved-count])]
    [:div
     (when (pos? unsaved)
       [:p.unsaved unsaved " contact(s) with unsaved changes"])
     (into [:ul]
           (for [id @(rf/subscribe [::contact-ids])]
             ^{:key id} [contact-row id]))]))
