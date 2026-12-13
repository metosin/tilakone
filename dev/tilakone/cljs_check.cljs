(ns tilakone.cljs-check
  "Requires the .cljc namespaces without dependencies, so `lein cljs-check`
  compiles them all with ClojureScript."
  (:require [tilakone.core]
            [tilakone.diagram]
            [tilakone.dot]
            [tilakone.mermaid]
            [tilakone.plantuml]
            [tilakone.registry]
            [tilakone.util]
            [tilakone.validation]))
