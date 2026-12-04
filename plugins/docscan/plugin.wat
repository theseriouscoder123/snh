;; PhoneNix plugin "Document scanner": turns a photo of a page (a handwritten list, a notice, a form) into a crisp
;; black-and-white scan that is easy to read and small to send. The app has no such feature; phones get it only by
;; installing this plugin. The host cuts the photo into horizontal strips, one per task, so several phones clean one
;; page together (dev.snh26.mesh.job.DocScan).
;;
;; Method: adaptive threshold. A pixel turns black if it is darker than the average of the (2r+1) x (2r+1) square
;; around it by more than k percent, otherwise white. Comparing with the local average (not one global level) is what
;; removes shadows and uneven light. The averages come from an integral image (summed-area table), so each pixel costs
;; four lookups whatever the size of the square.
;;
;; Input (little-endian i32s, then bytes):
;;   0 width  4 rows (output rows)  8 padTop  12 padBottom  16 r  20 k (percent)
;;   24.. grey pixels, width * (padTop + rows + padBottom) bytes, row by row. The pad rows are the neighbours above
;;        and below the strip (r rows, fewer at the page's edges), so strips join without seams.
;; Output: width * rows bytes, 0 = black, 255 = white.
;; Imports: none.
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

  (func $min (param $a i32) (param $b i32) (result i32)
    (select (local.get $a) (local.get $b) (i32.lt_s (local.get $a) (local.get $b))))
  (func $max (param $a i32) (param $b i32) (result i32)
    (select (local.get $a) (local.get $b) (i32.gt_s (local.get $a) (local.get $b))))

  (func (export "run") (param $in i32) (param $len i32) (result i64)
    (local $w i32) (local $rows i32) (local $pt i32) (local $pb i32) (local $r i32) (local $k i32)
    (local $px i32) (local $h i32) (local $w1 i32) (local $ii i32) (local $out i32)
    (local $x i32) (local $y i32) (local $yy i32) (local $rowsum i32)
    (local $x0 i32) (local $x1 i32) (local $y0 i32) (local $y1 i32) (local $sum i32) (local $cnt i32) (local $p i32)
    (local.set $w (i32.load (local.get $in)))
    (local.set $rows (i32.load offset=4 (local.get $in)))
    (local.set $pt (i32.load offset=8 (local.get $in)))
    (local.set $pb (i32.load offset=12 (local.get $in)))
    (local.set $r (i32.load offset=16 (local.get $in)))
    (local.set $k (i32.load offset=20 (local.get $in)))
    (local.set $px (i32.add (local.get $in) (i32.const 24)))
    (local.set $h (i32.add (i32.add (local.get $pt) (local.get $rows)) (local.get $pb)))
    (local.set $w1 (i32.add (local.get $w) (i32.const 1)))

    ;; Integral image, (w+1) x (h+1) i32s: ii[y][x] = sum of the pixels above and left of (x, y). Row 0 and column 0
    ;; are zero (written explicitly: the allocator may hand out memory used by an earlier task).
    (local.set $ii (call $alloc (i32.mul (i32.mul (local.get $w1) (i32.add (local.get $h) (i32.const 1))) (i32.const 4))))
    (local.set $x (i32.const 0))
    (block $z_done
      (loop $z
        (br_if $z_done (i32.gt_s (local.get $x) (local.get $w)))
        (i32.store (i32.add (local.get $ii) (i32.shl (local.get $x) (i32.const 2))) (i32.const 0))
        (local.set $x (i32.add (local.get $x) (i32.const 1)))
        (br $z)))
    (local.set $y (i32.const 1))
    (block $iy_done
      (loop $iy
        (br_if $iy_done (i32.gt_s (local.get $y) (local.get $h)))
        (i32.store (i32.add (local.get $ii) (i32.shl (i32.mul (local.get $y) (local.get $w1)) (i32.const 2))) (i32.const 0))
        (local.set $rowsum (i32.const 0))
        (local.set $x (i32.const 1))
        (block $ix_done
          (loop $ix
            (br_if $ix_done (i32.gt_s (local.get $x) (local.get $w)))
            ;; rowsum += px[(y-1)*w + x-1]
            (local.set $rowsum (i32.add (local.get $rowsum)
              (i32.load8_u (i32.add (local.get $px)
                (i32.add (i32.mul (i32.sub (local.get $y) (i32.const 1)) (local.get $w)) (i32.sub (local.get $x) (i32.const 1)))))))
            ;; ii[y][x] = ii[y-1][x] + rowsum
            (i32.store
              (i32.add (local.get $ii) (i32.shl (i32.add (i32.mul (local.get $y) (local.get $w1)) (local.get $x)) (i32.const 2)))
              (i32.add (local.get $rowsum)
                (i32.load (i32.add (local.get $ii)
                  (i32.shl (i32.add (i32.mul (i32.sub (local.get $y) (i32.const 1)) (local.get $w1)) (local.get $x)) (i32.const 2))))))
            (local.set $x (i32.add (local.get $x) (i32.const 1)))
            (br $ix)))
        (local.set $y (i32.add (local.get $y) (i32.const 1)))
        (br $iy)))

    ;; Threshold each output pixel against the mean of its square (clipped at the edges of what we were given).
    (local.set $out (call $alloc (i32.mul (local.get $w) (local.get $rows))))
    (local.set $y (i32.const 0))
    (block $ty_done
      (loop $ty
        (br_if $ty_done (i32.ge_s (local.get $y) (local.get $rows)))
        (local.set $yy (i32.add (local.get $y) (local.get $pt)))
        (local.set $y0 (call $max (i32.sub (local.get $yy) (local.get $r)) (i32.const 0)))
        (local.set $y1 (call $min (i32.add (local.get $yy) (local.get $r)) (i32.sub (local.get $h) (i32.const 1))))
        (local.set $x (i32.const 0))
        (block $tx_done
          (loop $tx
            (br_if $tx_done (i32.ge_s (local.get $x) (local.get $w)))
            (local.set $x0 (call $max (i32.sub (local.get $x) (local.get $r)) (i32.const 0)))
            (local.set $x1 (call $min (i32.add (local.get $x) (local.get $r)) (i32.sub (local.get $w) (i32.const 1))))
            ;; sum = ii[y1+1][x1+1] - ii[y0][x1+1] - ii[y1+1][x0] + ii[y0][x0]
            (local.set $sum
              (i32.add
                (i32.sub
                  (i32.sub
                    (i32.load (i32.add (local.get $ii) (i32.shl (i32.add (i32.mul (i32.add (local.get $y1) (i32.const 1)) (local.get $w1)) (i32.add (local.get $x1) (i32.const 1))) (i32.const 2))))
                    (i32.load (i32.add (local.get $ii) (i32.shl (i32.add (i32.mul (local.get $y0) (local.get $w1)) (i32.add (local.get $x1) (i32.const 1))) (i32.const 2)))))
                  (i32.load (i32.add (local.get $ii) (i32.shl (i32.add (i32.mul (i32.add (local.get $y1) (i32.const 1)) (local.get $w1)) (local.get $x0)) (i32.const 2)))))
                (i32.load (i32.add (local.get $ii) (i32.shl (i32.add (i32.mul (local.get $y0) (local.get $w1)) (local.get $x0)) (i32.const 2))))))
            (local.set $cnt (i32.mul (i32.add (i32.sub (local.get $y1) (local.get $y0)) (i32.const 1))
                                     (i32.add (i32.sub (local.get $x1) (local.get $x0)) (i32.const 1))))
            (local.set $p (i32.load8_u (i32.add (local.get $px) (i32.add (i32.mul (local.get $yy) (local.get $w)) (local.get $x)))))
            ;; black if p * 100 * cnt < sum * (100 - k)   (integers: no rounding differences between runtimes)
            (i32.store8
              (i32.add (local.get $out) (i32.add (i32.mul (local.get $y) (local.get $w)) (local.get $x)))
              (select (i32.const 0) (i32.const 255)
                (i32.lt_s (i32.mul (i32.mul (local.get $p) (i32.const 100)) (local.get $cnt))
                          (i32.mul (local.get $sum) (i32.sub (i32.const 100) (local.get $k))))))
            (local.set $x (i32.add (local.get $x) (i32.const 1)))
            (br $tx)))
        (local.set $y (i32.add (local.get $y) (i32.const 1)))
        (br $ty)))
    (i64.or
      (i64.shl (i64.extend_i32_u (local.get $out)) (i64.const 32))
      (i64.extend_i32_u (i32.mul (local.get $w) (local.get $rows))))))
