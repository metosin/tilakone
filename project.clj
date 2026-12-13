(defproject metosin/tilakone "1.0.0-alpha1-SNAPSHOT"
  :description "Finite state machines and statecharts as data"
  :url "https://github.com/metosin/tilakone"
  :license {:name "Eclipse Public License"
            :url "http://www.eclipse.org/legal/epl-v10.html"}
  :scm {:name "git"
        :url "https://github.com/metosin/tilakone"}
  :deploy-repositories [["releases" {:url "https://repo.clojars.org/"
                                     :sign-releases false
                                     :username :env/CLOJARS_USER
                                     :password :env/CLOJARS_DEPLOY_TOKEN}]]
  ;; No runtime dependencies. tilakone.malli and tilakone.schema need Malli or
  ;; Prismatic Schema, which the user adds; these are the versions tested with.
  :dependencies []
  :source-paths ["src"]
  :test-paths ["test"]
  :profiles {:provided {:dependencies [[org.clojure/clojure "1.12.8"]
                                       [metosin/malli "0.20.4"]
                                       [prismatic/schema "1.4.2"]]}
             :dev {:source-paths ["dev" "examples"]
                   :dependencies [; Dev workflow:
                                  [org.clojure/tools.namespace "1.5.1"]
                                  ; Lets Malli evaluate functions in stored schemas, e.g. {:dispatch first}:
                                  [org.babashka/sci "0.15.60"]
                                  ; examples/example/re_frame_contacts.cljc, run on the JVM in its test:
                                  [re-frame "1.4.3"]
                                  ; Test:
                                  [eftest "0.6.0"]
                                  [nubank/matcher-combinators "3.11.0"]
                                  [org.clojure/test.check "1.1.3"]]}
             ;; Only Clojure, without Malli and Schema: lein check-no-deps
             :no-deps {:dependencies [[org.clojure/clojure "1.12.8"]]}
             ;; Checks that the .cljc sources compile with ClojureScript: lein cljs-check
             :cljs {:dependencies [[org.clojure/clojurescript "1.12.145"]]}
             ;; Benchmarks with criterium: lein perf
             :perf {:source-paths ["perf"]
                    :dependencies [[criterium "0.4.6"]]
                    :jvm-opts     ["-server" "-Xmx2g"]}
             ;; Flame graphs with clj-async-profiler, into /tmp/clj-async-profiler: lein prof
             :prof {:source-paths ["perf"]
                    :dependencies [[com.clojure-goes-fast/clj-async-profiler "1.9.0"]]
                    :jvm-opts     ["-Djdk.attach.allowAttachSelf"
                                   "-XX:+UnlockDiagnosticVMOptions"
                                   "-XX:+DebugNonSafepoints"]}
             ;; Code blocks of README.md as tests: lein test-docs
             :gen-doc-tests {:test-paths   ^:replace ["target/test-doc-blocks/test"]
                             :dependencies [[com.github.lread/test-doc-blocks "1.2.22"]]}}
  :plugins [[lein-eftest "0.6.0"]]
  :eftest {:multithread? false
           :report       eftest.report.pretty/report}
  :aliases {;; Loads every namespace but tilakone.malli and tilakone.schema
            ;; without the provided deps, to check they don't need them:
            "check-no-deps" ["with-profile" "-provided,-dev,+no-deps" "run" "-m" "clojure.main" "-e"
                             "(require 'tilakone.core 'tilakone.diagram 'tilakone.dot 'tilakone.mermaid 'tilakone.plantuml 'tilakone.registry 'tilakone.util 'tilakone.validation)"]
            "cljs-check" ["with-profile" "+cljs" "run" "-m" "cljs.main"
                          "-t" "node" "-d" "target/cljs/out" "-o" "target/cljs/main.js"
                          "-c" "tilakone.cljs-check"]
            ;; Compiles the core tests for Node; scripts/cljs-test also runs them:
            "cljs-test"  ["with-profile" "+cljs" "run" "-m" "cljs.main"
                          "-t" "node" "-d" "target/cljs-test/out" "-o" "target/cljs-test/main.js"
                          "-c" "tilakone.cljs-test-runner"]
            "perf"       ["with-profile" "+perf" "run" "-m" "tilakone.perf"]
            "prof"       ["with-profile" "+prof" "run" "-m" "tilakone.prof"]
            "test-docs"  ["with-profile" "+gen-doc-tests" "do"
                          ["run" "-m" "lread.test-doc-blocks" "gen-tests" "README.md" "docs/upgrading-from-0.0.4.md" "docs/design-notes.md"]
                          ["test"]]})
