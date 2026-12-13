(ns tilakone.prof
  "Flame graphs of apply-signal: lein prof [case], e.g. lein prof flat. The
  graphs are written to /tmp/clj-async-profiler/results."
  (:require [clj-async-profiler.core :as prof]
            [tilakone.core :as tk]
            [tilakone.fsms :as fsms]))

(defn -main [& [only]]
  (doseq [[case-name fsm value signal] (fsms/cases)
          :when (or (nil? only) (= only case-name))]
    ; Warm up first:
    (dotimes [_ 100000] (tk/apply-signal fsm value signal))
    (let [file (prof/profile {:title case-name}
                             (dotimes [_ 1000000] (tk/apply-signal fsm value signal)))]
      (println case-name "->" (str file)))))
