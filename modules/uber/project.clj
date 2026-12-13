(defproject metosin/tilakone "1.0.0-SNAPSHOT"
  :description "Finite state machines and statecharts as data, all modules bundled"
  :url "https://github.com/metosin/tilakone"
  :license {:name "Eclipse Public License"
            :url "http://www.eclipse.org/legal/epl-v10.html"}
  :scm {:name "git"
        :url "https://github.com/metosin/tilakone"
        :dir "../.."}
  :plugins [[lein-parent "0.3.9"]]
  :parent-project {:path "../../project.clj"
                   :inherit [:deploy-repositories]}
  :dependencies [[metosin/tilakone.core "1.0.0-SNAPSHOT"]
                 [metosin/tilakone.schema "1.0.0-SNAPSHOT"]])
