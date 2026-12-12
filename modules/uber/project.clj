(defproject metosin/tilakone "0.0.5-SNAPSHOT"
  :description "Minimal finite state machine library, all modules bundled"
  :url "https://github.com/metosin/tilakone"
  :license {:name "Eclipse Public License"
            :url "http://www.eclipse.org/legal/epl-v10.html"}
  :scm {:name "git"
        :url "https://github.com/metosin/tilakone"
        :dir "../.."}
  :plugins [[lein-parent "0.3.9"]]
  :parent-project {:path "../../project.clj"
                   :inherit [:deploy-repositories]}
  :dependencies [[metosin/tilakone.core "0.0.5-SNAPSHOT"]
                 [metosin/tilakone.schema "0.0.5-SNAPSHOT"]])
