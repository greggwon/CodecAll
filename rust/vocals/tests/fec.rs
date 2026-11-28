//! Port of the block-code checks in `tests/test_fec.c`:
//!   Golay (23,12): every data word, every error pattern of weight <= 3 on a
//!   sample of words, all corrected; minimum distance 7.
//!   Golay (24,12): 4-bit errors detected, 3-bit errors corrected.
//!   Hamming (15,11): every data word, every single-bit error corrected.
//! The D-STAR c0/c1 part (`voc_dstar_unpack`/`voc_dstar_pack`) is left for
//! the D-STAR port.

use vocals::fec::*;

fn popc(v: u32) -> i32 {
    v.count_ones() as i32
}

#[test]
fn golay23_all_data_and_min_distance() {
    let mut dmin = 99;
    for d in 0..4096u32 {
        let c = golay23_encode(d);
        assert_eq!(golay23_decode(c), (d, 0), "d={d}");
        if d != 0 {
            dmin = dmin.min(popc(c));
        }
    }
    assert_eq!(dmin, 7, "golay23 minimum weight");
}

#[test]
fn golay23_corrects_up_to_three() {
    for d in (0..4096u32).step_by(97) {
        let c = golay23_encode(d);
        for i in 0..23 {
            for j in i..23 {
                for k in j..23 {
                    let e = (1u32 << i) | (1u32 << j) | (1u32 << k);
                    assert_eq!(golay23_decode(c ^ e), (d, popc(e)), "d={d} e={e:#x}");
                }
            }
        }
    }
}

#[test]
fn golay24_detects_four_corrects_three() {
    for d in (0..4096u32).step_by(211) {
        let c = golay24_encode(d);
        for i in (0..24).step_by(3) {
            let e = (1u32 << i)
                | (1u32 << ((i + 5) % 24))
                | (1u32 << ((i + 11) % 24))
                | (1u32 << ((i + 17) % 24));
            assert_eq!(golay24_decode(c ^ e).1, -1, "d={d} e={e:#x}");
        }
        assert_eq!(golay24_decode(c ^ 0x7), (d, 3), "d={d}");
    }
}

#[test]
fn hamming15_all_data_single_errors() {
    for d in 0..2048u32 {
        let c = hamming15_encode(d);
        assert_eq!(hamming15_decode(c), (d, 0), "d={d}");
        for i in 0..15 {
            assert_eq!(hamming15_decode(c ^ (1u32 << i)), (d, 1), "d={d} i={i}");
        }
    }
}
