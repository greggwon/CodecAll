# D-STAR voice (DVSI AMBE, 72-bit frame): discovery record

How each part of `src/dstar.c` / `src/dstar_tables.c` was found, in the
order it was found, with the source, method and evidence for each step.
Nothing here comes from a vocoder implementation: see "Sources" below and
docs/CLEANROOM.md. Decode only; the D-STAR AMBE patents have expired.

## Sources

Used:

- JARL "Digitalization Technology Standard" Ver. 6.0a (2022), refs/dstar/docs:
  radio header, air-interface FEC, interleave and scrambler. It treats the
  72-bit voice frame as opaque (no voice parameter description).
- TIA-102.BABA (published P25 vocoder standard): the form of the PN
  modulation used on c1 (D2).
- US 8,359,197 B2 (AMBE+2 half-rate): pitch quantizer Equation [1] (D4),
  as already implemented from the patent text in src/ambe2hr.c.
- Patents read for the spectral quantizer, none of which describes the
  D-STAR frame: US 6,131,084 (dual-subframe quantization, 90 ms;
  prediction leakage 0.8), US 6,161,089 (multi-subframe, 40 ms),
  US 2010/0088089 A1 (mentions a 48-bit / 20 ms / 2400 bps split of 39
  spectral + 6 pitch + 3 voicing bits; does not match the D-STAR fields),
  US 6,199,037 B1 (joint voicing/pitch), WO 1992/010830 A1, US 6,377,916 B1.
- Our own receive-only captures (below), decoded with our own YSF
  (Yaesu spec) and AMBE+2 (US 8,359,197) decoders.
- General tools: numpy, PyTorch 2.1.1 as a generic least-squares optimiser.

Not consulted: mbelib, DSD/DSDcc/DSD+, OP25, JMBE/SDRTrunk, any DVSI chip
or radio firmware, any published "reconstructed" AMBE tables. The 2013 open
D-STAR decoder (reverse engineered) is excluded for the same reason.

## Data

All receive-only, own callsign, no voice transmitted. Kansas City Wide is
one conversation carried on several modes; the XLX458 reflector transcodes
between them with DVSI hardware, so the same speech arrives as D-STAR
(XRF458 A, tools/dstar_cap.c, DExtra) and as YSF (YSF32453,
tools/ysf_cap.c).

| Files (refs/dstar, refs/ysf) | Captured | Length | Use |
|---|---|---|---|
| test60.dsc / test60.ysc | 2026-10-31 | 60 s | first look |
| pair30.dsc / pair30.ysc | 2026-10-31 | 30 min | frame layout (D1-D3), first field map |
| pair2h.dsc / pair2h.ysc | 2026-10-31 | 2 h | field map (D5-D8), tables |
| now1.dsc / now1.ysc | 2026-11-01 | 150 s | pitch check, ablation (D9) |
| qso1.dsc / qso1.ysc | 2026-11-01 | 10 min | tables |
| kcw3.dsc / kcw3.ysc | 2026-11-01 | 30 min | tables, origin study (D13) |
| xlx245z.dsc | 2026-11-01 | 40 s | XLX245 Z (Japan): out-of-sample listening only, never trained on |

The YSF side is decoded to AMBE+2 parameters (pitch, gain, band voicing,
log2 harmonic magnitudes) by our decoder; those are the reference every
D-STAR field is fitted against. Limitation: the reference is itself coded
speech, one transcoding step away from what the D-STAR encoder heard (D13
measures how much that matters).

## Findings

### D1. Frame structure: 12 groups of 6 bits (2026-10-31)
- Method: the 72-bit frames hold no contiguous Golay codeword, so the
  bits are interleaved. GF(2) null space of the matrix of 33,121 distinct
  frames (pair30): 11 linear relations, all on 24 positions — slots 0 and 1
  of 12 six-bit groups.
- Result: slot s of group g is bit 6g+s; s0 = c0 data (12 bits, g0 =
  MSB), s1 = c0 parity, s2/s3 = c1 data/parity, s4/s5 unprotected.
- Evidence: c0 = Golay(23,12), generator 0xC75, "data slots then parity
  slots"; valid in every frame tested. Bits 67/69 are the 24th bits.

### D2. c1 is scrambled from c0 (2026-10-31)
- Hypothesis source: the IMBE modulation of TIA-102.BABA,
  p(0) = 16·u0, p(n) = 173·p(n−1) + 13849 mod 65536, bit = p ≥ 32768.
- Method: XOR c1 with that sequence seeded from c0's data, test Golay.
- Evidence: descrambled c1 is a valid Golay(23,12) codeword in 3000/3000.

### D3. 48 voice bits (2026-10-31)
- u0 (c0 data, 12) + u1 (c1 data descrambled, 12) + u2 (s4, 12) + u3
  (s5, 12) = 48 bits = 2400 bps.

### D4. Pitch: 7 bits, the AMBE+2 quantizer shifted (2026-10-31, corrected 2026-11-01)
- Method: mutual information of each voice bit with the paired YSF pitch;
  then fit of f0 against the index.
- Result: b = u0.0..u0.5 (MSB first) + u3.11 (LSB). First fit
  f0/8000 = 2^−((b+195.07)/45.86), i.e. US 8,359,197 Eq. [1]
  (195.626, 45.368) within error.
- Correction: compared with the YSF f0 itself rather than its index, every
  b from 48 to 102 decoded 5.3% low with 195.626; 192.126 (the curve
  shifted 3.5 steps) removes it. In src/dstar.c.

### D5. Gain: 6 bits, absolute (2026-10-31)
- Method: mutual information, then fit against the YSF gain G.
- Result: gi = u0.6..u0.9 + u3.5 + u3.6 (MSB first). Not differential:
  G ≈ 0.144·gi − 0.025 (log2), 0.87 dB/step; ds_gain[] holds the median
  YSF G per index.

### D6. Voicing: 4 bits (2026-10-31)
- u3.1..u3.4, 16 entries, mostly "voiced up to band N" patterns.
  ds_vuv[] is the majority YSF band decision per index (8 × 500 Hz bands).

### D7. Spectral fields: 31 bits in 11 fields (2026-10-31)
- Method: the remaining bits carry no pitch, voicing or level information.
  Pairwise interaction analysis (which bits only matter jointly), then the
  correlation of each field's MSB with one coefficient of an AMBE+2-style
  PRBA/HOC transform of the reference.
- Result (bit numbers 0-47 = u0..u3, MSB first):
  `R1 = 10 11 12 43 44`, `R2 = 13 14`, `R3 = 15 16`, `R4 = 17 18 45`,
  `R5 = 19`, `R6 = 20 46`, `R7 = 21`, `H0 = 22-25`, `H1 = 26-29`,
  `H2 = 30-33`, `H3 = 34 35 36` (ds_field_bits[]). Each field's MSB
  tracks one coefficient (scalar-quantizer-like).

### D8. First spectral tables: PRBA/HOC additive tables (2026-10-31)
- Additive per-field tables on the AMBE+2 PRBA/HOC representation of the
  prediction residual (ρ 0.65, Table 4 blocks), magnitude scale
  "synthesis amplitude = 2 × magnitude", contrast 1.15. Played in CodecAll:
  "partially understandable", with buzz on the syllables.
- Plateau: explained variance of the reference coefficients stayed low
  (R1 0.49, the rest lower) whatever we tried — prediction ρ 0 to 1, joint
  vs additive tables, per-coefficient prediction, more data.

### D9. The buzz is the spectrum, not pitch or voicing (2026-11-01)
- Method: ablation on 1500 frames of one talker; synthesise the D-STAR
  decode with one parameter set replaced by the paired YSF one; log-spectral
  distance (LSD) to the YSF rendering.
- Evidence: D-STAR decode 6.87 dB; with reference voicing 6.83; with
  reference pitch 6.93; with reference spectral envelope 1.97. Pitch,
  voicing and gain decoding are fine; the spectral tables are the problem.

### D10. Model-free ceiling: previous frames matter (2026-11-01)
- Method: a small neural network (PyTorch, 2 hidden layers) from the raw
  48 bits to the reference envelope (log2, 32 points 100-3800 Hz, mean
  removed), scored on talkers held out of training. Diagnostic only, not
  used in the decoder.
- Evidence: current frame only 0.20 explained; with the 2 previous frames
  0.36. So the spectrum depends strongly on earlier frames.

### D11. The pairing was misaligned (2026-11-01)
- Cause: D-STAR packets arrive in bursts of about 5 frames per 100 ms, and
  D-STAR frames had been paired to YSF frames by arrival time. Gain (slow)
  survived; the spectrum (fast) was smeared over several frames.
- Fix (tools/dstar/build_seq.py): order D-STAR frames by the DSVT sequence
  number (byte 14, 0-20) within each stream; align each 100-frame chunk to
  the YSF frame sequence by pitch agreement (fraction of frames with
  |b − (45.368·log2(8000/f0) − 192.126)| ≤ 2, search ±120 frames, keep
  ≥ 0.6). Chunks kept: pair30 157/341, pair2h 496/1034, qso1 218/266,
  now1 6/25, kcw3 126/456.
- Evidence: the chunk offsets found spread over about ten frames around the
  time-based estimate. Model-free probe on the new pairing: current frame
  0.25 (was 0.20); with 2 previous frames 0.56 (was 0.36).

### D12. Spectral decoder: per-field envelope rows + prediction (2026-11-01)
- Model (tools/dstar/fit_env.py): envelope e(n) = ρ·(e(n−1) − mean) +
  Σ fields T_j[index_j], output = scale·(e − mean), on a 64-point log2
  grid 100-3800 Hz, read off at each harmonic. ρ, the 112 rows of T and
  the scale are fitted by gradient descent through time (60-frame
  sequences) against the reference envelope.
- Evidence (held-out talkers, mean explained variance):

  | Variant | Explained |
  |---|---|
  | model-free network, 2 previous frames (D11) | 0.56 |
  | recursive additive, 32 points | 0.706 |
  | same, reference shifted one frame | 0.663 |
  | same + joint tables for field pairs | 0.671 |
  | recursive additive, 64 points | 0.719 |

  The simplest structure is the best. ρ settled at 0.80 on its own from
  a start of 0.5: the prediction leakage given in US 6,131,084.
- Listening test (one talker held out of the fit, 1192 frames): shape
  error to the reference 5.72 dB with the D8 tables, 4.81 dB (32 points),
  4.75 dB (64 points).

### D13. Origin of the speech hardly matters (2026-11-01)
- Question: is the transcoded reference what limits the fit? RPT1 in the
  D-STAR header shows where each transmission entered: the talker's own
  gateway (native D-STAR; the YSF reference is a transcode of the D-STAR
  bits), BM3104 (BrandMeister, DMR origin: the D-STAR bits are an encode
  of what the reference describes) or M17LNK (M17 origin: both are encodes
  of the same audio).
- Evidence (held-out talkers, kcw3 added): training on everything 0.731;
  on non-native origins only 0.732; on native only 0.676 (less data).
  Held-out DMR talker 0.80. Reference noise is not the limit; data is.

### D14. Final tables (2026-11-01)
- fit_env.py on all paired frames (86,939 scored), 64 points, 60 epochs:
  ρ = 0.804, scale 0.72-0.87. gen_dstar_tables.py writes
  src/dstar_tables.c (field bits, gain and voicing carried over from
  D5-D7).
- C decoder (src/dstar.c) vs the Python model: max difference 0.0126 log2
  (0.08 dB).
- All paired frames, both decoders (mostly in-sample for both): D8 tables
  0.639 explained, 5.17 dB shape error; D14 0.785, 4.01 dB.
- Out of sample: xlx245z (Japan, never trained on) decodes at the same
  level (speech −24.8 dBFS, was −24.3), peak −7.5 dBFS (was −6.6).

### D15. Listening: cleaner, but "shhh and bzzz" on the inflections (2026-11-01)
- User, D14 tables on the out-of-sample Japan clip: cleaner than D8, but
  "shhh and bzzz sounds are all over the top of voice inflections".
- Checks on the new pairing (all paired frames unless stated):
  - Channel errors: c0/c1 Golay syndrome failures 0.04-0.26% of frames
    by origin. Not the cause.
  - Pitch: 92.8% of voiced frames within 5% of the reference, 4.3% off by
    more than 20%, 0.7% octave errors.
  - Voicing: several of the 16 entries are ambiguous in the upper bands
    (entry 12 band 2 voiced 60%, entry 14 band 5 47%). Band agreement
    0.883 (D6 table), 0.889 (refitted), 0.905 with the per-band
    probability smoothed over frames (0.5). The reference flips more
    bands per frame (1.05) than the D-STAR decode (0.81), so flipping as
    such is not the cause.
  - Envelope: contrast close to the reference (per-frame spread 11.4 vs
    12.1 dB); extra contrast makes the error worse (4.01 dB at 1.0, 4.29
    at 1.2); bias under 1 dB at every frequency; frame-to-frame change
    smaller than the reference's (2.7 vs 4.2 dB). Energy in noise bands
    23.3% vs 23.5%; above 2 kHz +0.3 dB.
  - Level: frame energy error spread 4.4 dB (13% of frames off by more
    than 6 dB); the gain table alone 3.0 dB (5.7%), refitted 2.9 dB
    (5.2%). The reference level follows D-STAR frames n and n-1 (weights
    0.69 and 0.39): the transcoder's frames straddle ours, which puts a
    floor under every reference-based measure.
- Next: ablation clips on the new pairing (KF8FW, native D-STAR, 1579
  frames): B decode, C reference voicing, D reference pitch, E reference
  spectrum, F reference level, V smoothed voicing; listening decides
  which part carries the noise.

### D16. Single swaps do not remove it (2026-11-01)
- User on the D15 clips: no clear improvement from any one swap; C-F
  sound very similar. Heard now: "swells" on inflections/syllables and a
  lighter digital buzz, "part of the lingering tonal quality".
- So no single D-STAR parameter carries the artefact. Reverse test: the
  reference with one part taken from D-STAR (G pitch, H voicing, I
  spectrum, J level), plus the question whether A (the reference through
  the same offline synthesiser) is itself clean.

### D17. Which references are valid; the synthesiser itself (2026-11-01)
- User: A (the reference rendered offline) "is not clear", "a little
  digital sounding", with "odd" spectrum behaviour of its own.
- Renderer check: 30 s of kcw3 YSF decoded by the library (vocodec -d hr,
  the CodecAll path) and by the offline renderer (ysfharm -> synthparams):
  frame energies match (correlation 0.997 at lag 0); the renderings
  differ in noise phase and in voicing rounded to 500 Hz bands. Clips
  Y1/Y2 sent for a listening check.
- User: for native D-STAR talkers the YSF "reference" is the gateway's own
  vocoder output (DVSI decode, AMBE+2 re-encode); comparing to it means
  imitating the gateway, not the D-STAR decoder. Valid references by
  origin: DMR via BM3104 best (YSF and DMR share the AMBE+2 half-rate
  codec, so the YSF side is probably the station's own bits passed
  through; not yet verified), M17 via M17LNK fair (both one step from the
  same audio), native D-STAR not valid for listening comparisons. The
  KF8FW (native) clip set of D15/D16 is withdrawn; replaced by KB2WQV
  (BM3104, DMR origin): A, B, E, F and the reverse set G-J.
- The fits in D12-D14 were trained on all origins; D13 found the same
  held-out score training on non-native origins only (0.732 vs 0.731).
- Synthesiser lead: US 5,701,390 (DVSI, filed 1995-02-22, expired): voiced
  phases regenerated from the log2 magnitudes by an antisymmetric
  edge-detection kernel (length 19, constant 0.44, extrapolation 0.72
  above L, B0 = 0); phase-continuous single sinusoid only for harmonics
  l < 8 with pitch change under 10%, windowed overlap-add otherwise;
  formant enhancement at the receiver. Our synthesiser (src/synthesis.c)
  has its own fade-out/fade-in rule for unstable pitch, but its phases
  are accumulated per harmonic (harmonics stay phase-locked: a peaky,
  buzzy pulse train), with no regenerated phase, no l < 8 limit on the
  continuous tracks and no enhancement. Equations to be read from the patent PDF; the web
  text did not render them.

### D18. Reverse test on DMR-origin speech: pitch and spectrum (2026-11-01)
- KB2WQV (BM3104): the reference with one D-STAR part. User: H (D-STAR
  voicing) and J (D-STAR level) sound best; G (D-STAR pitch) and I
  (D-STAR spectrum) bring the artefacts back.
- Pitch decode checked on DMR+M17-origin voiced frames (38,203): median
  error 0 cents at every index range, IQR one step (26 cents), 2.6% off by
  more than a semitone. Frame-to-frame movement equal to the reference's
  (median 1.5%; > 10% in 2.8% vs 3.7% of frames). The pitch values are
  not wrong on average or jumpier.
- G and I both put one encoder's envelope on the other encoder's
  harmonics. Controls: the reference envelope through the decoder's
  64-point grid (K, 0.43 dB rms change) and a 32-point grid (M, 0.86 dB).

### D19. Pitch index 34 is D-STAR's "no pitch" frame (2026-11-01)
- User: G's syllable ends hold "a digital ring at the end where silence
  would be"; the main difference between G and H.
- Pitch index 34 (about 252 Hz) is 18.9% of all frames (the next
  commonest 3.6%); voicing index 0 in 99.7% of them, gain much lower
  (median index 15 vs 29). The reference has these frames as silence
  (29.5%), fully unvoiced (59.3%) or voiced at about 118 Hz (11.2%). It is
  the encoder's value for unvoiced and silent frames.
- The decoder plays them as noise (voiced bands in 0.05% of all frames);
  the envelope grid does not depend on pitch, so the jump to 252 Hz does
  not disturb the prediction.
- G's ring was made by the test, not the decoder: G put the reference's
  voicing on D-STAR's 252 Hz in these frames. G2 keeps the reference on
  "no pitch" frames.

### D20. Where the remaining artefacts are (2026-11-01)
- User: G2 removes the lingering ring/buzz; "the voices still ring a
  little bit with digitization artifacts" (as in A, the reference itself).
- D-STAR pitch, voicing (H) and level (J) decode well. Remaining:
  the D-STAR spectral envelope (I), and our synthesiser's own ring, which
  is in every AMBE mode (A, G2). Next: the US 5,701,390 synthesis
  (regenerated phase, continuous tracks only for l < 8 with pitch change
  under 10%, formant enhancement) on a scratch copy, judged on YSF, DMR,
  NXDN and D-STAR before/after.

### D21. Synthesiser fix for the ring
- Read US 5,701,390 Eq. (7)-(22) from the patent PDF (the web text drops
  the equations); formant enhancement is only described there, the method
  is in US 5,247,579 Eq. (3)-(6), also read from its PDF.
- Built both on a scratch copy; same frames through old and new
  synthesiser for the KB2WQV YSF reference (A) and its D-STAR decode, two
  YSF captures and NXDN. Levels within 1%; peak/rms of loud frames on A
  2.55 -> 3.34 (closer to natural speech, as the patent claims).
- User: new phase "noticeably less tingy on the end of syllables";
  adding enhancement "clearer and crisper". Applied to all modes
  (ROADMAP section 21).

### D22. Gain and voicing refit: not adopted (2026-11-01)
- Question: ds_gain and ds_vuv were fitted on the time-based pairing
  (D11); does a refit on build_seq.py's pairing help?
- Method: per index, median of (reference level - 1) for the gain and
  majority band decision for voicing (indices with at least 20 frames,
  gain kept monotonic); leave-one-talker-out over the 16 talkers with at
  least 300 frames (91k frames).
- Result (held out, current -> refit): level spread 3.14 -> 3.10 dB;
  frames off by more than 6 dB 5.1% -> 5.1%; bias -0.33 -> -0.10 dB;
  band agreement 0.884 -> 0.887.
- Decision: keep the current tables. The gain is within noise, and the
  refit lowers the quietest gain indices by up to 5.8 dB, which would
  change the hiss level in pauses with nothing to show for it.

### D23. Golay correction of c0 and c1 (2026-11-01)
- Question: what error correction do the 72-bit frames allow, and how
  often is it needed?
- Method: on all 211,449 captured frames (pair2h, pair30, kcw3, qso1,
  now1, xlx245z), Golay(23,12) decoding with generator 0xC75 of c0 and of
  descrambled c1 (D2); bit 67 tested as c0's overall parity, bit 69 as
  c1's (plain, scrambled, and with the 24th scrambler bit).
- Results:
  - Bit 67 is c0's even overall parity in every clean frame: c0 is
    Golay(24,12). Bit 69 matches c1's parity XOR the 24th scrambler bit
    in 99.9% only, so it is not used.
  - No frame has a 1- or 2-bit error. The only failing frames (215) are
    all 55 C8 7A 00 00 00 00 00 00 in the DSVT end-of-stream packet
    (sequence byte bit 6): the end filler, which reads as 3 + 3
    corrections. Reflector traffic arrives corrected; correction matters
    for raw RF sources.
- Implementation: 0xC75 is the bit-reverse of fec.c's 0xAE3, so the
  reversed word is corrected with the existing Golay(23,12) decoder and
  the error pattern reversed back. voc_dstar_unpack returns the number of
  corrected bits or -1 (4 errors in c0, from bit 67); voc_decode conceals
  above 5 corrected bits as for hr72, so the end filler is still concealed.
- Check: with 1-3 random errors injected into each of c0 and c1 of every
  clean captured frame, all 211,234 were corrected to the same 48 bits;
  4 errors in c0 detected in all. tests/test_fec.c repeats this on one
  captured frame.

### D24. Four times the data: no gain; tables kept (2026-11-02)
- Data: overnight receive-only KCW captures (refs/dstar/kcwn*.dsc,
  refs/ysf/kcwn*.ysc; both links dropped 01:30-02:48, YSF again at 02:14)
  added to tools/dstar/build_seq.py's list. Pairing: 384,072 paired frames
  (334,879 scored, 7,682 sequences; origins other 3705, native 2001, M17
  1120, DMR 856), against 86,939 scored frames for D14.
- Evidence: fit_env.py 0 lin 60 64 all (held-out talkers, as D12/D13):
  KB2WQV 0.803, KF8FW 0.808, W5GGW 0.701, K1NP 0.711, DG1SR 0.641, mean
  0.733 (D13: 0.731). rho 0.807 (was 0.804).
- Conclusion: the per-field additive envelope model is at its capacity;
  D13's "data is the limit" no longer holds. src/dstar_tables.c is not
  regenerated. User listening the same morning: XRF458 KCW audio "very
  nice and clear" with the D14 tables.

### D25. Joint field-pair tables on the larger data (2026-11-02)
- User on the D14 tables live (XRF458): ringing much less since D21, but
  still some buzziness. D18-D20 place it in the spectral envelope.
- fit_env.py 0 pair 60 64 all (the D12 joint tables, which lost on the
  smaller data) on the D24 pairing, held-out talkers: KB2WQV 0.821, KF8FW
  0.826, W5GGW 0.724, K1NP 0.728, DG1SR 0.670, mean 0.754 against 0.733
  for the additive tables; better for every talker.
- tools/dstar/gen_dstar_tables.py now writes the field groups itself
  (regenerating the D14 tables from their fit is byte-identical) and
  emits the four joint groups for a pair fit: 15 groups, up to 8 bits,
  752 rows (about 190 KB of floats, against 28 KB).
- Clips (scratch build, all tests pass): today's KCW net, never trained
  on, KE0DSV and G0PTR, 60 s each, current vs joint; levels within
  0.6 dB. Waiting on listening before src/dstar_tables.c changes.
- The net capture (refs/dstar/kcwnet1102.dsc, refs/ysf/kcwnet1102.ysc,
  08:09-09:39, 144 D-STAR / 205 YSF transmissions) is kept out of
  build_seq.py's list as held-out test material.
- Listening: B sounds "a little deeper in spectrum"; no clear change in
  buzz. Not adopted yet.

### D26. Spectrogram comparison against the same speech on YSF (2026-11-02)
- Same net, frame-aligned 100-frame chunks (pitch agreement >= 0.8)
  of KE0DSV (1500 frames) and G0PTR (700): R = YSF AMBE+2 decode,
  A = current tables, B = joint tables. Long-term spectrum over loud
  frames, dB relative to R:

  | band (Hz)  | KE0DSV A | KE0DSV B | G0PTR A | G0PTR B |
  |------------|---------:|---------:|--------:|--------:|
  | 100-500    |  -0.9    |  -0.9    |  +0.1   |  +0.7   |
  | 500-1000   |  -2.5    |  -2.0    |  -0.7   |  -0.1   |
  | 1000-2000  |  -2.3    |  -3.0    |  -4.1   |  -3.7   |
  | 2000-3000  |  -2.4    |  -1.3    |  -2.2   |  -1.3   |
  | 3000-3800  |  +0.1    |  -0.9    |  -0.4   |  -1.4   |

- Both table sets lack 2-4 dB in 0.5-3 kHz (the "flat" sound; B closes
  about half of it below 1 kHz and 2-3 kHz, so it sounds deeper). Above
  3 kHz B is a little darker than A.
- Buzz shows in the spectrograms, not the curves: A and B keep clean,
  regular harmonics up to 3.5 kHz where R is more noise-like. That
  points at the voiced/unvoiced band decision rather than the envelope
  tables (a visual reading, not yet measured).
- Tools: scratch triplet.py (alignment, clip export) and spec.py
  (spectrogram + band table). Clips and PNGs in
  ~/Downloads/dstar_clips/spectra_net.

- Finer low-band split, same clips (dB relative to R):

  | band (Hz) | 100-150 | 150-200 | 200-250 | 250-300 | 300-400 | 400-500 | 500-600 | 600-800 | 800-1000 |
  |-----------|--------:|--------:|--------:|--------:|--------:|--------:|--------:|--------:|---------:|
  | KE0DSV A  | +2.4 | +6.0 | +0.6 | +0.1 | -0.3 | -1.6 | -2.4 | -2.6 | -2.9 |
  | KE0DSV B  | +2.8 | +6.4 | +0.1 | +0.1 | +0.2 | -1.9 | -2.6 | -1.0 | -3.3 |
  | G0PTR A   | -1.4 | +6.2 | +4.5 | +1.1 | -0.8 | -1.2 | -0.7 | -0.7 | -1.1 |
  | G0PTR B   | -0.9 | +6.3 | +3.7 | +1.4 | +0.5 | -1.0 | -0.9 | +1.4 | -0.0 |

  Both table sets put about 6 dB too much at 150-200 Hz (up to 4.5 dB
  at 200-250 Hz for G0PTR) on these male voices, which is the "muddy"
  region; A and B do not differ there, so the excess comes from
  elsewhere (lowest harmonics or synthesis), not the tables. Any
  presence correction must not add energy around 150-300 Hz.

### D27. Where the extra bass comes from (2026-11-02)
- Per-harmonic comparison, D-STAR decoder parameters against the YSF
  decoder's on the same frames (each frame level-matched, so shape only):
  - Training set (262k voiced frames): within 1 dB of YSF from 50 Hz to
    3.4 kHz, so on average there is no fixed bass bias to remove; the
    within-frame spread is 10.9 dB against 11.5 dB (least-squares best
    scale 0.98, so simply sharpening the envelope is not supported).
  - KCW net talkers (held out), dB relative to YSF:

    | talker | f0 | <150 | 150-200 | 200-250 | 250-300 | 1000-1500 | 1500-2000 |
    |--------|---:|-----:|--------:|--------:|--------:|----------:|----------:|
    | KE0DSV | 118 | +1.9 | +2.9 | +0.5 | +0.7 | -0.6 | -0.9 |
    | W4IPD  | 131 | +3.2 | +4.0 | +1.3 | +1.2 | -1.0 | -0.9 |
    | YG3ACN | 120 | +1.1 | +1.8 | +0.6 | +1.0 | -0.1 | -0.3 |
    | G0PTR  | 139 | -1.1 | +3.2 | +0.8 | +0.5 | -1.5 | -0.4 |
    | KD9BUY | 175 | +1.6 | +3.3 | +1.3 | +0.5 | -0.7 | -2.6 |
    | WE8M   | 103 | -1.3 | +0.1 | -0.4 | +0.4 | +0.4 | -0.0 |

  - 150-200 Hz is 2-4 dB hot for five of six talkers (the D26 6 dB was
    before level matching). The excess is in the decoded parameters, not
    the synthesiser (both paths share it), and is talker dependent: the
    tables pull every talker toward the training-set average, which has
    more low end than these voices.
- Listening test of a fixed correction (applied to the B clips as an
  8 kHz peaking filter for now, ~/Downloads/dstar_clips/lowcut): -3 dB
  at 200 Hz (Q 1), and the same plus +2 dB at 1.5 kHz (Q 0.8). If it
  helps, the real version goes in the decoder as a per-harmonic gain
  (exact, no filter delay or phase).
- Tools: scratch dsharm.c / dsharm48.c (D-STAR parameter dump),
  harmcmp.py, harmall.py, bias.py, contrast.py, eqclip.py.

### D28. Top band (3.5-3.7 kHz) was always noise (2026-11-02)
- Report: XRF458 still has "a little bit of fuzzing".
- Per-band voicing, D-STAR decode against YSF on the same frames (KCW
  net, held out, 7 talkers): D-STAR never voiced 3.5-4 kHz; YSF voices
  it in 56% of voiced frames. Training set by voicing index: index 15
  (150k frames, the commonest voiced one) is voiced there 68% of the
  time, index 11 64%; ds_vuv had 0 in band 7 for every index, so every
  vowel had noise on its top harmonics.
- Change: ds_vuv[11][7] and ds_vuv[15][7] = 1 (majority decision, as
  D6 defines the table). gen_dstar_tables.py copies ds_vuv from the
  existing file, so regeneration keeps it.
- Result (net): band 7 disagreement 56% -> 22%; other bands unchanged.
  All tests pass (default and HR=1). Clips in
  ~/Downloads/dstar_clips/topband (R reference, A before, B after).
  Previous file: scratch dstar_tables.before_topband.c.

### D29. Voicing from this frame's and the previous frame's index (2026-11-02)
- Report after D28: "still a bit there in some syllables".
- Question: does anything besides the 4 voicing bits predict the YSF
  band decisions? Majority per cell, shrunk toward the single-index
  table (20 frames), leave-one-talker-out over the 23 talkers with at
  least 3000 voiced frames (356k frames), mean band agreement:
  vi alone 0.898; + gain 0.898; + pitch 0.899; + next frame's vi 0.899;
  + previous frame's vi 0.922; + previous two 0.923; + previous and
  next 0.923. Only the previous frame helps (a quarter fewer wrong
  band decisions), and it costs no latency.
- Change: ds_vuv_prev[prev vi][vi][band] (tools/dstar/fit_vuv_prev.py
  on build_seq.py's pairing; 50 of 256 cells differ from ds_vuv), used
  whenever the previous frame decoded; ds_vuv after a stream start or a
  concealed frame. voc_dstar_state gains prev_vuv.
  gen_dstar_tables.py copies the new table; regeneration is identical.
- Held-out KCW net (7 talkers), D-STAR voiced where YSF is unvoiced,
  D28 -> D29: 0-500 Hz 57 -> 49%, 500-1000 89 -> 35%, 1000-1500
  66 -> 33%, 1500-2000 39 -> 32%, 2000-2500 28 -> 13%; 2500-3500 about
  the same; 3.5-4 kHz 36 -> 26%. Unvoiced where YSF is voiced stays
  under 4% below 2.5 kHz.
- All tests pass (HR=1). Clips: ~/Downloads/dstar_clips/voicing_prev
  (R reference, A = D28, B = D29).

### D30. Encoder and transmit (2026-11-02)
- Bit 69 (group 11, slot 3), unexplained until now: over all 230,808
  frames of the KCW net capture it equals the parity of c1's 23
  descrambled bits XOR the 24th PN bit, in every frame. So c1, like c0,
  is a Golay (24,12) word; its parity bit is scrambled with the rest.
- voc_dstar_pack (48 voice bits -> 72 channel bits) is the inverse of
  voc_dstar_unpack; it rebuilds all 21,400 net frames bit for bit
  (test_fec checks one).
- voc_dstar_encode, against a copy of the decoder's own state:
  - pitch: the decoder's curve inverted; frames with nothing voiced get
    index 34, the "no pitch" value (D19);
  - voicing: the index (given the previous one, D29) whose band pattern
    disagrees with the fewest harmonics;
  - gain: the index whose level gives the target's mean log2 amplitude;
  - spectrum: coordinate descent over the 11 fields (3 passes) on the
    squared log2 error at the harmonics, through the decoder's envelope
    arithmetic (factored out of voc_dstar_decode_voice; decoding is
    bit-identical to before over the whole net capture).
- Round trip (speech -> D-STAR -> our decoder), against the AMBE+2
  half-rate round trip: bdl_arctic_a0001 LSD 6.49 vs 5.22 dB, level
  -1.8 vs -0.3 dB; awb_arctic_a0002 LSD 6.27 vs 5.24, level -1.2 vs 0.0.
  Untested: how a real D-STAR decoder hears our bits (our tables are
  estimates of DVSI's); that needs an on-air test.
- Transmit packets (CodecAll DStarLink), from the reflector's own
  packets in our captures: header "DSVT" 10 00 00 00 20 00 01 02,
  stream, 80, flags, RPT2 = reflector + module, RPT1 = our callsign +
  local module B, UR CQCQCQ, MY, suffix, CRC (JARL CRC-CCITT; the
  reflector itself sends 0000, and the 35 non-zero CRCs in our captures
  were made before the reflector rewrote RPT1/RPT2, so ours could not
  be checked against them); voice "DSVT" 20 ..., sequence 0-20 (0x40 on
  the last), slow data 55 2D 16 on frame 0 and 16 29 F5 otherwise; last
  frame 55 C8 7A 00.. with 25 1A C6, as the reflector sends it.

### D31. Encoder gain matched to a real encoder (2026-11-02)
- On-air test (D30): CodecAll D-STAR TX on XRF458 A, heard through
  KCW's M17 bridge on the user's iPhone: gets through, "just soft".
- Same speech both ways: the 7 net talkers' YSF audio encoded by
  voc_dstar_encode against the real D-STAR frames of that speech
  (21,093 frames, ours one frame later): our gain index is 4-5 below
  the real one from index 4 to 51, 1-3 at the top (pitch within 2 steps
  97%, spectral fields correlated 0.2-0.7).
- Change: ds_gain_enc[64] (tools/dstar/fit_gain_enc.py: median real
  index per our index, interpolated, monotonic; mean shift +4.0 steps,
  about 4 dB) maps the encoder's choice. gen_dstar_tables.py copies it.
- After: our gain minus real, median 0 (p10/p90 -3/+3, was -8/-1).
  Round trip through our decoder: level 0.0 / +0.5 dB (was -1.8 / -1.2).
  The net talkers are now calibration data for the gain map.

### D32. On-air: "muffled"; voicing chosen as a real encoder would (2026-11-02)
- Another KCW user: our D-STAR TX sounds muffled. A YSF capture of KCW
  during the test (scratch txtest/, our TX after the bridge's real
  D-STAR decode) shows harmonics only below about 1.2 kHz and noise
  above, where W4IPD (real radio) keeps harmonics to 1.5-2 kHz.
- Cause: the encoder chose the voicing index by matching our decoder's
  estimated band patterns. Same speech both ways (7 net talkers): real
  encoders send index 15 (fully voiced) 57.6% of the time, ours 33%;
  ours sent 11 (real 0.5%), 7 (0%), 9 (0.2%), 2, 3 for 32% of frames.
  A real decoder plays those as noise in the upper bands.
- Change: ds_vuv_enc[256] (tools/dstar/fit_vuv_enc.py on build_seq.py's
  pairing, 384k frames): for each 8-band voicing pattern (YSF decisions),
  the index real encoders send most often for it (17 patterns seen at
  least 20 times; the rest take the nearest, lower bands weighted more);
  the table matches the real index in 76% of frames. The encoder takes
  its analysis band decisions (majority per 500 Hz band) and looks up
  the index.
- After (net talkers): ours 15 61.5% / 0 20.5% / 12 7.7% / 8 5.2% / 14
  5.0%, against real 57.6 / 13.4 / 8.8 / 4.3 / 13.7; where real sends 15
  we send 15 81% of the time. No rarely used indices.
- Same session, CodecAll microphone path: YSF TX had a loud noise floor
  (noise about 10 dB below speech). MicAGC counted room noise within
  20 dB of speech as speech and raised its gain in pauses. It now tracks
  the noise floor and turns frames within 9 dB of it down by 18 dB (hold
  240 ms, opens at once).
- That first version made things worse on air (user: noise floor up to
  -20 dBFS). The capture starts with digital-silence frames (-90 dBFS);
  the floor tracker followed them down and then rose only 1 dB/s, so
  room noise counted as speech, held the gate open and pulled the AGC to
  full gain. My simulation had no leading silence and missed it. Fixed:
  the floor is the quietest frame of the last 2 s, frames below -85 dBFS
  ignored. Simulation with 200 ms of leading silence: pauses at -54 /
  -60 dBFS with noise 14 dB below speech (old AGC -36), -60 / -57 at
  20 dB (old -42); the first version was no better than the old AGC.
- User: AGC reactions should be "tempered with time", with at least
  250 ms of view. MicAGC now holds 13 frames (260 ms) of look-ahead:
  the gate opens when speech is anywhere in view (open before the word),
  closes 240 ms after the last, ramping over 80 ms; gain rises at most
  0.25 dB/frame and falls only as needed for the loudest frame in view,
  spread over the frames until it arrives; the first speech in view sets
  the starting gain while the gate is still closed. On PTT release the
  held 260 ms is flushed and sent. (KCW users key up and wait about a
  second before talking, so the extra latency falls in that pause, and
  that second gives the noise floor a clean reading.) Simulation, key-up
  then 1 s of room noise then two sentences: pauses -53 to -71 dBFS,
  speech -26 to -33 dBFS, first and second sentence within 2 dB of
  each other.
- User: noise lifted at the start of a transmission is the first thing
  listeners call out (fans, room); anything that looks like silence
  must not be amplified. Changes: with the gate closed the gain is at
  most 0 dB less 18 dB, and before the first speech the gain stays at
  0 dB (it had crept toward +20 dB during the key-up second). Opening
  the gate at the start of the 260 ms look-ahead still sent the last
  quarter-second of noise before every phrase at speech gain (18-31%
  of noise-only frames above 0 dB in simulation); it now opens 40 ms
  before speech (ramp 40 ms), holds 120 ms, closes over 80 ms. Speech or
  noise is decided as a frame goes out, against the floor including the
  look-ahead, so the first 260 ms are measured before anything is sent;
  AudioInput keeps each microphone's floor (UserDefaults, by device ID)
  and the next transmission caps its estimate at that + 6 dB for the
  first second. Simulation: noise 14 dB below speech, no noise-only
  frame above 0 dB (pauses -18 dB below the microphone); 25 dB below,
  3-5% of noise-only frames lifted, all at word edges (pre-open and
  hold); sentence levels within 2 dB.

### D33. Spectral fields chosen as a real encoder would (2026-11-02)
- Report after D32: "some missing articulation that is still creating
  reports of muffling".
- Two causes found:
  - CodecAll's noise gate judged speech on the full band only; with room
    noise mostly low, 24% of fricative frames (energy mostly above
    2 kHz) were gated by 18 dB in simulation. MicAGC now also counts a
    frame as speech when its high band (first difference) is 9 dB above
    that band's own floor: 2% gated.
  - Given the same spectrum (YSF parameters of the paired frames fed to
    voc_dstar_encode), our spectral field choices agreed with the real
    encoder's barely above always sending the commonest value: f7 0.13
    (commonest 0.14), f8 0.16 (0.13), f10 0.23 (0.23), f5 0.36 (0.36).
    Matching only our decoder leaves the real decoder with little usable
    spectral detail.
- Change: a field model (tools/dstar/fit_spec_enc.py -> src/
  dstar_enc_tables.c): inputs the frame's log2 spectrum on 32 points
  (mean removed), the previous frame's, the mean, the 8-band voicing and
  the previous frame's field values; one hidden layer of 256 (PyTorch
  as a generic optimiser); output the log probability of every value of
  every field. Trained on build_seq.py's pairing with 5 talkers held
  out. Held out, exact agreement with the real encoder, mean of the 11
  fields: linear 0.399, hidden 256 0.417 teacher-forced, 0.402 running
  on its own previous choices; current encoder 0.330.
- voc_dstar_encode starts from the model's choice, then coordinate
  descent on our decoder's squared log2 error less lambda x log
  probability. Held out, by lambda: 0 -> agreement 0.344, our-decoder
  shape error 2.81 dB; 0.3 -> 0.386 / 2.89; 1 -> 0.401 / 3.09; 3 ->
  0.405 / 3.38; model only -> 0.405 / 4.31. The real encoder's own bits
  through our decoder: 4.48 dB, so our decoder is only a guide. Default
  lambda 1.
- Audio path (net talkers' speech through our analysis): spectral field
  agreement 0.34 -> 0.40 (f7 0.14 -> 0.28, f8 0.15 -> 0.27, f10 0.20 ->
  0.29). Round trip through our decoder: LSD 5.41 / 5.58 dB (bdl, awb).
  All tests pass. The real test is on air.

## Open items
- Buzz: compare D-STAR per-band voicing against YSF's on paired frames
  (D26); the envelope tables are probably not the cause.
- Presence: 1-2 kHz is 2-4 dB short with both table sets (D26).
- Low end: 150-250 Hz is up to 6 dB hot on male voices with both
  table sets (D26); find where it comes from before any presence lift.
  Check female voices (600-800 Hz) too.
- More data of the same kind does not help (D24). Next gains need a
  richer envelope model (e.g. field interactions beyond D12's joint
  tables, or a better reference such as DMR-origin speech decoded from
  the same net on TGIF).

### D34. Microphone resampling: rolloff and aliasing (2026-11-03)
- Prompt: user, on buzz at inflections: "Nyquist theory is important".
- Receive side checked: synthesis.c drops any harmonic at or above
  pi, and L keeps the top harmonic near 0.925 x 4 kHz, so playback
  cannot alias.
- Transmit side measured (scratch src_test.swift: sine at 48 or
  44.1 kHz through AVAudioConverter to 8 kHz Int16, fed in 1024-frame
  taps like AudioInput), level change in dB:

  | input Hz    | 2500 | 3000 | 3500 | 3700 | 4500 | 5000 | 6000 |
  |-------------|-----:|-----:|-----:|-----:|-----:|-----:|-----:|
  | default     | -2.3 | -3.7 | -5.6 | -6.5 | -11  | -15  | -25  |
  | max quality | -0.2 | -1.3 | -4.8 | -7.4 | -27  | -52  | <-150|
  | mastering + max | 0.0 | 0.0 | 0.0 | 0.0 | <-150 | <-150 | <-150 |

  The default dulled 2.5-4 kHz (muffled reports) and folded 4-6 kHz
  room and sibilance energy back to 2-4 kHz as inharmonic noise, which
  the encoder sees as rough or partly voiced bands.
- Change (CodecAll AudioInput.swift): AVSampleRateConverterAlgorithm_
  Mastering at AVAudioQuality.max. Applies to every mode's TX.
- User: a voice's larynx harmonics run far above 4 kHz and must not
  fold back off pitch. Checked two ways (scratch sweep.swift,
  glottal.swift, same 1024-frame taps):
  - Sweep 20 Hz to the input Nyquist: above 4.3 kHz the mastering
    output is all zero samples (default algorithm at max: -21 dB at
    4.3 kHz in); below 3.7 kHz, everything but the tone is -62 dB
    (default: -35 dB).
  - Voice-like source, every harmonic of f0 to 24 kHz at 1/k,
    projected onto f0's harmonics below 4 kHz; the rest is off pitch:

    | f0 (Hz)        |  98 | 124 | 172 | 224 | 288 |
    |----------------|----:|----:|----:|----:|----:|
    | default        | -35 | -34 | -33 | -31 | -29 |
    | mastering+max  | -84 | -84 | -84 | -85 | -86 |

    -84 dB is the Int16 output's own floor, so the mastering converter
    adds nothing off pitch; the default added inharmonic tones about
    30 dB down, worse for higher (female) voices.

### D35. Breath between syllables, missing inflections (2026-11-03)
- User, listening to XRF458 during the evening net: "missing
  inflections", "some syllables are missing and muddied", "breath is in
  a lot of the between syllables for some louder stations".
- Not the network: tonight's capture lost 0.2% of frames; a playback
  model of AudioOutput (300 ms prebuffer) runs dry 1.9 times a minute.
- Breath is not rendered as buzz: in frames 30-60 dB under a talker's
  speech peak, D-STAR voices 1-9% of bands, YSF the same.
- Level (scratch breath.py, spread.py; held-out kcwnet1102 and
  kcwnet1103am, 13 talkers with 1000+ frames): D-STAR frame energy
  against YSF on the same frames.
  - Binned by YSF level: +2 dB at breath level, -3 dB at peaks; but
    binning on one side's level overstates this (regression to the mean).
  - Binned by D-STAR level, and in raw percentiles: the quietest 5% about
    1 dB louder and the loudest 5% about 2 dB softer; p5-p95 spread
    2.5-4 dB narrower for most talkers (KE0DSV 45.9 -> 42.0 dB).
  - Cause: ds_gain holds the mean YSF level per gain index (least
    squares), which always narrows the spread.
- Candidate fix (not adopted; scratch gainstretch.py): decode with
  g' = 0.33 + 1.08 (ds_gain[i] - 0.33) (log2). Per-talker percentile
  mismatch (p10..p95, rms) 0.92 -> 0.44 dB^2; frame level error also
  falls, 8.52 -> 8.26 dB. Decoder only: the encoder's gain search keeps
  ds_gain. Clips: ~/Downloads/dstar_clips/breath_gain (R = YSF, A =
  current, B = expanded; 8 talkers, including tonight's N0VVX and
  W5GGW's own transmission).
- Pitch (scratch, same data, 154k voiced frames): no lag (best match at
  the same frame, rms 0.41 semitones); the curve matches YSF within one
  step (0.26 semitones) from 70 to 220 Hz. Errors grow on fast glides
  (above 2 semitones per frame: 49% off by more than half a semitone)
  and D-STAR's frame-to-frame pitch change is 0.83 of YSF's, but our
  decoder maps each pitch index straight to f0, so that is in the
  transmitted indices, not the decoder. The 770 voiced-on-YSF frames
  at 252.7 Hz are index 34, the encoder's "no pitch" (D19), played as
  noise.

### D36. Reflector references differ; encoder tilt corrected (2026-11-12)

- Reflector transcoders are not ground truth. On QuadNet URF307 (capture
  refs/dstar/urf307a1107) our D-STAR decode is +8 to +10 dB at 100-175 Hz
  and +5 to +10 dB at 3-3.9 kHz against URF307's YSF, and that holds both
  for streams from D-STAR radios (slow data filled) and for streams URF307
  converted from other modes (slow data all zero). It is URF307's
  transcoder, not stream origin; on KCW (XLX458), which the tables were
  fitted to, the same comparison is within 1-2 dB. D-STAR field usage on
  URF307 matches KCW, so no unseen codewords are involved.
- Ground truth from our own transmissions: CodecAll's Record transmissions
  saves the encoder input; W5GGW keyed up four times on XRF458 A
  (refs/dstar/w5ggwtx1112, refs/ysf/w5ggwtx1112). Against the original:
  - our encoder + decoder: +4 to +6 dB at 175-325 Hz, -4 dB at 3.5 kHz,
    within 1 dB from 400 Hz to 3 kHz. The same offline (vocodec -m dstar
    on the WAVs) reproduces the on-air result exactly; -m model is flat
    (within 1 dB) and -m hr within 2 dB, so the tilt is D-STAR
    quantisation. On the ARCTIC corpus the tilt is +3 dB at 250-325 Hz
    and -2 to -6 dB above 1.5 kHz.
  - XLX458's YSF (DVSI D-STAR decode, AMBE+2 re-encode): -26 dB at
    100 Hz, -12 dB at 250 Hz, -18 dB at 3.5 kHz, roughly flat between:
    the transcoder band-limits to about 300-3300 Hz.
- On air the D-STAR was reported "bass heavy" and "noisy"; a MacBook
  built-in microphone 12-14 in away also hears the room (W5GGW's audio:
  7-9 dB more at 300-500 Hz, 12-15 dB less at 1.5-2 kHz than other KCW
  stations). CodecAll now high-passes the microphone at 200 Hz (4th
  order) and cuts 350 Hz by 5 dB before the AGC.
- Encoder fix (src/dstar.c enc_corr): the target spectrum, both for the
  field model and the coordinate descent, is pre-corrected by the
  opposite of the measured tilt, iterated (scratch corrit.py) on the
  corpus and the four transmissions. Corpus tilt +4.0 dB (250 Hz) /
  -2.6 dB (3.5 kHz) -> about +1.4 / -0.3; LSD 5.83 -> 5.58 dB, LTAS
  4.97 -> 3.99 dB, level error 1.03 -> 1.83 dB (less bass, less
  energy). The decoder is unchanged.

## D37. DPlus transmit needs trust registration (2026-11-13)

REF reflectors answered W5GGW's DPlus login with OKRO (receive only),
except REF069 (OKRW). The trust's public check
(regist.dstargateway.org/regcheck) reported "W5GGW is NOT registered for
D-STAR"; a registration from years earlier on a local gateway had not
survived. Registered again at regist.dstargateway.org, approved the same
day, with two terminals: initial ' ' (primary) and 'Z' (access point).
Straight after approval REF001 and REF030 still answered OKRO, also after
a DPlus auth (TCP auth.dstargateway.org:20001) from the same address; the
registration takes hours to reach the reflectors. CodecAll's DStarLink
now makes that auth step before each DPlus link, as DPlus gateways do.

## D38. Crackle in pauses from tonal room noise (2026-11-13)

W5GGW's echo through REF069 crackled between words. The recording (20 s,
MacBook microphone, fans in the room) had a -57 dBFS floor with tones at
340, 678 and 848 Hz, 8-19 dB over the surrounding noise. Encoded, 29% of
the pause frames were partly voiced at a 69-85 Hz pitch, and pause frames
switched between "no pitch" (index 34, L = 14) and low-pitch frames
(L = 43-53) 21 times a second: decoded, pulse trains that came and went.
The analysis noise gate (fit error against white noise) let the tones
through because they fit the harmonic model. Added a level gate in
analysis.c: a frame within 6 dB of the quietest frame of the last 2 s,
with that floor under -45 dBFS and a fit error over 0.1 (a clean tone or
held vowel fits better), is wholly unvoiced. On the recording: 2% of
pause frames partly voiced, 1.3 switches a second; speech frames with
voicing unchanged (69%). All tests pass (steady low-level sines keep
their level: they fit cleanly).

## D39. Exact references: P25 (IMBE) and EchoLink (GSM) copies (2026-11-26)

KCW carries every over on D-STAR, YSF, DMR (BM TG 313136), NXDN, P25 and
EchoLink (W0FH-L, on the XLX458 host). Two of those decoders are exact:
IMBE from TIA-102.BABA and GSM 06.10 (bit-exact against the ETSI
sequences), so their copies are references with no table uncertainty.
Captured receive-only 2026-11-26 (refs/*/kcw1126.*; EchoLink with
CodecAll's new "Record received", .rxc). Copies aligned by envelope
cross-correlation; long-term spectrum minus the reference in 1/3-octave
bands, level-matched over 400-2500 Hz (scratch kcw/extract.py, compare.py).
The user's caution applies: compare only against the original, or against
a copy no further from it than the one under test.

- EC0LINK (EchoLink origin, 76 s; reference GSM, the original). All three
  transcoded copies drop -11 dB at 250 Hz and -7 to -11 dB at 3150-3550 Hz:
  the gateway's band limit, as measured through the exact IMBE decoder.
  Against the IMBE copy (same transcoder output, exact decoder) our D-STAR
  decode is within 2 dB from 250 to 3150 Hz, but +7 dB at 3550 Hz; DMR
  (AMBE+2, patent tables) within 1 dB, +3 dB at 3550 Hz.
- KD9LDE (D-STAR origin, own gateway, 75 s; the D-STAR frames are his
  radio's encoder output; reference the IMBE copy, DVSI decode and IMBE
  re-encode). Our D-STAR decode is within 2.5 dB of it from 250 to 3550 Hz
  (+1.4 dB at 250 Hz, -2.5 dB at 630 Hz, +2.4 dB at 2500 Hz); no band
  limit appears on this path. The EchoLink copy is -3.5 dB below 400 Hz.
- So the D-STAR decoder tables do not add the bass that a "tinny" TX
  report would point to; the excess is above 3.3 kHz only. Next: ground
  truth for our encoder. When W5GGW transmits on D-STAR (or DMR) with
  "Record transmissions" on, the P25 copy is a DVSI decode of our frames,
  decoded exactly: encoder input against what real decoders make of it.

## D40. D-STAR and DMR decodes against the P25 copy, all day (2026-11-27)

The 2026-11-26 09:41-19:00 receive-only set (refs/*/kcw1126-0941.*) holds
555 D-STAR overs with matching P25 and DMR copies. Every over of 3 s or
more was decoded three ways and compared with the IMBE copy as in D39
(copies kept only when the envelopes correlate at r >= 0.8; scratch
kcw/batch.py). Median dB minus the IMBE copy, level-matched 400-2500 Hz:

| origin (RPT1) | ours | n | 250 | 315 | 400 | 630 | 1000 | 2500 | 3150 | 3550 |
|---|---|---|---|---|---|---|---|---|---|---|
| D-STAR | D-STAR | 296 | +2.7 | +2.3 | +1.0 | -1.8 | +1.4 | +0.9 | +2.1 | +2.9 |
| D-STAR | DMR | 293 | +0.6 | 0.0 | -0.4 | -1.8 | +1.6 | +0.8 | +1.0 | +1.5 |
| DMR (BM3104) | D-STAR | 43 | +2.6 | +2.3 | +0.9 | -2.6 | +1.9 | +1.6 | +2.6 | +2.8 |
| DMR (BM3104) | DMR | 42 | +0.4 | 0.0 | -0.6 | -2.0 | +2.4 | +1.3 | +1.8 | +2.4 |
| EchoLink | D-STAR | 8 | +3.3 | +2.0 | +0.6 | -1.4 | +1.4 | +0.9 | +1.9 | +3.6 |
| EchoLink | DMR | 9 | +0.4 | -0.1 | -0.4 | -1.8 | +1.6 | +0.4 | +0.6 | +2.9 |

- Neither decoder is short of bass: D-STAR is 2-3 dB above the reference
  at 250-315 Hz, DMR within 0.6 dB. This confirms D39 over many talkers.
  "Tinny" TX reports point at the transmit chain, not at receive tables.
- The interquartile spread is 1-2 dB in most bands. It is wider for D-STAR
  at 250 Hz (4.6 dB) and above 3 kHz (3-4 dB), where its error varies most
  from talker to talker.
- The -2 dB at 630 Hz / +1.5 dB at 1000 Hz ripple is the same for both
  decoders and every origin. It is common to our two decoders or to the
  reference path (transcoder IMBE encode, our IMBE synthesis), not to one
  table set.
- The EchoLink session recorded alongside got no UDP 5198 audio from 09:37
  until 02:45 on 11-27 (cause outside CodecAll). Its 47 min of GSM have no
  matching captures; none of the 10 daytime EC0LINK announcements recur in it.

## D41. First P25 transmissions from CodecAll (2026-11-28)

- TX framing (P25Engine.swift): one reflector record per IMBE frame, the
  layout and constant bytes of the received KCW records; LC and encryption
  sync carry RS(24,12,13) / RS(24,16,9) parity over GF(64), x^6+x+1, roots
  alpha^1.. (found by search against captured parity; the LDU2 constant
  AC B8 A4 9B DC 75 is the parity of clear algorithm 0x80, MI and key 0).
- Offline: 200 VCTK utterances through P25Engine TX -> records -> P25Engine
  RX -> IMBE decode are sample-identical to the plain IMBE loop; records
  match KCW's in length and every constant byte.
- On air (refs/p25/tx1128-2122.p25c, a separate receive-only client):
  10 overs from 3219103 to TG 31313, 8988 records, all in LDU order with
  correct parity; 12 single records lost (0.13%) between the station and
  the reflector (other stations: 0). Arrival p99 gap ~150 ms.
- KCW stations' gear computes the LC parity for talkgroup 9; the bridge
  rewrites the talkgroup to 31313 and leaves the parity, so nothing on KCW
  checks it. An over from the same ID through the bridge (21:48) carries
  that TG-9 parity and algorithm 0x00.
- Decoded level matches the other stations (median within 3 dB). Spectrum
  against the median station: +5..+9 dB at 0.8-1 kHz, -5..-12 dB at
  1.6-2.5 kHz in most overs, the same as the bridged over from another
  mode; the encode path is flat on studio speech, so this is the
  microphone chain. The AGC turned the input down twice while speech was
  -41..-48 dBFS (target -35..-25).

## D42. Voice EQ that learns the microphone (2026-11-29)

- Network voicing: 11 KCW P25 stations (decoded, 11-28/29; per-station
  median, 7 bands 250-3150 Hz) sit 4 dB under VCTK studio speech at
  250 Hz and 3 dB over at 2.5 kHz; their spread is 5-10 dB per band.
  All of them are also ~5 dB low at 1 kHz, which looks like a bridge or
  transcoder in common, not microphones, so the target leaves it out.
- VCTK speakers (19, 95 utterances) differ by only 2-3 dB per band, so a
  5-10 dB deviation is the microphone and room, not the voice.
- W5GGW's MacBook overs (11-27/29, after the 200 Hz high-pass and 350 Hz
  cut) are 2.1 dB RMS from studio-plus-on-air: +2.7 dB at 630 Hz, -3.9 dB
  at 2.5 kHz. That is the "extra bass" reported on P25.
- MicEQ.swift: seven peaking filters steered by target minus measured
  (measured before the EQ, so it cannot chase itself), +-8 dB, 1 dB per
  second at most, remembered per input device. The real code run over
  those overs as consecutive transmissions converges within the first over
  and holds within +-1 dB after; the output is 0.6 dB RMS from the target.
  VCTK through laptop, headset and proximity colourings: 3.5, 1.8 and
  4.2 dB before, 0.6, 0.5 and 0.8 dB after; the first 10 s of a new
  microphone is 2-3 dB, while it learns.

## D43. Java desktop app on P25 (2026-11-29)

- java/app: the CodecAll layout in Swing (org.wonderly.awt.Packer), on the
  JNI binding through the generic Vocoder / VoiceEncoder / VoiceDecoder
  interfaces (Vocals.NATIVE). P25Engine, its RS(24,12,13) / RS(24,16,9)
  encoder and P25Link are ports of the Swift.
- Offline: the RS encoder gives the LDU2 constant AC B8 A4 9B DC 75; the
  20:32 KCW session (.rxc, 7092 records) decodes to 7092 IMBE frames, none
  concealed, at -38 dBFS.
- On air, KCW reflector 31313: RX of other stations and TX from the app
  both worked (W5GGW). Our own ID from another radio was silent at first:
  it was ignored as in CodecAll. A P25 reflector never returns a client's
  own records, so "Play my own ID from other sources" is now on by default.

- All six networks ported (2026-11-29), each an engine + link pair as in
  CodecAll, checked offline against the captures through the links'
  receive paths (no live connection in the checks):
  YSF (refs/ysf) 668782/668782 voice frames and 6385/6385 header/terminator
  frames regenerated exactly; NXDN (refs/nxdn) 405887/405947 voice frames;
  DMR LC bursts 12/12 bit-exact and embedded LC 1049/1201 on
  tgif35888.hbc (as tools/dmr/dmr_tx.py), Rewind captures 731667 frames
  through BMTerminalLink; D-STAR kcw1126.dsc 31887 frames, TX header,
  sequence and slow data as captured; EchoLink W0FH-L 11-26 141148 GSM
  frames, 0 concealed, SDES/BYE byte-identical to the Swift.
- DMR and EchoLink passwords are typed per run and never saved.
