;; DeviceMesh plugin: renders one Mandelbrot tile. Same maths, in the same order, as Mandelbrot.render in mesh-core,
;; so the output is byte-for-byte identical (WebAssembly doubles are IEEE 754, like the JVM's).
;;
;; Input (little-endian):
;;   0 x  4 y  8 w  12 h  16 width  20 height  24 maxIter  28 (unused)   : i32
;;   32 centerX  40 centerY  48 scale                                     : f64
;;   56.. colour band table, maxIter bytes (WebAssembly has no log(), so the host sends the table)
;; Output: w*h bytes, 0 = inside the set, else the colour band.
;; Imports: none (the sandbox gives a plugin nothing but its own memory).
(module
  (memory (export "memory") 2 256) ;; 128 KiB to start, at most 16 MiB (the host rejects plugins without a maximum)
  (global $heap (mut i32) (i32.const 1024))

  ;; Bump allocator: hands out memory from $heap upwards, growing memory when needed. If growth is refused (the host's
  ;; memory limit), the next write traps and the task fails cleanly.
  (func $alloc (export "alloc") (param $n i32) (result i32)
    (local $p i32)
    (local.set $p (global.get $heap))
    (global.set $heap (i32.add (global.get $heap) (local.get $n)))
    (if (i32.gt_u (global.get $heap) (i32.mul (memory.size) (i32.const 65536)))
      (then
        (drop (memory.grow
          (i32.add (i32.const 1)
            (i32.div_u (i32.sub (global.get $heap) (i32.mul (memory.size) (i32.const 65536))) (i32.const 65536)))))))
    (local.get $p))

  (func (export "run") (param $in i32) (param $len i32) (result i64)
    (local $x i32) (local $y i32) (local $w i32) (local $h i32)
    (local $width f64) (local $height f64) (local $maxIter i32)
    (local $cx f64) (local $cy f64) (local $scale f64) (local $bands i32)
    (local $out i32) (local $o i32) (local $px i32) (local $py i32)
    (local $cr f64) (local $ci f64) (local $zr f64) (local $zi f64) (local $zr2 f64) (local $zi2 f64) (local $n i32)
    (local.set $x (i32.load (local.get $in)))
    (local.set $y (i32.load offset=4 (local.get $in)))
    (local.set $w (i32.load offset=8 (local.get $in)))
    (local.set $h (i32.load offset=12 (local.get $in)))
    (local.set $width (f64.convert_i32_s (i32.load offset=16 (local.get $in))))
    (local.set $height (f64.convert_i32_s (i32.load offset=20 (local.get $in))))
    (local.set $maxIter (i32.load offset=24 (local.get $in)))
    (local.set $cx (f64.load offset=32 (local.get $in)))
    (local.set $cy (f64.load offset=40 (local.get $in)))
    (local.set $scale (f64.load offset=48 (local.get $in)))
    (local.set $bands (i32.add (local.get $in) (i32.const 56)))
    (local.set $out (call $alloc (i32.mul (local.get $w) (local.get $h))))
    (local.set $o (local.get $out))

    (local.set $py (local.get $y))
    (block $rows_done
      (loop $rows
        (br_if $rows_done (i32.ge_s (local.get $py) (i32.add (local.get $y) (local.get $h))))
        ;; ci = centerY + (py - height / 2.0) * scale
        (local.set $ci (f64.add (local.get $cy)
          (f64.mul (f64.sub (f64.convert_i32_s (local.get $py)) (f64.div (local.get $height) (f64.const 2))) (local.get $scale))))
        (local.set $px (local.get $x))
        (block $cols_done
          (loop $cols
            (br_if $cols_done (i32.ge_s (local.get $px) (i32.add (local.get $x) (local.get $w))))
            ;; cr = centerX + (px - width / 2.0) * scale
            (local.set $cr (f64.add (local.get $cx)
              (f64.mul (f64.sub (f64.convert_i32_s (local.get $px)) (f64.div (local.get $width) (f64.const 2))) (local.get $scale))))
            (local.set $zr (f64.const 0))
            (local.set $zi (f64.const 0))
            (local.set $n (i32.const 0))
            (block $pixel_done
              (block $inside
                (loop $iter
                  (br_if $inside (i32.ge_s (local.get $n) (local.get $maxIter)))
                  (local.set $zr2 (f64.mul (local.get $zr) (local.get $zr)))
                  (local.set $zi2 (f64.mul (local.get $zi) (local.get $zi)))
                  (if (f64.gt (f64.add (local.get $zr2) (local.get $zi2)) (f64.const 4))
                    (then
                      (i32.store8 (local.get $o) (i32.load8_u (i32.add (local.get $bands) (local.get $n))))
                      (br $pixel_done)))
                  ;; zi = 2 * zr * zi + ci ; zr = zr2 - zi2 + cr
                  (local.set $zi (f64.add (f64.mul (f64.mul (f64.const 2) (local.get $zr)) (local.get $zi)) (local.get $ci)))
                  (local.set $zr (f64.add (f64.sub (local.get $zr2) (local.get $zi2)) (local.get $cr)))
                  (local.set $n (i32.add (local.get $n) (i32.const 1)))
                  (br $iter)))
              (i32.store8 (local.get $o) (i32.const 0)))
            (local.set $o (i32.add (local.get $o) (i32.const 1)))
            (local.set $px (i32.add (local.get $px) (i32.const 1)))
            (br $cols)))
        (local.set $py (i32.add (local.get $py) (i32.const 1)))
        (br $rows)))
    (i64.or
      (i64.shl (i64.extend_i32_u (local.get $out)) (i64.const 32))
      (i64.extend_i32_u (i32.mul (local.get $w) (local.get $h))))))
