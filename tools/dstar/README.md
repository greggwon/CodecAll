# D-STAR table estimation (provenance for src/dstar_tables.c)

The D-STAR AMBE spectral, gain and voicing tables are estimated from our own
receive-only captures of Kansas City Wide, which the XLX458 reflector
transcodes between D-STAR (XRF458 A, tools/dstar_cap.c) and YSF
(YSF32453, tools/ysf_cap.c). For each D-STAR frame the time-aligned YSF
frame is decoded with our AMBE+2 decoder; the D-STAR bit fields are fitted
to those parameters. No DVSI tables or reverse-engineered vocoder code are
used. See docs/DSTAR.md for the step-by-step record.

Scripts (working copies, paths inside point at the session scratch area):

- ysfcheck.py  YSF frame decode (Yaesu spec 1.01) used to extract 49-bit frames
- ysfharm.c    dumps per-harmonic AMBE+2 parameters of YSF frames
- pairlib.py   D-STAR 72 -> 48 bit unpacking, pairing helpers
- build3.py    builds the paired D-STAR/YSF dataset
- prba.py      AMBE+2-style PRBA/HOC residuals of the paired frames
- dsdec2.py    the reference (Python) decoder and table fitting; the table
               export in the session wrote src/dstar_tables.c from it

Spectral envelope tables (2026-11-01, replacing the PRBA/HOC tables):

- build_seq.py frame-exact pairing by DSVT sequence number and pitch
               alignment per 100-frame chunk (the earlier time-based pairing
               was off by up to several frames, since D-STAR packets arrive
               in bursts)
- fit_env.py   fits ds_env (per-field rows on a 64-point grid), ds_env_rho
               and ds_env_scale through time. Held-out talkers: 0.73 of the
               reference envelope variance explained. All paired frames
               (mostly in-sample for both): 0.79 / 4.0 dB rms shape error,
               against 0.64 / 5.2 dB for the PRBA/HOC tables
- gen_dstar_tables.py  writes src/dstar_tables.c from final_g64.npz,
               carrying the field, gain and voicing tables over
