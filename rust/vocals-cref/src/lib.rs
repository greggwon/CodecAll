//! FFI declarations for the C vocals library, compiled by `build.rs`, for
//! differential tests of the Rust port (`vocals`). Not published.
//!
//! The C library here is built without its `*_tables.c`; the table symbols
//! come from the `vocals` crate (feature `hr`), which this crate depends on
//! so that its static library is linked in. Signatures are hand-written from
//! the C headers; later ports add theirs here.

use std::os::raw::c_int;

// Force the vocals rlib (and its libvocals_tables.a) into every link that
// uses this crate, even if the test binary references nothing from it.
#[doc(hidden)]
pub use vocals as _vocals;

/// Opaque `voc_fft`.
#[repr(C)]
pub struct VocFft {
    _private: [u8; 0],
}

extern "C" {
    // ---- src/fec.h ----
    pub fn voc_golay23_encode(data12: u32) -> u32;
    pub fn voc_golay23_decode(cw23: u32, nerr: *mut c_int) -> u32;
    pub fn voc_golay24_encode(data12: u32) -> u32;
    pub fn voc_golay24_decode(cw24: u32, nerr: *mut c_int) -> u32;
    pub fn voc_golay23r_encode(data12: u32) -> u32;
    pub fn voc_golay23r_decode(cw23: u32, nerr: *mut c_int) -> u32;
    pub fn voc_golay24r_encode(data12: u32) -> u32;
    pub fn voc_golay24r_decode(cw24: u32, nerr: *mut c_int) -> u32;
    pub fn voc_hamming15_encode(data11: u32) -> u32;
    pub fn voc_hamming15_decode(cw15: u32, nerr: *mut c_int) -> u32;

    // ---- src/fft.h ----
    pub fn voc_fft_new(n: c_int) -> *mut VocFft;
    pub fn voc_fft_free(f: *mut VocFft);
    pub fn voc_fft_size(f: *const VocFft) -> c_int;
    pub fn voc_fft_run(f: *const VocFft, re: *mut f32, im: *mut f32, inverse: c_int);
}

/// Opaque `voc_enc`.
#[repr(C)]
pub struct VocEnc {
    _private: [u8; 0],
}

/// Opaque `voc_dec`.
#[repr(C)]
pub struct VocDec {
    _private: [u8; 0],
}

extern "C" {
    // ---- include/voc_codec.h (modes are the C enum, passed as int) ----
    pub fn voc_mode_by_name(name: *const std::os::raw::c_char) -> c_int;
    pub fn voc_enc_new(m: c_int) -> *mut VocEnc;
    pub fn voc_dec_new(m: c_int) -> *mut VocDec;
    pub fn voc_enc_free(e: *mut VocEnc);
    pub fn voc_dec_free(d: *mut VocDec);
    pub fn voc_enc_frame_samples(e: *const VocEnc) -> c_int;
    pub fn voc_enc_frame_bits(e: *const VocEnc) -> c_int;
    pub fn voc_dec_frame_samples(d: *const VocDec) -> c_int;
    pub fn voc_dec_frame_bits(d: *const VocDec) -> c_int;
    pub fn voc_encode(e: *mut VocEnc, pcm: *const i16, bits: *mut u8);
    pub fn voc_decode(d: *mut VocDec, bits: *const u8, pcm: *mut i16) -> c_int;
}
