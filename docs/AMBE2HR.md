# Half-rate 49-bit frame (AMBE+2-compatible target)

Built only with `make HR=1` (`-DVOC_ENABLE_AMBE2_HR`). US 8,359,197 is in
force in the US until about 2028-05-20 — see PATENTS.md.

## Taken directly from US 8,359,197 B2

Extracted by `tools/gen_hr_tables.py` (validated row-by-row) into
`src/ambe2hr_tables.c`:

| Item | Patent location |
|------|-----------------|
| Bit allocation 7/5/5/9/7/5/4/4/3 | Table 1, Table 5 (32-bit row) |
| Pitch quantiser | Equation [1] |
| Voicing codebook, 8 bands × 500 Hz | Table 2 |
| Differential gain codebook, G(0) and ΔG | Table 3, Equations [4], [5] |
| Block lengths for L = 9..56 | Table 4 |
| PRBA vector formation | Equation [6] |
| PRBA13 (512×3), PRBA47 (128×4) codebooks | Appendix A |
| HOC0..3 codebooks (32/16/16/8 × 4) | Appendix B |
| Voice frame bit order | Table 6 |
| Tone frame layout, tone amplitude formula | Table 7, tone Equation |
| Single tone rule, 36 DTMF/Knox/call-progress entries | Appendix C |
| Prediction scale ρ = 0.65 | text ("typical") |

Text-extraction repairs (both caught by the generator's index checks):
PRBA13 row 189 printed as "i89"; split cells such as "−0.03 1499".

## Our interpretation (marked `INTERP` in src/ambe2hr.c)

These are not fully specified in the patent text; each is the most natural
reading and must be confirmed against a reference bitstream.

1. **Pitch decode**: centre of the Equation [1] cell,
   f0 = 2^-((b + 0.5 + 195.626) / 45.368).
2. **Harmonic count**: L = ⌊0.9254·⌊1/(2 f0) + 0.25⌋⌋ (P25 full-rate rule);
   gives exactly Table 4's range 9..56 at the Equation [1] limits.
3. **Voicing band of harmonic l**: Equation [2] is garbled in the text;
   read as band k when k − 0.25 < 16·l·f0 ≤ k + 0.75.
4. **DCT normalisation**: forward C(k) = (1/J)Σ x(n)cos(πk(n+½)/J), inverse
   x(n) = C(0) + 2Σ_{k≥1} C(k)cos(…), for both block and 8-point PRBA DCTs.
5. **Prediction**: previous zero-mean log2 magnitudes linearly
   interpolated at l·ω0/ω0(−1), edge values held, × ρ, mean removed.
   Reconstructed shape is forced zero-mean.
6. **Magnitude scale**: bitstream magnitude = sinusoid peak amplitude in
   16-bit units / 2 (`HR_MAG_SCALE`), i.e. the positive-frequency DFT
   amplitude. Two independent hints agree: the tone amplitude field reaches
   index 127 exactly at full scale (A = 16384 = 32767/2), and the gain
   codebook fits our corpus best at scale 2–4 (below).

### Codebook-fit study (2026-10-30)

Trained codebooks reveal the statistics they were trained on, so each
reading can be tested by how well our corpus vectors fit them
(`-DHR_STATS`, 4678 frames of CMU ARCTIC):

| Check | Result | Conclusion |
|-------|--------|------------|
| RMS of input vectors / RMS of codebook, PRBA13 dims | 1.12, 1.01, 0.97 | DCT normalisation + Equation [6] right (an orthonormal DCT would be off by ~2.8×) |
| same, PRBA47 dims | 1.00, 1.07, 1.07, 1.28 | as above |
| same, HOC0–3 | 0.75–1.73, rising with dimension | consistent; higher HOC dims carry more energy in our analysis than in theirs |
| PRBA13 SNR vs ρ | 14.8 dB (0.4), **15.8 dB (0.65)**, 14.5 dB (0.9) | ρ = 0.65 confirmed |
| gain quantisation RMS vs magnitude scale | 0.124 (1), **0.099 (2)**, 0.096 (4), 0.116 (8), 0.137 (16) | scale 2 adopted (agrees with tone-amplitude full scale) |
| voicing indices used | only lowest index of each duplicate group | matches the patent's "initial encoder" rule |

Not testable this way: the voicing-band mapping (item 3) and the pitch
decode point (item 1). They need a reference bitstream.

## Encoder choices (ours; do not affect the bitstream)

- Magnitudes resampled from the analysis grid onto the quantised-pitch grid.
- Voicing: energy-weighted fit of per-band voiced-energy fraction to Table 2.
- Gain chosen after the spectral indices to match frame energy on the
  quantised shape (keeps pure tones and speech at the right level).
- Single tones: from the MBE parameters, one harmonic ≥ 99.5% of energy →
  single-tone frame, snapped to the 31.25 Hz grid.
- Dual tones: `src/tonedet.c`, Goertzel bank over the 21 DTMF/Knox/call-
  progress frequencies, 40 ms Hann window; two strongest ≥ 90% of energy and
  within 10 dB → Appendix C index. All 16 DTMF digits pass end to end.
- Decoder tone-frame recognition is a fixed 0x3F header check plus a
  per-bit majority vote over the four tone-index copies. Do **not** replace
  it with "compare against candidate tone sets and threshold the error":
  that is claim 1 of US 12,451,151 (in force to ~2042).

## Reduced-rate frames, concealment, channel frame

- **42–48 bit frames** (`voc_hr_encode_n/decode_n`): Table 5 rows; dropped
  LSBs read as zero and the encoder searches only the matching codebook
  subset. INTERP: the reduced frame is Table 6 order with the dropped LSB
  positions removed. Tone frames stay 49 bits.
- **Concealment** (`voc_hr_conceal`, ours): invalid frame or failed FEC ->
  repeat last good parameters, −3 dB per frame, mute after 3.
- **72-bit channel frame** (`voc_hr_fec_encode/decode`). From the claims
  (7–15, 47–62): c0 = Golay(24,12) over voice bits 0–11 (4 pitch, 4 voicing,
  4 gain MSBs); c1 = Golay(23,12) over voice bits 12–23, XORed with a
  scrambling sequence computed from c0's data ("modulation key");
  voice bits 24–48 unprotected: 24 + 23 + 25 = 72.
  **Solved 2026-11-02** (the claims leave generator, sequence and order
  open); how it was found:
  1. Structure: 13,983 72-bit frames from a receive-only TGIF capture
     (TG 35888, refs/dmr/tgif35888.hbc; three frames per DMR burst at bits
     0-71, 72-107 + 156-191, 192-263) satisfy exactly 12 linear relations,
     all on positions 0,1,4,5,...,20,21 and 24,28,...,68: an extended
     Golay(24,12) word spread with stride 4. The rest is not linear
     (scrambled c1) or unprotected.
  2. Same format as NXDN EHR: both 72-bit test vectors of NXDN TS 1-A
     7.2.1 (tone, silence; given with their 49-bit data) satisfy all 12.
  3. c0: with generator 0xC75 (as D-STAR) the codewords of the vectors'
     u0 match the frames' bits; 0xAE3 does not. Frame bits 0,4,...,68 are
     codeword bits 0-17 in order and bits 1,5,...,21 are 18-23, i.e. the
     stream c0 c1 u2 u3 written down 4 columns of 18 and sent by rows: bit
     s at 4 (s mod 18) + s / 18.
  4. With that order, u2 and u3 equal the vectors' bits 24-48 exactly, and
     c1 XOR the sequence p(0) = 16 u0, p(n) = 173 p(n-1) + 13849 mod 65536,
     bit = p >= 32768 (TIA-102.BABA's IMBE modulation, as on D-STAR c1) is
     the 0xC75 Golay(23,12) word of u1, in both vectors.
  5. Check on traffic: all 13,983 TGIF frames give valid c0 (with parity)
     and c1; the decoded speech has consecutive voiced frames within 15%
     in pitch in 3,191 of 3,194, as on YSF. tests/test_hr.c encodes and
     decodes both NXDN vectors bit-exactly.
- Speech vs random channel BER (`BER=x MODE=hr72 make speech`, frame repeat
  when > 5 corrections or c0 uncorrectable):

  | BER | LSD dB | LTAS dB | level dB |
  |-----|--------|---------|----------|
  | 0   | 4.21 | 1.73 | 0.30 |
  | 1%  | 4.27 | 1.86 | 0.31 |
  | 3%  | 4.39 | 1.97 | 0.34 |
  | 5%  | 4.67 | 2.47 | 0.62 |

## Not yet done

- Interop validation against a reference bitstream (see ROADMAP).
- 100–150 Hz pure tones have no tone index and go through the voice path
  (they pass, via the energy-matched gain).
