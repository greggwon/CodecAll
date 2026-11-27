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
| DMR, YSF (DN), NXDN | AMBE+2 half-rate, 2450 bps voice / 3600 bps with FEC | done (RX and TX on air); P25 Phase 2 and dPMR use the same frame |
| P25 Phase 1, YSF VW | IMBE full-rate, 4400 bps voice / 7200 bps with FEC | library done from TIA-102.BABA (2026-11-16); network link next |
| D-STAR | AMBE 2400 bps voice / 3600 bps with FEC | done (RX and TX on air; tables fitted from captures, docs/DSTAR.md) |
| M17 | Codec 2 3200 (voice) / 1600 (voice+data) | codec only, via libcodec2 |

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

### 19. D-STAR AMBE 72-bit frame solved; 48-bit map started (2026-10-31)
Data: 30-min simultaneous capture XRF458 A (D-STAR) + YSF32453, Kansas City
Wide transcodes between them; YSF arrives 0.43 s ahead of D-STAR. 33,121
distinct D-STAR frames.
- 72 bits = 12 groups of 6, slot s of group g at bit 6g+s:
  s0 = c0 data (u0, 12 bits, g0 = MSB), s1 = c0 parity, s2 = c1 data,
  s3 = c1 parity, s4/s5 = unprotected (u2, u3). c0, c1: Golay(23,12),
  generator 0xC75, in "data slots then parity slots" order; bits 67/69 are
  the 24th bits. c1 is XORed with a PN sequence p(0) = 16*u0,
  p(n) = 173 p(n-1) + 13849 mod 65536, bit = p >= 32768 (the IMBE
  modulation of TIA-102.BABA, a published standard — hypothesis form; the
  positions/verification are from our captures). Verified: c0 valid in all
  frames tested, descrambled c1 valid in 3000/3000.
  (Found by: GF(2) null space of the frame matrix — 11 relations on the
  24 s0/s1 positions — then Golay validity searches.)
- 48 voice bits = u0 (12) + u1 (12, descrambled) + u2 (12) + u3 (12).
  Mutual information against paired YSF parameters:
  pitch: 7-bit index b = u0.0..u0.5 (MSB first) + u3.11 (LSB);
         f0/8000 = 2^-((b + 195.07)/45.86) fitted (rms 0.0075 oct) — the
         AMBE+2 Eq. [1] quantizer (195.626, 45.368) within error.
         Correction (2026-11-01): against the YSF f0 itself (not its
         index) every b from 48 to 102 decodes 5.3% low with 195.626;
         src/dstar.c uses 192.126 (the curve shifted 3.5 steps).
  voicing: u3.1..u3.4 (+ u0.0 correlates via pitch range).
  gain/level: u0.6..u0.10 (+ u0.11?).
  u1, u2, rest of u3: no pitch/voicing/level information — spectral
  shape (PRBA/HOC-like), to be mapped next.
- gain: 6 bits gi = u0.6..u0.9 (MSB first) + u3.5 + u3.6; ABSOLUTE (not
  differential): YSF G = 0.144*gi - 0.025 (log2), 0.87 dB/step.
- voicing: 4 bits u3.1..u3.4, 16 entries, mostly "voiced up to band N"
  patterns (codebook estimated from paired YSF band voicing).
- spectral: the remaining 31 bits (u0.10, u0.11, u1, u2, u3.0, u3.7-10).
  Predicted from the previous frame (rho 0.65: held-out R2 0.73 vs 0.66
  for the previous frame alone). Working field hypothesis (pairwise
  interaction analysis): A u0.10 u0.11 u1.0-4 u3.7 u3.8 (9), B u1.5-9
  u3.9 u3.10 (7), C u1.10 u1.11 u2.0 u2.1 (4), D u2.2-5 (4), E u2.6-9
  (4), F u2.10 u2.11 u3.0 (3).
- Prototype decoder (pitch/gain/voicing + estimated additive tables):
  energy contour follows the YSF decode of the same speech (corr 0.90),
  but spectra are wrong for talkers other than AE5ME (KD4CAU: -13 dB below
  1 kHz): 85% of training frames were AE5ME via the M17 transcoder.
- Resolved with the full 2-hour capture (129k paired frames, 15+ talkers):
  the 31 spectral bits map onto the AMBE+2 representation of the
  prediction residual (rho 0.65, Table 4 blocks): R1 = u0.10 u0.11 u1.0
  u3.7 u3.8, R2 = u1.1 u1.2, R3 = u1.3 u1.4, R4 = u1.5 u1.6 u3.9, R5 =
  u1.7, R6 = u1.8 u3.10, R7 = u1.9 (scalar-like), HOC blocks 0-3 =
  u1.10 u1.11 u2.0 u2.1 / u2.2-5 / u2.6-9 / u2.10 u2.11 u3.0. Magnitude
  scale: synthesis amplitude = 2 x magnitude (measured offset 1.001 log2,
  same as our AMBE+2 interpretation). Estimated additive tables + 1.15
  contrast: held-out talkers within -2..+2 dB level of the YSF rendering.
- Library: src/dstar.c + generated src/dstar_tables.c, codec mode "dstar"
  (decode only, always built: the D-STAR AMBE patents have expired); C
  matches the Python reference decoder (tools/dstar). Next: listening test
  in CodecAll; Golay correction of c0/c1; better tables as data grows.

### 20. D-STAR spectral tables rebuilt (2026-11-01)
Full record, with sources and evidence per step: docs/DSTAR.md (D9-D14).
- Ablation: the buzz is the spectral envelope (LSD 6.87 dB; 1.97 dB with
  the reference envelope), not pitch or voicing.
- The D-STAR/YSF pairing was off by up to several frames: D-STAR packets
  arrive in bursts and were paired by arrival time. Now paired by DSVT
  sequence number and per-chunk pitch alignment (tools/dstar/build_seq.py).
- New spectral decoder: one 64-point log2 envelope row per field index,
  predicted from the previous envelope with rho 0.80 (fitted; the leakage
  of US 6,131,084), fitted through time (tools/dstar/fit_env.py).
  Held-out talkers 0.73 of the envelope variance explained; all frames
  0.79 / 4.0 dB shape error vs 0.64 / 5.2 dB for the section 19 tables.
- Speech origin (native D-STAR, DMR via BM3104, M17 via M17LNK) does not
  change the fit: the transcoded reference is not the limit.
- Captures now kept in refs: qso1, now1, kcw3 (paired), xlx245z (Japan,
  out-of-sample test only).

### 21. Synthesiser: regenerated phase and formant enhancement (2026-11-01)
Record of the listening tests that led here: docs/DSTAR.md D15-D21.
- Voiced synthesis now follows US 5,701,390 (expired): harmonic l paired
  with harmonic l; phase at each frame boundary = l x the fundamental's
  running phase + a phase regenerated from the log2 envelope (odd kernel
  0.44/m, |m| <= 19, roll-off 0.72 per harmonic above L); one continuous
  sinusoid only for l < 8 with pitch change under 10%, otherwise a 50-sample
  trapezoid cross-fade. Replaces frequency-nearest pairing and
  phase-locked harmonics (all harmonics peaking together: the "ring").
- Formant enhancement before synthesis, US 5,247,579 Eq. (3)-(6) (expired):
  first-order all-pole fit, weights capped at 1.2. Our addition: the
  frame's energy is restored afterwards so levels do not change.
- Same in src/synthesis_fx.c; fixed vs float sample SNR 43-55 dB on three
  hr captures (section 13's 64.6-69.5 dB was on the speech corpus, so not
  directly comparable). Levels identical.
- Levels within 1% of before on every clip; no frame-boundary clicks.
  Listening (YSF, D-STAR, NXDN): "noticeably less tingy on the end of
  syllables"; with enhancement "clearer and crisper".

### 22. D-STAR: Golay correction; gain/voicing refit checked (2026-11-01)
Record: docs/DSTAR.md D22-D23.
- c0 and c1 are now Golay-corrected (up to 3 bits each); bit 67 is c0's
  parity, so 4 errors in c0 are detected. voc_decode returns the corrected
  count and conceals above 5, as for hr72. No correctable errors occur in
  211k captured reflector frames (only the end-of-stream filler fails), so
  this is for raw RF sources; injected 1-3 bit errors are all corrected.
- Gain/voicing refit on the new pairing: 3.14 -> 3.10 dB level spread,
  0.884 -> 0.887 band agreement held out; not adopted.

### 23. AMBE+2 72-bit channel frame solved; DMR decodes (2026-11-02)
Record: docs/AMBE2HR.md (72-bit channel frame), steps 1-5.
- Found from a receive-only TGIF capture (13,983 DMR frames) plus the two
  NXDN TS 1-A EHR test vectors: Golay generator 0xC75 for c0 (with overall
  parity) and c1; c1 sequence = TIA-102.BABA's (our placeholder was
  already right); on-air order = c0 c1 u2 u3 down 4 columns of 18.
- voc_hr_fec_encode/decode now bit-exact with both NXDN vectors; every
  captured TGIF frame passes both Golay checks; speech decodes.
- src/fec.c gains the 0xC75 Golay codes (voc_golay23r/24r_*), now also used
  by src/dstar.c.
- Networks: BrandMeister refuses this receive-only client's configuration;
  TGIF accepts it (account "User Security" password; talkgroup set in
  TGIF Self Care, the TS2= option is ignored).
  Update 2026-11-14: BrandMeister does accept a non-radio client through
  the Open DMR Terminal service (Rewind service 0x21, UDP 54006, plain DMR
  ID + hotspot security password, self-subscription to talkgroups); the
  refusal above was the Simple Application service (0x20, UDP 54005),
  which needs an admin-issued application ID. See docs/CLEANROOM.md.

### 24. DMR transmit; DMR both ways on TGIF (2026-11-02)
- Burst coding written from ETSI TS 102 361-1 V2.7.1 (refs/dmr, free from
  etsi.org): voice LC header and terminator (RS (12,9) + CRC mask,
  BPTC (196,96), slot type Golay (20,8), MS data sync), voice superframe
  (MS voice sync in A, embedded LC in B-E with QR (16,7,6) EMB and the
  Hamming (16,11,4) BPTC + 5-bit checksum, null F).
- tools/dmr/dmr_tx.py re-encodes the TGIF capture's headers (5/5),
  terminators (7/7) and FLCO 0 embedded LC bit for bit; the remaining
  superframes carry talker alias (FLCO 4). CodecAll's DMRCodec reproduces
  dmr_tx.py's vectors byte for byte.
- On air (user): W5GGW in TGIF last-heard; TGIF parrot playback of our
  encoded speech "sounds great"; live TG 4455 decode intelligible.
- App fixes the same day: 300 ms playout prebuffer (TGIF packet gaps:
  1% over 256 ms), and UDP links now send their goodbye (RPTCL, YSFU)
  before closing (TGIF showed the hotspot still connected).
- D-STAR refit with four times the paired data: no gain (DSTAR.md D24).

### 25. Next unblocked items
- Measure FIXED=1 cycles on real Cortex-M hardware or a cycle-accurate
  simulator (needs an arm-none-eabi toolchain; none installed here).
- Integer analyser (encoder) if an MCU encoder is wanted.
- Shared-library build (libvocals.so/.dylib) with symbol visibility.

## 26. IMBE full-rate from TIA-102.BABA (2026-11-16)
- The user supplied TIA member copies of TIA-102.BABA (2003) and
  TIA-102.BABA-1 (2009, half-rate annex), kept in refs/tia/ (not in git).
  The PDFs' text layer drops digits 1-9 and ligatures; tools/imbe/pdftok.py
  restores them from `mutool trace` glyph ids and reads tables by position.
- src/imbe.c: Section 6 quantisers (pitch, V/UV, gain vector DCT, higher
  order DCT coefficients, prediction with rho of Equation (55)), Section 7
  bit prioritisation, Golay (23,12) (the 0xC75 code, matrix checked),
  Hamming (15,11) of g_H, u0-keyed modulation and the Annex H interleave.
  Modes "imbe" (88-bit voice frame) and "imbe144" (144-bit channel frame).
- tests/test_imbe.c: bit map equals the standard's Section 10 example
  (Tables 8-10) apart from two misprints there that contradict Figure 22;
  channel coding with 3+3+3+3+1+1+1 errors; encoder/decoder lock-step.
  The example's own w0 = 2pi/35.125 gives L = 15 by Equation (47), not
  the 16 it states; its tables are for L = 16.
- Speech (30 ARCTIC files): LSD 5.51 dB, worst 1/3-octave 1.60 dB, level
  0.29 dB (half-rate: 5.42 / 1.93 / 0.15). Pure tones are only as exact
  as the harmonic grid of the quantised pitch (no tone frames in IMBE).
- P25 reflector traffic (KCW reflector 31313, 172.238.171.106:41000,
  captured receive-only as W5GGW): every voice record carries u0..u7,
  FEC removed, MSB first, in 11 bytes at offset 10 (0x62/0x6B), 1
  (0x63/0x6C), 5 (0x64-0x69, 0x6D-0x72) and 4 (0x6A/0x73). 0x65 bytes 1-3
  are the talkgroup (31313), 0x66 bytes 1-3 the source radio ID; 0x80
  ends a call. 56 s of two stations decoded through `vocodec -d imbe` to
  clear speech (the user listened). The transcoding gateway does not
  toggle the sync bit b(L+2), so it cannot be used to check alignment.
  An earlier TG 69 burst decoded to nonsense (b0 207, zero frames): a
  key-up without speech, not a layout problem.
- CodecAll: P25Link (poll 0xF0 + callsign every 5 s, unlink 0xF1) and
  P25Engine ("imbe"); Add menu "P25 Source (Kansas City Wide)". RX only;
  TX next, rebuilt byte for byte from the captured records.

## 27. GSM 06.10 full rate for EchoLink (2026-11-16)
- The user chose a codec of our own over bundling libgsm, to keep CodecAll
  clean-room. src/gsm610.c transcribes ETSI EN 300 961 clause 5 (16/32-bit
  saturating arithmetic, procedures 5.2.0-5.3.7, Tables 5.1-5.6) with the
  standard's variable names. Mode "gsm": the 33-byte RTP frame of RFC 3551
  (0xD signature + 76 parameters MSB first, 264 bits), always built.
- tests/test_gsm.c: bit-exact on the first run against all five digital
  test sequences without homing (SEQ01-05: 2788 frames, encoder and
  decoder, every word). Homing frames (clause 4) are optional and not
  implemented. Lost or unsigned frames repeat the last parameters twice,
  then fade 6 dB per frame.
- Speech (30 ARCTIC files, delay 0): LSD 3.26 dB, worst 1/3-octave 2.98 dB,
  level 0.30 dB. PASS with gsm limits 3.5 / 3.5.
- Next: the EchoLink link in CodecAll. Directory login over TCP 5200 before
  every station contact (port triggering), refreshed every 360 s while any
  EchoLink shortcut exists (Javecho's LogonUpdateTask), logoff "OFF-V" when
  the last one goes; RTCP SDES/BYE on 5199, RTP payload type 3 on 5198
  (four GSM frames per packet). Shortcut = destination + user + password.
  Protocol facts from the user's Javecho and theBridge.
- CodecAll EchoLink (same day): EchoLink.swift. EchoLinkDirectory (login
  "l" + call + AC AC + password + CR + ONLINE/BUSY/OFF-V + version
  "(HH:mm)" + CR + location + CR -> "OK"; station list "S" -> 4-byte
  little-endian length + zlib: "@@@", count, call/info/node/IP lines,
  "+++"; a logged-out address gets a "NOT LOGGED IN" message list).
  EchoLinkPresence keeps each account logged in while any EchoLink
  shortcut exists (360 s, BUSY while connected, OFF on the last removal);
  register/unregister by shortcut ID for the target app too. EchoLinkLink:
  login, look up the destination (callsign or node number), then UDP from
  local 5199/5198 to the station's 5199/5198: RR+SDES every 8 s (Javecho's
  layout and padding), audio C0 03 seq + 8 zero bytes + 4 x 33 GSM, BYE
  on Disconnect; a received transmission ends after a 1.2 s audio gap.
  Shortcut = destination + user + password (+ location). Sandbox: incoming
  network connections enabled. Add menu: "EchoLink Source (W0FH-L)".
  Directory host servers.echolink.org (recommended: A/AAAA rotation);
  every request resolves it again, but a Connect reads the station list
  from the same address that answered its login.
  Connection status shows each step (LinkEvent.progress): directory login
  (and the server that took it), lookup, "sent station info to UDP
  5199", resent every 8 s; from the second try "Port check failing: …
  UDP 5198/5199 is not getting through" (the user's rule: no station-info
  reply is the sign of no port traversal), then "UDP 5199 replies arriving; UDP 5198 audio
  arriving / no audio yet". A local 5198/5199 already in use (Javecho
  running) is reported. Add menu: *ECHOTEST* (node 9999) as the port check.
  Not yet: SDES name (callsign only), inbound connections, chat/info text
  display (logged only).
