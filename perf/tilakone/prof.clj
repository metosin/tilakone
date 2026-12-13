(ns tilakone.prof
  "Flame graphs of the benchmarks: lein prof [case], e.g. lein prof flat. The
  graphs are written to /tmp/clj-async-profiler/results."
  (:require [clj-async-profiler.core :as prof]
            [tilakone.machines :as machines]))

(defn -main [& [only]]
  (doseq [[case-name f] (machines/cases)
          :when (or (nil? only) (= only case-name))]
    ; Warm up first:
    (dotimes [_ 100000] (f))
    (let [file (prof/profile {:title case-name}
                             (dotimes [_ 1000000] (f)))]
      (println case-name "->" (str file)))))
