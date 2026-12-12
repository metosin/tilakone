(ns tilakone.cljs-check
  "Requires the .cljc namespaces of the core module, so `lein cljs-check`
  compiles them all with ClojureScript."
  (:require [tilakone.core]
            [tilakone.diagram]
            [tilakone.dot]
            [tilakone.mermaid]
            [tilakone.plantuml]
            [tilakone.registry]
            [tilakone.util]
            [tilakone.validation]))
