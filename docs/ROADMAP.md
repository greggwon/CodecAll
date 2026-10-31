# Roadmap / status

This file is the hand-off between work sessions: update it at the end of each
iteration.

## Goal

A clean-room MBE-family vocoder in C that can produce and consume the
bitstreams used by amateur digital voice modes, plus the Codec 2 modes used by
M17, and transcode between them in the parameter domain (no tandem
decode/re-encode loss).

| Target | Over-the-air vocoder | Status |
|--------|---------------------|--------|
| DMR, YSF (DN), NXDN, P25 Phase 2, dPMR | AMBE+2 half-rate, 2450 bps voice / 3600 bps with FEC | planned |
| P25 Phase 1, YSF VW | IMBE full-rate, 4400 bps voice / 7200 bps with FEC | planned |
| D-STAR | AMBE 2400 bps voice / 3600 bps with FEC | planned (needs a published source for the format — see PATENTS.md) |
| M17 | Codec 2 3200 (voice) / 1600 (voice+data) | planned |

## Iterations

### 1. Core MBE model — DONE (2026-10-29)
- Unquantised analysis (pitch, per-band V/UV, magnitudes) and synthesis.
- `tests/test_sine.c`: 65 pure tones 100–3000 Hz, all pass with frequency error
  < 0.05 Hz, level within 0.02 dB, spectral purity ≈ 35–38 dB.
- `tools/vocodec`: WAV → params → WAV round trip.

### 2. Patent and specification research — DONE (2026-10-29)
- docs/PATENTS.md filled; `tools/fetch_patents.sh` pulls the texts into refs/.
- Finding: US 8,359,197 (active in US until 2028-05-20) contains the full
  AMBE+2 half-rate tables (bit allocation, voicing/gain/PRBA/HOC codebooks,
  block lengths, bit order, tone frames). All older MBE/IMBE/AMBE patents expired.
- Decision taken (user may override): build the half-rate module from that
  patent behind a build flag `VOC_ENABLE_AMBE2_HR`, off by default.
- Open: FEC + scrambling details for the 72-bit frame (claimed, not described);
  D-STAR quantiser tables (check US 6,199,037 text); TIA-102.BABA access.

### 3. Speech test harness — DONE (2026-10-30)
- `tools/fetch_speech.sh`: 30 CMU ARCTIC utterances (6 speakers, licence
  allows any use), resampled to 8 kHz in refs/speech/.
- `tools/vocompare`: envelope log-spectral distance, 1/3-octave long-term
  spectrum deviation, level; `make speech` runs `tests/run_speech.sh`.
- Unquantised baseline: LSD 3.56 dB, worst LTAS band 0.75 dB, level 0.21 dB.
  Gate set at LSD 4.5 / LTAS 3.0 / level 1.5 dB.
- `tests/test_tones.c`: level sweep -50..-1 dBFS, harmonic two-tones, 100-3000 Hz
  chirp (flat within 0.02 dB). The chirp exposed phase cancellation on pitch
  renumbering; synthesis now pairs harmonics by frequency (MQ-style tracks).
- Note: non-harmonic two-tones (DTMF) cannot be represented by one f0 — they
  need the half-rate tone frames (US 8,359,197 Table 7 / Appendix C).

### 4. Analysis robustness for speech — DONE (2026-10-30)
- `vocodec -t` dumps the per-frame f0 / voicing track.
- vocompare gained `per`/`pera` (periodicity difference dec-ref) to measure
  voicing faithfulness; V/UV threshold tuned on the corpus 0.2 -> 0.4
  (per -0.072 -> -0.013).
- One-frame look-back pitch continuation: pitch jumps >30% between voiced
  frames 1.0% -> 0.5%.
- Speech now LSD 3.36 dB, LTAS 0.67 dB; gate tightened to LSD 4.0.
- Deferred: look-ahead tracking (costs a frame of delay), pitch-adaptive
  window for very low voices.

### 5. AMBE+2 half-rate 49-bit frame — DONE (2026-10-30)
- `tools/gen_hr_tables.py` extracts all tables/codebooks from the patent
  text with row validation -> `src/ambe2hr_tables.c`.
- `src/ambe2hr.c`: encoder + decoder, voice and tone frames (single tones,
  36 DTMF/Knox/call-progress decodes). Build with `make HR=1`.
- `tests/test_hr.c`: encoder/decoder lock-step over 2000 frames, tone round
  trip, 20000-frame fuzz. `test_sine -m hr`: 65/65 tones pass (freq within
  the format's 31.25 Hz tone grid, level ±1.5 dB, purity ≥ 20 dB).
- Speech through 49 bits (`MODE=hr make speech`): LSD 4.22 dB, LTAS 1.86 dB,
  level 0.33 dB. Gate LSD 4.5 / LTAS 2.5.
- Interpretation points listed in docs/AMBE2HR.md.

### 6. Validate the half-rate interpretation — DONE (2026-10-30)
- Codebook-fit study (docs/AMBE2HR.md): DCT normalisation, PRBA formation
  and rho = 0.65 confirmed; magnitude scale set to 2 (bitstream = peak/2).
  HR speech LSD 4.21 dB, LTAS 1.73 dB, level 0.30 dB.
- DTMF/Knox/call-progress encoding via `src/tonedet.c`; 16 DTMF digits pass.
- US 12,451,151 (tone frame detector, to ~2042) read; decoder kept outside
  claim 1.
- Still open, needs the user: a reference bitstream for items 1 and 3.

### 7. Concealment, reduced rate, FEC — DONE (2026-10-30)
- Frame repeat/fade/mute; 42..48-bit frames; `src/fec.c` (Golay 23/24,
  Hamming 15, exhaustively tested); 72-bit channel frame structure from the
  claims with placeholder scrambler; BER simulation (LSD 4.21 -> 4.67 dB at
  5% BER). See docs/AMBE2HR.md.
- Open: scrambler generator, Golay polynomial, on-air bit order for the
  72-bit frame (needs TIA-102.BABA-A or a reference capture).

### 8. Source check for IMBE, D-STAR, Codec 2 + codec framework — DONE (2026-10-30)
- **IMBE (P25 Phase 1, YSF VW): blocked on a source.** US 5,630,011 describes
  the IMBE frame (8-bit pitch, K voicing bits, 79-K spectral bits, 6-block
  DCT, PRBA) but its equations are images in the patent text, and the
  per-L bit-allocation/step-size tables are in TIA-102.BABA, which is
  purchasable from TIA. Patents expired, so once the document is
  available this mode has no IP obstacle.
- **D-STAR AMBE: no source found.** US 6,199,037 (expired) has full
  codebooks (Appendices A-D) but for a 2-subframe/40 ms AMBE variant, not
  D-STAR's 20 ms frames. No published document is known to contain the
  D-STAR quantiser.
- **Codec 2 / M17:** the design document (D. Rowe, codec2.pdf) gives the
  algorithm and bit allocations (3200: 7 pitch, 5 energy, 2 voicing,
  50 LSP-difference bits) but not the quantiser tables, which exist only
  as data files in the LGPL codec2 repository. A bit-exact clean-room
  version would need those files. Instead `src/codec.c` can link the
  unmodified LGPL libcodec2 (`make C2=1`), which is legal for commercial
  use when dynamically linked.
- **Codec framework:** `include/voc_codec.h` (`voc_enc`/`voc_dec`, modes
  model/hr/hr72/c2-3200/c2-1600, erasure concealment). `vocodec -m MODE`
  uses it. Results identical to before the refactor.

### 9. Decisions needed from the user
1. Buy TIA-102.BABA (and the half-rate annex BABA-A) -> unblocks IMBE
   full-rate and very likely the 72-bit FEC/scrambler details.
2. Codec 2: link libcodec2 (recommended) vs. clean-room reimplementation
   using the repository's codebook data files.
3. Reference bitstream for half-rate validation (capture or owned device).

### 10. Bitstream files, transcoding, hardening — DONE (2026-10-30)
- `vocodec -e/-d MODE` (bitstream files, frames packed MSB first into
  ceil(bits/8) bytes) and `vocodec -x IN OUT` (transcoder).
- `voc_decode_params`/`voc_encode_params`: MBE-family transcoding in the
  parameter domain. hr -> hr re-quantisation is idempotent (1000/1000
  random frames, ~99% of real speech frames bit-identical); a PCM tandem
  instead costs ~+1 dB LSD (e.g. 4.09 -> 5.20). hr <-> hr72 is FEC add/strip
  only. Non-MBE pairs (Codec 2) go through PCM.
- Whole test suite clean under ASan + UBSan.
- Speed (Apple M-series, float): encoder ~50x real time, decoder ~900x.
  Encoder cost is dominated by the pitch grid search.

### 11. Encoder speed — DONE (2026-10-30)
- Band energies from prefix sums, kernel loop limited to +/-8 bins:
  -13% encoder time, results unchanged.
- `make FAST=1`: coarser pitch grid (1.2%), 6 candidates, 14 refinement
  steps: 2.7x faster than the default (0.69 s for 94 s of speech, ~136x
  real time on Apple M-series), all tests pass, speech LSD 4.19 dB
  (half-rate), pitch jumps 0.5% -> 0.7%.

### 12. Packaging and API — DONE (2026-10-30)
- docs/API.md (modes, bit conventions, return codes, threading, real-time
  notes); examples/minimal.c builds against the public headers only and
  runs in `make test`.
- `make install` / `uninstall` (PREFIX, DESTDIR): libvocals.a, headers in
  include/vocals, vocals.pc, vocodec. Verified with a staged DESTDIR install
  and an out-of-tree build.
- Build fix: objects now rebuild when HR/C2/FAST/EXTRA change
  (build/.flags); previously `make` after `make HR=1` silently reused HR
  objects. `make test` now builds all targets.
- FEC syndrome tables made const (src/fec_tables.c, generated): no lazy
  initialisation race, 8 KB moved from RAM to ROM. No mutable global state
  remains outside HR_STATS diagnostics.

### 13. Fixed-point synthesiser — DONE (2026-10-30)
- `make FIXED=1` swaps src/synthesis.c for src/synthesis_fx.c: uint32
  phase accumulators (frequency sweeps as a second-order increment),
  interpolated Q15 cosine table (const, generated), Q12 amplitude ramps,
  Q8 int32 voiced sum, int32 512-point inverse FFT with Q15 twiddles for the
  unvoiced part. Float remains only in per-frame parameter conversion.
- Versus the float synthesiser on the 30-file corpus (hr bitstreams):
  sample SNR mean 69.5 dB, worst 64.6 dB, max |diff| 7 LSB;
  LSD 4.20 vs 4.21 dB. All tests pass; 65/65 tones in both modes.
- Overflow: amplitudes clamped at 2x full scale so the voiced sum stays
  <= 2^30. New test_tones "extremes" check (huge voiced/unvoiced/mixed
  frames must saturate cleanly) passes under UBSan in both builds.
- Build fix: libvocals.a is now recreated instead of updated (`ar rcs` on
  the old archive had kept stale members, so switching FIXED kept linking
  the float synthesiser).

### 14. Cheaper half-rate parameter decode — DONE (2026-10-30)
- Inverse DCTs evaluate only the non-zero coefficients (6 per block, 8 for
  the PRBA vector), with cos(k a) from the Chebyshev recurrence: per-frame
  cosf calls drop from up to ~850 to at most 64 (L + 8). Bitstreams
  bit-identical on all 30 corpus files; decoded audio within 1 LSB.
- Decoder speed on Apple M-series, 935 s of hr speech: float 1.10 s
  (~850x real time), FIXED=1 0.49 s (~1900x).
- Decision: the remaining per-frame float work (~L exp2f plus a few hundred
  multiply-adds) stays float; on an FPU-less MCU it runs in software float
  once per 20 ms, while all per-sample work is integer (FIXED=1).

### 15. First real-traffic validation: YSF DN — DONE (2026-10-31)
- Receive-only YSF reflector capture (tools/ysf_cap.c) from US-KCWide
  (YSF32453). Frame decoding from Yaesu spec rev. 1.01: FICH (CRC-16,
  Golay(24,12) systematic, K=5 trellis, 5x20 dibit interleave) and V/D mode
  type 2 voice (27 bits x3 + 22 + pad, PN(9,5) whitening, 26x4 interleave).
- Capture of 524 frames: every FICH CRC passes; all 2590 DN voice units
  have 27/27 agreeing triplets. Decoded with our hr (49-bit) decoder the
  result is real speech: smooth pitch contours (511/511 consecutive voiced
  frames within 15%), natural voicing. First external confirmation of the
  US 8,359,197 49-bit layout interpretation; confirmed by ear in CodecAll.
- Observed: one radio sends frames with pitch index 120-127 during speech
  pauses (19% of its frames); the patent does not define them. Currently
  concealed (repeat + fade); next: decode them as silence (INTERP).
- CodecAll (macOS app, user's design): per-codec FrameEngine supplied by
  the Source subclass; YSFEngine output bit-identical to the verified
  reading.

### 16. NXDN, and the first official vocoder test vectors — DONE (2026-10-31)
- NXDN reflector (TG 31313, Kansas City Wide) capture: tools/nxdn_cap.c.
  Each 33-byte network frame = LICH + SACCH + four raw 49-bit AMBE+2
  frames at bit offsets 40, 89, 152, 201. In a simultaneous YSF+NXDN
  capture all 428 NXDN voice frames are bit-identical to the YSF DN ones.
- NXDN TS 1-A 7.2 EHR test vectors (49-bit and 72-bit):
  - Tone 1031 Hz at -22 dBm0: our decoder gives a tone frame at 1031.3 Hz,
    amplitude 1866 vs 1815 expected (+0.24 dB) — confirms tone scaling.
  - Silence: pitch index in 120-127, i.e. the "reserved" frames seen on
    YSF are the standard silence frame. Next: decode as silence, not
    conceal.
  - 72-bit FEC: our placeholder differs in 33-35 of 72 bits; no contiguous
    Golay codeword in the vectors, so the 72 bits are interleaved. Needs
    TIA-102.BABA-A, or DMR(72)/YSF(49) pairs, e.g. via XLX458's DMR side.
- CodecAll: NXDNSource + NXDNEngine (LICH steal flag honoured).

### 17. TX mechanism; YSF transmit — DONE (2026-10-31)
- CodecAll TX path, codec-independent: AudioInput (8 kHz, 20 ms) ->
  VoiceEncoder -> FrameEngine.beginTransmission/encode/endTransmission ->
  Link.send. Receive-only engines inherit no-op defaults.
- YSF: YSFCodec encodes FICH (Appendix A Golay matrix), DCH units and DN
  voice; all 622 captured frames are regenerated bit-exact from their
  decoded contents. TX -> RX loop identical.
- Live: transmitted to US-PA Parrot (YSF22022); its echo frames arrive intact
  (1115 frames, all FEC/CRC checks pass), replayed in the
  app: speech heard, but soft and buzzy — mic level too low; at low level
  our encoder turns room noise into voiced frames at the 65 Hz pitch floor.
  Fixed for testing with a simple mic AGC in CodecAll (median speech
  -30 dBFS); audio shaping otherwise belongs to MSeven.
  Pitch continuity of our encoder 95% vs 100% for DVSI radios —
  encoder pitch tracking worth tuning.
- Vocoder follow-ups: encoder behaviour on low-level noise (voiced at the
  pitch floor); gain range at high levels (DVSI codecs sound "steely"
  above about -25 dBFS); decoder silence frames; spectral enhancement.
- Open: TX uses the AMBE+2 half-rate encoder (US 8,359,197, US until
  ~2028-05) — user aware, deferred. YSFLink should not require poll
  replies (DE-Parrot 99999 never answers).

### 18. Encoder noise gate; D-STAR groundwork (2026-10-31)
- Encoder: white noise was analysed ~55% voiced (84-96% after hr coding)
  at the pitch floor: a sinusoid fitted to a noise band B FFT bins wide
  explains ~5.3/B of it, which is large at low pitch. Fix (src/analysis.c):
  a frame whose harmonic fit error, divided by what noise leaves at that
  pitch, exceeds 0.6 is wholly unvoiced. Noise now 0-1% voiced at -70..-30
  dBFS; speech LSD 3.42 (was 3.36) model, 4.25 (was 4.21) hr; LTAS better.
  Regression test: test_tones "noise". TX only — RX unaffected.
- Tried and REVERTED at the user's request: decoding the NXDN silence
  pattern (pitch index 120-127) as hard silence. RX stays as validated by
  ear (concealment); RX output byte-identical to before.
- NXDN EHR tone vector test added (1031.25 Hz, +0.25 dB re -22 dBm0).
- Not pursued: AGC/levels beyond the simple CodecAll mic AGC (MSeven's
  AudioUnit chain handles audio shaping).
- D-STAR: JARL "Digitalization Technology Standard" Ver. 6.0a (2022) in
  refs/dstar/docs. Its FEC/interleave/scrambler cover the radio header and
  the air interface only; voice is the opaque AMBE-2020 3.6 kbps-with-FEC
  72-bit frame. No public description of the 48-bit voice parameters or
  their FEC (US 5,630,011 covers IMBE/INMARSAT; the open 2013 decoder was
  reverse engineered and is excluded).
  tools/dstar_cap.c (DExtra, XRF458 module A = Kansas City Wide) works.
  The 72-bit frames contain no contiguous Golay codeword: interleaved.
  Plan: (1) GF(2) null space over thousands of frames to find c0's
  positions and parity; (2) paired D-STAR/YSF captures of the same
  transmissions (the reflector transcodes) to map the 48 voice bits
  against the decoded AMBE+2 parameters.

### 19. Next unblocked items
- Measure FIXED=1 cycles on real Cortex-M hardware or a cycle-accurate
  simulator (needs an arm-none-eabi toolchain; none installed here).
- Integer analyser (encoder) if an MCU encoder is wanted.
- Shared-library build (libvocals.so/.dylib) with symbol visibility.
