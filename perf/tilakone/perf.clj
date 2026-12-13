(ns tilakone.perf
  "Benchmarks: lein perf"
  (:require [criterium.core :as cc]
            [tilakone.machines :as machines]))

(defn -main [& _]
  (doseq [[case-name f] (machines/cases)]
    (println "\n###" case-name)
    (cc/quick-bench (f))))
