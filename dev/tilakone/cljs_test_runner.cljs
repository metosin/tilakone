(ns tilakone.cljs-test-runner
  "Runs the .cljc tests of the core module with ClojureScript on Node:
  scripts/cljs-test"
  (:require [cljs.test :as t]
            [tilakone.actions-and-guards-test]
            [tilakone.compile-test]
            [tilakone.core-test]
            [tilakone.diagram-test]
            [tilakone.eventless-test]
            [tilakone.final-test]
            [tilakone.hierarchy-test]
            [tilakone.parallel-test]
            [tilakone.queries-test]
            [tilakone.registry-test]
            [tilakone.util-test]
            [tilakone.validation-test]))

(defmethod t/report [::t/default :end-run-tests] [m]
  (when-not (t/successful? m)
    (set! (.-exitCode js/process) 1)))

(defn -main [& _args]
  (t/run-tests 'tilakone.actions-and-guards-test
               'tilakone.compile-test
               'tilakone.core-test
               'tilakone.diagram-test
               'tilakone.eventless-test
               'tilakone.final-test
               'tilakone.hierarchy-test
               'tilakone.parallel-test
               'tilakone.queries-test
               'tilakone.registry-test
               'tilakone.util-test
               'tilakone.validation-test))

(set! *main-cli-fn* -main)
