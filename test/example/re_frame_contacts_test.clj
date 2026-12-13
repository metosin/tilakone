(ns example.re-frame-contacts-test
  "Runs examples/example/re_frame_contacts.cljc on the JVM, with re-frame's
  JVM support. The save request and the timers are replaced with effects that
  record what they were given, and the test sends their signals itself."
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [re-frame.core :as rf]
            [re-frame.loggers :as loggers]
            [tilakone.core :as tk]
            [example.re-frame-contacts :as contacts]))

(def ^:private saves (atom []))
(def ^:private timers (atom []))

(use-fixtures :each
  (fn [test]
    (let [restore (rf/make-restore-fn)]
      (reset! saves [])
      (reset! timers [])
      ; Without the warnings about overwriting the handlers:
      (let [loggers (loggers/get-loggers)]
        (rf/set-loggers! {:warn (constantly nil)})
        (rf/reg-fx ::contacts/save #(swap! saves conj %))
        (rf/reg-fx :dispatch-later #(swap! timers conj %))
        (rf/set-loggers! loggers))
      (try
        (rf/dispatch-sync [::contacts/init [{:id 1, :name "Ann", :email "ann@example.com"}
                                            {:id 2, :name "Bob", :email "bob@example.com"}
                                            {:id 3, :name "Cid", :email "cid@example.com"}]])
        (test)
        (finally
          (restore))))))

(defn- signal! [id signal]
  (rf/dispatch-sync [::contacts/signal id signal]))

(defn- change! [id field value]
  (signal! id {:type :change, :field field, :value value}))

(defn- sub [query]
  @(rf/subscribe query))

(defn- states
  "The innermost state of each contact."
  []
  (into {} (for [id (sub [::contacts/contact-ids])]
             [id (first (tk/state->leaves contacts/contacts-machine (sub [::contacts/state id])))])))

(defn- last-save [id]
  (last (filter #(= id (:id %)) @saves)))

(defn- respond! [id type & {:as more}]
  (signal! id (merge {:type type, :request-id (:request-id (last-save id))} more)))

(deftest each-contact-has-its-own-state-test
  (testing "editing one contact doesn't touch the others"
    (signal! 1 {:type :edit})
    (is (= {1 :editing, 2 :idle, 3 :idle} (states)))
    (is (= 1 (sub [::contacts/unsaved-count])))
    (is (true? (sub [::contacts/allowed? 1 :save])))
    (is (false? (sub [::contacts/allowed? 2 :save]))))

  (testing "a signal for a contact in the wrong state is ignored"
    (signal! 2 {:type :save})
    (change! 2 :name "Robert")
    (is (= {1 :editing, 2 :idle, 3 :idle} (states)))
    (is (nil? (sub [::contacts/draft-field 2 :name]))))

  (testing "two contacts are edited and saved at the same time"
    (signal! 2 {:type :edit})
    (change! 1 :name "Anna")
    (change! 2 :email "robert@example.com")
    (is (= "Anna" (sub [::contacts/draft-field 1 :name])))
    (is (= "Bob" (sub [::contacts/draft-field 2 :name])))
    (signal! 1 {:type :save})
    (signal! 2 {:type :save})
    (is (= {1 :saving, 2 :saving, 3 :idle} (states)))
    (is (= [{:id 1, :request-id 1, :contact {:name "Anna", :email "ann@example.com"}}
            {:id 2, :request-id 1, :contact {:name "Bob", :email "robert@example.com"}}]
           @saves)))

  (testing "the responses arrive in any order, each to its own contact"
    (respond! 2 :saved)
    (is (= {1 :saving, 2 :just-saved, 3 :idle} (states)))
    (is (= {:id         2, :name "Bob", :email "robert@example.com", :state {:viewing :just-saved}
            :request-id 1, :timer-id 1}
           (sub [::contacts/contact 2])))
    (respond! 1 :saved)
    (is (= {1 :just-saved, 2 :just-saved, 3 :idle} (states)))
    (is (= "Anna" (:name (sub [::contacts/contact 1]))))
    (is (= 0 (sub [::contacts/unsaved-count])))))

(deftest guards-see-all-contacts-test
  (signal! 3 {:type :edit})
  (change! 3 :email "ANN@example.com")
  (signal! 3 {:type :save})
  (is (= :editing (sub [::contacts/state 3])))
  (is (= "Another contact has this email" (sub [::contacts/field-error 3 :email])))
  (is (empty? @saves))

  (testing "the error goes away when the other contact's email changes"
    (signal! 1 {:type :edit})
    (change! 1 :email "anna@example.com")
    (signal! 1 {:type :save})
    (respond! 1 :saved)
    (is (nil? (sub [::contacts/field-error 3 :email])))
    (signal! 3 {:type :save})
    (is (= :saving (sub [::contacts/state 3])))))

(deftest failure-and-old-responses-test
  (signal! 1 {:type :edit})
  (change! 1 :name "Anna")
  (signal! 1 {:type :save})

  (testing "a failed save goes back to editing, with the draft and the error"
    (respond! 1 :failed :message "Couldn't reach the server, try again")
    (is (= :editing (sub [::contacts/state 1])))
    (is (= "Anna" (sub [::contacts/draft-field 1 :name])))
    (is (= "Couldn't reach the server, try again" (sub [::contacts/error 1])))
    (is (= "Ann" (:name (sub [::contacts/contact 1]))) "the contact isn't changed"))

  (testing "a late response to the first request doesn't end the second save"
    (change! 1 :name "Annie")
    (signal! 1 {:type :save})
    (is (nil? (sub [::contacts/error 1])))
    (is (= [1 2] (map :request-id @saves)))
    (signal! 1 {:type :saved, :request-id 1})
    (is (= :saving (sub [::contacts/state 1])))
    (respond! 1 :saved)
    (is (= "Annie" (:name (sub [::contacts/contact 1]))))))

(deftest cancel-test
  (signal! 2 {:type :edit})
  (change! 2 :name "")
  (signal! 2 {:type :save})
  (is (= "Enter a name" (sub [::contacts/field-error 2 :name])))
  (signal! 2 {:type :cancel})
  (is (= {:id 2, :name "Bob", :email "bob@example.com", :state {:viewing :idle}}
         (sub [::contacts/contact 2]))))

(deftest cancel-while-saving-test
  (signal! 1 {:type :edit})
  (change! 1 :name "Anna")
  (signal! 1 {:type :save})
  (is (true? (sub [::contacts/allowed? 1 :cancel])))
  (is (false? (sub [::contacts/allowed? 1 :change])) "the draft can't change while it's saved")

  (testing "cancel goes back to the draft"
    (signal! 1 {:type :cancel})
    (is (= :editing (sub [::contacts/state 1])))
    (is (= "Anna" (sub [::contacts/draft-field 1 :name]))))

  (testing "the response to the cancelled save is dropped"
    (signal! 1 {:type :saved, :request-id 1})
    (is (= :editing (sub [::contacts/state 1])))
    (signal! 1 {:type :save})
    (signal! 1 {:type :saved, :request-id 1})
    (is (= :saving (sub [::contacts/state 1])))
    (respond! 1 :saved)
    (is (= :just-saved (get (states) 1)))))

(deftest saved-note-test
  (signal! 1 {:type :edit})
  (signal! 1 {:type :save})
  (respond! 1 :saved)

  (testing "a save shows the note, and starts its timer"
    (is (true? (sub [::contacts/in-state? 1 :just-saved])))
    (is (true? (sub [::contacts/in-state? 1 :viewing])))
    (is (= [{:ms 3000, :dispatch [::contacts/signal 1 {:type :timeout, :timer-id 1}]}] @timers)))

  (testing "the timer hides the note"
    (rf/dispatch-sync (:dispatch (peek @timers)))
    (is (= :idle (get (states) 1))))

  (testing "an earlier save's timer doesn't cut the next note short"
    (signal! 1 {:type :edit})
    (signal! 1 {:type :save})
    (respond! 1 :saved)
    (signal! 1 {:type :edit})
    (signal! 1 {:type :save})
    (respond! 1 :saved)
    (is (= [1 2 3] (map #(-> % :dispatch (get 2) :timer-id) @timers)))
    (rf/dispatch-sync (:dispatch (nth @timers 1)))
    (is (= :just-saved (get (states) 1)))
    (rf/dispatch-sync (:dispatch (nth @timers 2)))
    (is (= :idle (get (states) 1)))))

(deftest views-test
  (signal! 1 {:type :edit})
  (let [[_ unsaved [_ & rows]] (contacts/contact-list)]
    (is (= [:p.unsaved 1 " contact(s) with unsaved changes"] unsaved))
    (is (= [[contacts/contact-row 1] [contacts/contact-row 2] [contacts/contact-row 3]] rows)))
  (let [[_ _ _ _ save cancel] (contacts/contact-row 1)]
    (is (= "Save" (last save)))
    (is (false? (:disabled (second save))))
    (is (false? (:disabled (second cancel)))))
  (is (= "Edit" (last (last (contacts/contact-row 2)))))

  (testing "a saved contact shows the note"
    (signal! 1 {:type :save})
    (respond! 1 :saved)
    (let [[_ _ _ saved] (contacts/contact-row 1)]
      (is (= [:span.saved "Saved"] saved)))))
