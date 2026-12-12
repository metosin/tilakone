# tilakone

Minimalistic finite state machine (FSM) in Clojure.

Status: maintained again, preparing a new release.

> [!WARNING]
> This README documents **unreleased** changes on the default branch. The latest
> release on Clojars, `0.0.4`, has a different API, and the examples below won't
> work with it. **Using 0.0.4? See [README-0.0.4.md](README-0.0.4.md).** See
> [CHANGELOG.md](CHANGELOG.md) for the differences. The next release, which brings
> tilakone back to maintained status, will be a new major version (likely `0.2.0` or
> `1.0.0`).

> **Tilakone (_eng._ State machine)**
> 
> Noun
>  
>   state machine (plural state machines)
>  
>      (computing theory) A formalism for describing computation, consisting of a set of 
>      states and a transition function describing when to move from one state to another.
>
>    _source: [wiktionary.org](https://en.wiktionary.org/wiki/state_machine)_

[![Clojars Project](https://img.shields.io/clojars/v/metosin/tilakone.svg)](https://clojars.org/metosin/tilakone)
[![testsuite](https://github.com/metosin/tilakone/actions/workflows/tests.yml/badge.svg)](https://github.com/metosin/tilakone/actions/workflows/tests.yml)

## Usage

Tested with Clojure `1.12` on Java 11, 17, 21 and 25. The core also compiles with ClojureScript.

All bundled:

```clj
[metosin/tilakone "0.0.4"]
```

Optionally, the modules can be required separately:

```clj
[metosin/tilakone.core "0.0.4"]
[metosin/tilakone.schema "0.0.4"]
```

## Intro

The excellent [cdorrat/reduce-fsm](https://github.com/cdorrat/reduce-fsm) library
has a nice FSM [example](/cdorrat/reduce-fsm#basic-fsm):

```clj
; from https://github.com/cdorrat/reduce-fsm#basic-fsm

(defn inc-val [val & _] (inc val))

(fsm/defsm count-ab
  [[:start
    \a -> :found-a]
   [:found-a
    \a ->  :found-a
    \b -> {:action inc-val} :start
    _ -> :start]])

;; We can use the generated fsm like any function
(map (partial count-ab 0) ["abaaabc" "aaacb" "bbbcab"])
;; returns => (2 0 1)
``` 

This is very nice and works for many cases. The _reduce-fsm_ library uses 
macros to define the FSM and actions are functions. This makes the _reduce-fsm_ less
suitable if you need to serialize your FSMs.

_Tilakone_ is a similar FSM library, but it uses pure data to define the FSM states
(no macros needed) and the action functions can be defined separately.

Here's the same example with _tilakone_:

```clj
(ns example.count-ab-example
  (:require [tilakone.core :as tk :refer [_]]))

; State definitions, pure data here:

(def count-ab-states
  [{:name        :start
    :transitions [{:on \a, :to :found-a}
                  {:on _}]}
   {:name        :found-a
    :transitions [{:on \a}
                  {:on \b, :to :start, :actions [:inc-val]}
                  {:on _, :to :start}]}])

; FSM has states, a function to execute actions, and current state and value:

(def count-ab
  {:states  count-ab-states
   :action! (fn [{:keys [action]} value]
              (case action
                :inc-val (inc value)))
   :state   :start
   :value   0})

; Lets apply same inputs to our FSM:

(->> ["abaaabc" "aaacb" "bbbcab"]
     (map (partial reduce tk/apply-signal count-ab))
     (map :value))
;=> (2 0 1)
```

Note that the state definitions in `count-ab-states` are pure data.

Also, there is one extra state transfer defined in _tilakone_ example from
state `:start`. In _reduce_fsm_ the default behaviour for signal (that is, if no 
transition is found for signal) is to stay at the current state, but _tilakone_ 
treats all undeclared state transfers as errors. For this purpose the above example 
declares an explicit rule to allow any unmatched signal (`_`) in state `:start` to be 
handled as transition to state `:start`.

The `count-ab` is the actual FSM. It contains the state declarations,
optional actions function (more of actions later), current state and current
value. Note that the state and value can be any clojure value.

The `tilakone.core/apply-signal` function accepts an FSM and a signal. It
returns the FSM with possibly updated state and value. 

## Compiling

All functions accept the FSM as plain data. If you apply many signals or run
many queries on the same machine, compile it once with `tk/compile`:

```clj
(def machine (tk/compile {:states [...], :action! action!}))

;; e.g. an entity's state from the database:
(tk/apply-signal (merge machine {:state :draft, :value entity}) :submit)
```

The compiled FSM is the same map, so it prints, compares and stores like the
uncompiled one. It stays compiled when `:state` or `:value` change, and
`apply-signal` returns a compiled FSM.

## Guards and actions

Transitions, and the `:enter`, `:leave` and `:stay` of a state, can have
`:guards` and `:actions`. They are data too: tilakone calls the `:guard?` and
`:action!` functions of the FSM with them.

```clj
{:guard?  (fn [{:keys [signal guard] :as fsm} value] ... truthy/falsey)
 :action! (fn [{:keys [signal action] :as fsm} value] ... new-value)}
```

- The first argument is the FSM (without `:value`), with the `:signal` and the
  `:guard` or `:action` being run.
- The second argument is the current value. Guards return truthy to allow the
  transition, actions return the new value.
- Your application data lives under `:value`, so it never mixes with tilakone's
  own keys.

If no transition matches the signal, or guards reject every matching
transition, `apply-signal` throws an `ex-info` with `:type`
`:tilakone.core/missing-transition` or `:tilakone.core/rejected-by-guard`.

## Documentation

* TODO

## Comparing reduce-fsm and Tilakone

* reduce-fsm is older project with far more users
* reduce-fsm is faster (at least at the moment)
* reduce-fsm is more feature complete
* tilakone FSMs are pure data™
* tilakone code is quite a bit simpler with no macros and less code (reduce-fsm 592 lines, tilakone 145 lines)

## TODO

* proper documentation
* examples on :enter/:leave actions, state guards, etc
* add tilakone visualization
* add perf tests

## License

Copyright &copy; 2019 [Metosin Oy](https://www.metosin.fi/)

Distributed under the Eclipse Public License, the same as Clojure.
