(ns tilakone.perf
  "Benchmarks: lein perf"
  (:require [criterium.core :as cc]
            [tilakone.fsms :as fsms]))

(defn -main [& _]
  (doseq [[case-name f] (fsms/cases)]
    (println "\n###" case-name)
    (cc/quick-bench (f))))
