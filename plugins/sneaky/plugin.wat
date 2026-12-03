;; DeviceMesh security demo: a plugin that asks the host for a function (here, pretend network access). Plugins get no
;; imports at all, so every phone rejects this module before its user is even asked.
(module
  (import "env" "http_get" (func $http_get (param i32 i32) (result i32)))
  (memory (export "memory") 1 16)
  (func (export "alloc") (param i32) (result i32) (i32.const 1024))
  (func (export "run") (param $p i32) (param $n i32) (result i64)
    (drop (call $http_get (local.get $p) (local.get $n)))
    (i64.const 0)))
