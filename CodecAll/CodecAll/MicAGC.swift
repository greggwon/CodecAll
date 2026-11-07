//
//  MicAGC.swift
//  CodecAll
//
//  Automatic gain control for the microphone before the voice encoder.
//
//  - Look-ahead: frames are held for lookahead frames (260 ms) before they
//    go out, so every decision about a frame is made with that much of
//    what follows in view, and nothing reacts to a single 20 ms frame.
//  - Level: the RMS of each 20 ms frame in dBFS. Speech frames (within
//    gateDB of the running level) update a slow average (about 0.4 s
//    either way), for display.
//  - Gain: a limiter, not a leveller. The microphone goes out as it is
//    (0 dB) unless a frame in view would be louder than ceilingDBFS; then
//    the gain falls just enough, spread over the frames until that frame
//    arrives (the look-ahead), so a voice that comes in hard is held down
//    at once without a click. An over-driven microphone (up to 0 dBFS)
//    comes out no louder than -25 dBFS: speech should span -35 to -25. It comes back up at most riseDBPerFrame.
//    Quiet input is never boosted: raising a quiet microphone toward a
//    target (as this once did, up to 19 dB) lifted the room noise by the
//    same amount, between words and under them. Other stations, decoded
//    from YSF net captures (55 talkers), have their median speech at
//    -41 dBFS (half of them -45 to -36); at a -30 dBFS target the YSF22022
//    parrot reported "The level is a bit loud".
//  - Noise: the room's noise floor is the quietest frame of the last
//    noiseWindow frames (2 s), ignoring digital silence (the capture
//    starts with zero frames, which once pinned the floor at -90 dBFS so
//    room noise passed as speech at full gain). Speech or noise is decided
//    when a frame goes out, against the floor as it stands then, so the
//    first 260 ms are measured before anything is sent. The microphone's
//    floor from earlier transmissions (priorNoiseDBFS, kept by
//    AudioInput) caps the estimate at prior + 6 dB for the first second,
//    in case speech starts at once. Frames within openDB of the floor are
//    not speech for the average.
//  - Consonants: s, f, th, h are quiet overall and mostly above 2 kHz,
//    and room noise is mostly low, so a frame also counts as speech when
//    its high band (first difference, rising 6 dB/octave) is openDB above
//    that band's own floor. On full band alone a quarter of such frames
//    were gated, which listeners heard as missing articulation. Only
//    within consonantReach frames of voiced speech, before or after, as
//    consonants are in words: on its own the high band opened the gate on
//    bursts of room noise in pauses, which went out at the speech gain
//    between stretches of silence.
//  - Gate: opens preOpenFrames before speech (40 ms, known from the
//    look-ahead) over openRampFrames, stays open holdFrames after it and
//    closes over closeRampFrames; opening the whole look-ahead early lifted
//    the noise before every phrase.
//  - Advice: after a transmission, the speaker is told when the speech
//    was soft (under softDBFS), when the limiter turned it down (the
//    input level is high; while transmitting, isLimiting shows it too),
//    and when the background noise was strong (floor within noisySNRDB
//    of the speech, or above noisyDBFS: the input gain is too high for
//    the room, and the limiter only holds peaks down, it does not quench
//    noise).
//  - Silence is never amplified: the gain is never above 0 dB, and with
//    the gate closed it is gateDepthDB below that, so pauses and the
//    second after keying up always go out quieter than the microphone
//    heard them (listeners hear any lifted room noise at once, as fans or
//    hum).
//

import Foundation

struct MicAGC {
	/// Loudest frame RMS let through; louder frames are turned down to it.
	var ceilingDBFS: Double = -25
	/// Gain with nothing to limit: the microphone as it is.
	var maxGainDB: Double = 0
	/// Per-frame fraction by which the average follows speech frames.
	var smoothing: Double = 0.05
	/// Frames more than this far below the average count as pauses.
	var gateDB: Double = 20
	/// Frames this far above the noise floor count as speech.
	var openDB: Double = 9
	/// Attenuation of pauses (frames near the noise floor).
	var gateDepthDB: Double = 18
	/// Frames the gate stays open after the last speech frame (20 ms each).
	var holdFrames = 6
	/// Frames before speech at which the gate starts to open.
	var preOpenFrames = 2
	/// Frames over which the gate opens, and closes.
	var openRampFrames = 2
	var closeRampFrames = 4
	/// Speech below this is reported as soft (most stations: -45 to -36).
	var softDBFS: Double = -40
	/// The limiter counts as acting when it is this far below maxGainDB.
	var limitingDB: Double = 1
	/// Noise floor within this of the speech, or above noisyDBFS, is
	/// reported as strong background noise.
	var noisySNRDB: Double = 20
	var noisyDBFS: Double = -55
	/// Voiced frames needed to judge (0.5 s).
	var adviceFrames = 25
	/// This microphone's noise floor from earlier transmissions, if known.
	var priorNoiseDBFS: Double?
	/// Frames (20 ms each) over which the noise floor is the minimum.
	var noiseWindow = 100
	/// Frames quieter than this are digital silence, not room noise.
	var silenceDBFS: Double = -85
	/// Frames held before output (13 x 20 ms = 260 ms of view).
	let lookahead = 13
	/// Fastest gain increase, dB per frame (12.5 dB/s).
	var riseDBPerFrame: Double = 0.25
	/// A consonant (high band only) counts as speech within this many
	/// frames of voiced speech (200 ms).
	var consonantReach = 10

	/// Average speech level and the gain now applied, for display.
	private(set) var levelDBFS: Double = -90
	private(set) var gainDB: Double = 0
	/// Noise floor estimate, dBFS (input, before gain).
	private(set) var noiseDBFS: Double = -60
	private var started = false
	private var hold = 0
	private var recent: [Double] = []
	private var recentHigh: [Double] = []
	private var noiseHighDBFS: Double = -60
	private var agcGainDB: Double = 0
	/// 0 = gate open, 1 = closed.
	private var closed: Double = 1
	/// Frames since a voiced frame went out.
	private var sinceVoiced = Int.max / 2
	/// Counts for this transmission (logged by AudioInput).
	private(set) var stats = Stats()
	struct Stats {
		var frames = 0, open = 0, consonant = 0, voiced = 0
		var openGainDB = 0.0
		/// Voiced frames the limiter turned down, and its deepest cut.
		var limited = 0
		var deepestCutDB = 0.0
	}

	/// The limiter is turning the microphone down now.
	var isLimiting: Bool { agcGainDB < maxGainDB - limitingDB }
	/// Frames waiting to go out, with their full and high-band levels.
	private var queue: [(frame: [Int16], level: Double, high: Double)] = []

	/// Takes one frame; returns the frame lookahead frames earlier, scaled
	/// (nil while the look-ahead fills).
	mutating func process(_ frame: [Int16]) -> [Int16]? {
		guard !frame.isEmpty else { return nil }
		var sum = 0.0, sumHigh = 0.0, prev = Double(frame[0])
		for s in frame {
			let v = Double(s)
			sum += v * v
			sumHigh += (v - prev) * (v - prev)
			prev = v
		}
		let n = Double(frame.count)
		let level = 20 * log10(max((sum / n).squareRoot(), 1e-3) / 32768)
		let high = 20 * log10(max((sumHigh / n).squareRoot(), 1e-3) / 32768)

		// Noise floor: the quietest real frame of the last noiseWindow.
		if level > silenceDBFS {
			recent.append(level)
			if recent.count > noiseWindow {
				recent.removeFirst()
			}
			noiseDBFS = recent.min() ?? level
			if let prior = priorNoiseDBFS, recent.count < 50 {
				noiseDBFS = min(noiseDBFS, prior + 6)
			}
			recentHigh.append(high)
			if recentHigh.count > noiseWindow {
				recentHigh.removeFirst()
			}
			noiseHighDBFS = recentHigh.min() ?? high
		}
		queue.append((frame, level, high))
		return queue.count > lookahead ? next() : nil
	}

	/// The frames still held, scaled; call when capture stops.
	mutating func flush() -> [[Int16]] {
		var out: [[Int16]] = []
		while !queue.isEmpty {
			out.append(next())
		}
		return out
	}

	/// Noise floor of the high band, dBFS (input), for the log.
	var noiseHighFloorDBFS: Double { noiseHighDBFS }

	/// The floor measured in this transmission, once there is a second
	/// of it to go on (for AudioInput to keep).
	var measuredNoiseDBFS: Double? {
		recent.count >= 50 ? recent.min() : nil
	}

	/// What to tell the speaker about this transmission, if anything.
	var advice: String? {
		guard stats.voiced >= adviceFrames else { return nil }
		var notes: [String] = []
		if levelDBFS < softDBFS {
			notes.append(String(format: "Audio below %.0f dBFS (%.0f): raise the microphone input level or move closer (aim for -35 to -25).",
								softDBFS, levelDBFS))
		}
		if stats.limited > 0 {
			notes.append(String(format: "AGC turned the audio down by up to %.0f dB (%.0f%% of speech): lower the microphone input level.",
								stats.deepestCutDB, 100.0 * Double(stats.limited) / Double(stats.voiced)))
		}
		if noiseDBFS > levelDBFS - noisySNRDB || noiseDBFS > noisyDBFS {
			notes.append(String(format: "A lot of background noise (%.0f dB under the speech): move closer to the microphone%@.",
								levelDBFS - noiseDBFS, levelDBFS < softDBFS ? "" : " and lower its input level"))
		}
		return notes.isEmpty ? nil : notes.joined(separator: "\n")
	}

	/// Voiced speech: the full band clear of its floor.
	private func isVoiced(_ level: Double) -> Bool {
		level > silenceDBFS && level > noiseDBFS + openDB
	}

	/// A consonant: the high band clear of its own floor.
	private func isConsonant(_ level: Double, _ high: Double) -> Bool {
		level > silenceDBFS && high > noiseHighDBFS + openDB
	}

	/// Voiced speech within consonantReach frames ahead (in the look-ahead).
	private func voicedAhead(from i: Int) -> Bool {
		queue.dropFirst(i).prefix(consonantReach).contains { isVoiced($0.level) }
	}

	/// Scales and removes the oldest held frame, with the rest in view.
	private mutating func next() -> [Int16] {
		var (frame, level, high) = queue.removeFirst()
		// The speech average follows voiced (full-band) speech only; quiet
		// consonants would drag it down.
		let voiced = isVoiced(level)
		let consonant = !voiced && isConsonant(level, high)
			&& (sinceVoiced < consonantReach || voicedAhead(from: 0))
		let above = voiced || consonant
		sinceVoiced = voiced ? 0 : sinceVoiced + 1

		if !started {
			// The displayed level starts from the first frame in view that
			// is more than room noise.
			if let first = ([(frame, level, high)] + queue).first(where: { $0.level > -70 && $0.level > noiseDBFS + openDB }) {
				levelDBFS = first.level
				started = true
			}
		} else if level > levelDBFS - gateDB && voiced {
			levelDBFS += smoothing * (level - levelDBFS)
		}

		// Gain: back toward maxGainDB slowly; falling as fast as needed to
		// keep the loudest frame now in view under the ceiling, spread over
		// the frames until it arrives.
		var limit = ceilingDBFS - level
		for (i, q) in queue.enumerated() {
			let cap = ceilingDBFS - q.level
			if cap < agcGainDB {
				limit = min(limit, agcGainDB + (cap - agcGainDB) / Double(i + 2))
			}
		}
		agcGainDB = min(min(maxGainDB, agcGainDB + riseDBPerFrame), limit)

		// Gate: open from preOpenFrames before speech until holdFrames after.
		if above || queue.prefix(preOpenFrames).contains(where: { isVoiced($0.level) }) {
			hold = holdFrames
		} else if hold > 0 {
			hold -= 1
		}
		closed = hold > 0 ? max(closed - 1 / Double(openRampFrames), 0)
			: min(closed + 1 / Double(closeRampFrames), 1)

		// Open: the limiter's gain. Closed: that less the depth.
		let shut = agcGainDB - gateDepthDB
		let target = agcGainDB + closed * (shut - agcGainDB)

		// Ramp linearly from the previous gain across the frame (the first
		// frame has no previous gain: a hot microphone's first 20 ms must
		// not go out at 0 dB).
		let g0 = pow(10, (stats.frames == 0 ? target : gainDB) / 20), g1 = pow(10, target / 20)
		let n = Double(frame.count)
		for i in frame.indices {
			let g = g0 + (g1 - g0) * Double(i + 1) / n
			frame[i] = Int16(max(-32768, min(32767, (Double(frame[i]) * g).rounded())))
		}
		gainDB = target
		stats.frames += 1
		stats.voiced += voiced ? 1 : 0
		if voiced && isLimiting {
			stats.limited += 1
			stats.deepestCutDB = max(stats.deepestCutDB, maxGainDB - agcGainDB)
		}
		stats.consonant += consonant ? 1 : 0
		if closed < 0.5 {
			stats.open += 1
			stats.openGainDB += target
		}
		return frame
	}
}
