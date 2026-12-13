# Agent notes for tilakone

Finite state machines and statecharts as data, for Clojure and ClojureScript. All code is `.cljc`, with no
runtime dependencies; `tilakone.malli` and `tilakone.schema` use the Malli or Schema dependency the user adds.

## Checks

Before finishing a change, run:

- `bb test`: the tests on babashka, the quickest run
- `lein test`: the tests and the examples (`examples/`) on the JVM
- `scripts/cljs-test`: the tests in ClojureScript on Node
- `lein test-docs`: the `clj` code blocks of `README.md` and `docs/*.md`
- `lein check-no-deps`: the namespaces besides `tilakone.malli` and `tilakone.schema` load without Malli and Schema
- `clj-kondo --lint src test` and `./cljfmt.sh check` (`./cljfmt.sh fix` formats)

For performance, use the `:perf` (criterium, `lein perf`) and `:prof` (clj-async-profiler, `lein prof`) profiles,
not hand-rolled timing loops.

## Docstrings

- List options and result keys as items, `- \`:key\`: what it does`, also when they are the same as another
  function's: say where they come from ("Options, as in `tilakone.diagram/model`:") and still list them, with what
  each does in this function.
- Give defaults in the item: "default `true`".

## Docs

- The `clj` code blocks in `README.md` and `docs/*.md` run as tests (test-doc-blocks), in order, in one namespace
  per file: a `;; =>` result must match exactly. Mark a fragment that can't run with
  `<!-- :test-doc-blocks/skip -->` on the line before the block.
- Add a `CHANGELOG.md` entry under the unreleased version for user-visible changes, with links to the issues.
- Call the definition a "state machine" or "machine" in API descriptions, arglists and statechart examples. "FSM" is
  fine for a flat example, like the README intro's `document-fsm`.

## Git

- Open PRs against `master`. `v0` is the 0.0.4 release line, and `develop` is stale.
- Rebase stacked PR branches onto their base; don't merge the base into them.
