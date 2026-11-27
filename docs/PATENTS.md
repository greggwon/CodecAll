# Patent notes

**Not legal advice.** A patent attorney must review this before anything
ships commercially.

"Clean room" protects against *copyright* claims (we copy nobody's code). It
does **not** protect against *patents*: a vocoder that is bit-compatible with
AMBE+2 necessarily practises whatever claims cover that bitstream, however it
was written. "Patent clean" therefore means: every patent the implementation
practises has expired in the target market, or is licensed, or is designed
around (only possible for non-normative parts such as the encoder's analysis
and the decoder's synthesis details — never for the quantiser / bit format
that interop requires).

Full texts are fetched with `tools/fetch_patents.sh` (Google Patents pages,
converted to text). Dates below were read from those pages on 2026-10-29;
Google marks legal status as "an assumption, not a legal conclusion".

## DVSI patents named in DVSI's own product licensing notice

The USB-3000 manual lists US 5,630,011; 5,649,050; 5,701,390; 5,715,365;
5,754,974; 8,315,860; 8,359,197 as covering the AMBE+2 product line.

| Patent | Title | Priority | Status / expiry (US) | What it teaches us |
|--------|-------|----------|----------------------|--------------------|
| 5,715,365 | Estimation of excitation parameters | 1994-04-04 | Expired 2015 | Pitch / voicing estimation |
| 5,826,222 | Estimation of excitation parameters | 1995-01-12 | Expired 2015 | Pitch / voicing estimation |
| 5,701,390 | Synthesis of MBE-based coded speech using regenerated phase information | 1995-02-22 | Expired 2015 | Phase regeneration in the decoder |
| 5,754,974 | Spectral magnitude representation for MBE speech coders | 1995-02-22 | Expired 2015 | Magnitude sampling / compensation |
| 6,199,037 | Joint quantization of subframe voicing metrics and fundamental frequencies | 1997-12-04 | Expired 2017 | Candidate source for the AMBE (D-STAR-era) parameter quantiser |
| 8,315,860 | Interoperable vocoder | 2002-11-13 | Expired 2022 (fee related) | Full-rate/half-rate interoperability, tone frames |
| 8,595,002 | Half-rate vocoder (continuation) | 2003-04-01 | Expired 2023 (fee related) | |
| **8,359,197** | **Half-rate vocoder** | **2003-04-01** | **Active — adjusted expiry 2028-05-20** (granted 2013, patent-term adjustment) | **The AMBE+2 half-rate 2450 bps format** |
| 5,630,011 | Quantization of harmonic amplitudes representing speech | 1990-12-05 | Expired 2014 | Magnitude quantisation (IMBE-era) |
| 5,649,050 | Maintaining data rate integrity despite mismatched rates | 1993-03-15 | Expired | |
| 5,247,579 | Methods for speech transmission (not on the USB-3000 list; cited by 5,701,390) | 1990-12-05 | Expired | Formant enhancement in the decoder |

### US 8,359,197 is the key document

Its description contains what a bit-exact AMBE+2 half-rate (DMR, YSF, NXDN,
P25 Phase 2, dPMR) implementation needs:
- Table 1: 49-bit allocation — 7 bit pitch, 5 bit voicing, 5 bit gain,
  16 bit PRBA, 16 bit HOC (5+4+4+3)
- Table 2 voicing codebook, Table 3 differential gain codebook
- Appendix A: PRBA codebooks (9-bit × 3, 7-bit × 4)
- Appendix B: HOC codebooks (5/4/4/3-bit, 4-dimensional)
- Table 4 block lengths for L = 9..56, Table 5 bit allocations,
  Table 6 voice-frame bit ordering, Table 7 + Appendix C tone frames
- Pitch quantiser as a closed-form log formula

Independent claims: 1 (encoder: quantise pitch/voicing/gain, form first
parameter codeword, apply FEC), 42 (decoder of same), 60 (decoder with tone
frame detection), 72 (decoder with frame-size-dependent codebook index).
Dependent claims cover Golay coding and a scrambling sequence generated from a
modulation key computed from the first codeword.

**Consequence:** the 3600 bps (with FEC) AMBE+2 format used on DMR/YSF/NXDN
practises claims 1 and 42 in the US until **2028-05-20**. The EP counterpart
(EP 1465158 / divisional EP 1748425) is reported by third parties to have
lapsed in 2024 — verify on the EPO register per country. Third-party notes
also report no Chinese filing and refusal in Japan (unverified).

Practical options for the US before 2028-05-20:
- Ship the AMBE+2 half-rate module as a separately compiled, disabled-by-default
  component, enabled only where the patent is expired or the user is licensed.
- Non-commercial / research use (still infringement in principle in the US —
  attorney question).
- Buy a DVSI license.

The FEC/scrambling *details* (Golay generator use, modulation vector) are not
spelled out in the description, only claimed. A published source is still
needed (TIA-102.BABA-A half-rate annex is the candidate).

## Newer DVSI patents to design around

These are recent and cover *encoder-side* techniques; our encoder must not
copy them. They do not affect the bitstream.

| Patent / application | Title | Notes |
|----------------------|-------|-------|
| US 12,451,151 (priority 2022-04-08, granted 2025-10-21, adj. expiry ~2042-06-14) | Tone frame detector for digital speech | Claim 1: *decoder* compares a received frame's bits with multiple candidate tone-data sets, picks the closest, declares a tone frame if its error measures meet thresholds. Our decoder instead checks the fixed 0x3F header and majority-votes the repeated tone index — keep it that way. |
| US 11,990,144 | Reducing perceived effects of non-voice data in digital speech | Don't implement data-in-voice concealment along these lines. |

Search DVSI's full portfolio (assignee "Digital Voice Systems") every release.

## D-STAR (AMBE 2400 + 1200 FEC)

Third-party sources (Bruce Perens, KB9MWR) state the D-STAR-era AMBE patents
expired by ~2017; US 6,199,037 (expired 2017) is one of them. Whether the
patents contain the complete D-STAR quantiser tables is still **open** — if
not, there is no clean public source for bit-exact D-STAR and that mode may
have to wait or be dropped.

## IMBE full-rate (P25 Phase 1, YSF VW)

The MBE/IMBE patents are expired. The format is fully specified in
TIA-102.BABA (a purchasable standard, not reverse engineering).

Implemented 2026-11-16 (src/imbe.c) from the user's TIA member copies of
TIA-102.BABA (2003) and the half-rate annex TIA-102.BABA-1 (2009), kept in
refs/tia/ and out of the repository as their notice requires ("not to be
shared or posted to a web server accessible to others"). The standard's
own IPR notice (page iii) says DVSI claimed rights in IMBE and offered
licences; those claims rest on the MBE/IMBE patents listed above, all
expired. src/imbe_tables.c holds the numeric tables of Annexes E-H and J,
generated from the PDF by tools/imbe/gen_imbe_tables.py.

## GSM 06.10 full rate (EchoLink)

RPE-LTP was standardised by ETSI in 1990 (GSM 06.10); any patents on it
filed in the 1980s have long expired. src/gsm610.c is written from the
published standard (ETSI EN 300 961), the same way IMBE is from
TIA-102.BABA.

## Codec 2 (M17)

Developed to be patent-free; LGPL-2.1. Re-implementing from the published
algorithm description carries little patent risk. Prior-art note: D. Rowe's
1997 thesis on sinusoidal coding predates the 2003 half-rate filing.

## Sources

- Google Patents pages for each patent above (fetched by `tools/fetch_patents.sh`)
- DVSI USB-3000 manual, patent notice: https://trbonet.com/faq/images/2002/USB-3000_Manual.pdf
- KB9MWR, "Improving Open AMBE for D-Star": https://www.qsl.net/kb9mwr/projects/dv/codec/ambe.html
- Wikipedia, Multi-Band Excitation: https://en.wikipedia.org/wiki/Multi-Band_Excitation
