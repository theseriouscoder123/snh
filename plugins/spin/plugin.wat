;; DeviceMesh security demo: a well-formed, signed plugin whose run() never returns. Nothing in the code is "illegal",
;; so it passes the checks; the sandbox's time limit is what stops it (on phones: the WebView renderer is killed).
(module
  (memory (export "memory") 1 16)
  (func (export "alloc") (param i32) (result i32) (i32.const 1024))
  (func (export "run") (param i32 i32) (result i64)
    (loop $forever (br $forever))
    (i64.const 0)))
