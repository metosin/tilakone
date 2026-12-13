(ns tilakone.perf
  "Benchmarks of apply-signal: lein perf"
  (:require [criterium.core :as cc]
            [tilakone.core :as tk]
            [tilakone.fsms :as fsms]))

(defn -main [& _]
  (doseq [[case-name fsm value signal] (fsms/cases)]
    (println "\n###" case-name)
    (cc/quick-bench (tk/apply-signal fsm value signal))))
