(ns tilakone.cljs-check
  "Requires every .cljc namespace, so `lein cljs-check`
  compiles them all with ClojureScript."
  (:require [tilakone.core]
            [tilakone.diagram]
            [tilakone.dot]
            [tilakone.malli]
            [tilakone.mermaid]
            [tilakone.plantuml]
            [tilakone.registry]
            [tilakone.schema]
            [tilakone.util]
            [tilakone.validation]))
