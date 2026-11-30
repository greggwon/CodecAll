//
//  MicEQ.swift
//  CodecAll
//
//  Voice EQ that learns each microphone, so the voice on the air sounds
//  about the same whatever microphone is plugged in. A laptop's built-in
//  microphone a foot away is heavy at 300-600 Hz and dull at 1.5-2.5 kHz,
//  a headset is thin, a close dynamic microphone booms (proximity
//  effect); a fixed EQ suits only one of them.
//
//  - Measure: the long-term spectrum of speech (256-point Hann DFT per
//    256 samples, 32 ms; hops over the room's noise floor + speechDB) in
//    seven bands centred 250, 400, 630, 1000, 1600, 2500 and 3150 Hz,
//    edges at the geometric midpoints (198-3550 Hz), as power averaged
//    over the hops, in dB relative to the mean of the bands. It is
//    measured before the EQ, so the EQ never chases itself.
//  - Target: VCTK studio speech at 8 kHz (95 utterances, 19 speakers;
//    speakers differ by only 2-3 dB per band, utterance to utterance,
//    against the 5-10 dB microphones make) with the on-air voicing the
//    network has: KCW P25 stations (11, decoded, 2026-11-28/29) have
//    their median 4 dB under studio at 250 Hz and 3 dB over at 2.5 kHz.
//  - Correct: seven peaking filters (Q 1.4) whose summed response at the
//    centres gives target minus measured, mean removed (level is
//    MicAGC's job), at most maxDB either way. Scaled by how much speech
//    has been heard (full at fullHops, 10 s), moved at most stepDB per
//    band each updateHops speech hops (1 s), so nothing jumps.
//  - Remember: the measured spectrum is kept per microphone between
//    transmissions (by AudioInput), weighted as up to memoryHops (30 s)
//    of speech, so the next transmission starts corrected.
//  Simulated on VCTK through laptop, headset and proximity colourings,
//  the bands end 0.4-0.8 dB RMS from the target (1.7-4.1 dB before).
//  On W5GGW's MacBook overs of 11-27/29 (with the 200 Hz high-pass and
//  350 Hz cut) it cuts 630 Hz 3 dB and lifts 2.5 kHz 4 dB.
//

import Foundation

struct MicEQ {
	static let centres: [Double] = [250, 400, 630, 1000, 1600, 2500, 3150]
	/// Studio speech, dB relative to the mean of the bands.
	static let studio: [Double] = [6.2, 6.9, 5.0, 1.0, -2.6, -6.5, -9.3]
	/// On-air voicing over studio.
	static let onAir: [Double] = [-4, 0, 0, 0, 0, 3, 0]
	static let q = 1.4
	var maxDB = 8.0
	var stepDB = 1.0
	/// Speech: hop level this far over the noise floor.
	var speechDB = 12.0
	var fullHops = 310
	var updateHops = 31
	var memoryHops = 940
	/// The room's noise floor, dBFS (from MicAGC), for the speech test.
	var noiseDBFS = -60.0

	/// The microphone's spectrum from earlier transmissions and how many
	/// speech hops it was measured over.
	var prior: (bands: [Double], hops: Int)?
	/// Filter gains now, dB.
	private(set) var gains = [Double](repeating: 0, count: centres.count)
	/// Speech hops measured this transmission.
	private(set) var hops = 0

	private var power = [Double](repeating: 0, count: centres.count)
	private var filters: [Biquad]
	private var buffer: [Float] = []
	private var sinceUpdate = 0
	private static let size = 256
	private static let window: [Float] = (0..<size).map { 0.5 - 0.5 * Float(cos(2 * Double.pi * Double($0) / Double(size))) }
	private static let cosT: [Float] = (0..<size).map { Float(cos(2 * Double.pi * Double($0) / Double(size))) }
	private static let sinT: [Float] = (0..<size).map { Float(sin(2 * Double.pi * Double($0) / Double(size))) }
	/// DFT bins of each band.
	private static let bandBins: [Range<Int>] = {
		let c = centres, hz = 8000.0 / Double(size)
		let edges = [c[0] / pow(2, 1.0 / 3)] + zip(c, c.dropFirst()).map { ($0 * $1).squareRoot() } + [3550]
		return (0..<c.count).map { Int((edges[$0] / hz).rounded(.up))..<Int((edges[$0 + 1] / hz).rounded(.up)) }
	}()

	init() {
		filters = Self.centres.map { Biquad.peaking(f0: $0, gainDB: 0, q: Self.q, fs: 8000) }
	}

	/// Starts a transmission: filters set from the prior measurement.
	mutating func begin() {
		hops = 0
		sinceUpdate = 0
		power = power.map { _ in 0 }
		buffer = []
		if let want = wanted() {
			set(Self.solve(want))
		}
	}

	/// One sample in, equalised sample out.
	mutating func process(_ x: Float) -> Float {
		buffer.append(x)
		if buffer.count == Self.size {
			analyse()
			buffer.removeAll(keepingCapacity: true)
		}
		var y = x
		for i in filters.indices {
			y = filters[i].process(y)
		}
		return y
	}

	/// The spectrum heard so far, prior included, relative dB.
	var measured: [Double]? {
		let n = Self.centres.count
		var now: [Double]?
		if hops > 0 {
			let db = power.map { 10 * log10(max($0, 1e-20)) }
			let mean = db.reduce(0, +) / Double(n)
			now = db.map { $0 - mean }
		}
		guard let p = prior, p.hops > 0 else { return now }
		guard let now else { return p.bands }
		let wp = Double(min(p.hops, memoryHops)), wn = Double(hops)
		return (0..<n).map { (p.bands[$0] * wp + now[$0] * wn) / (wp + wn) }
	}

	/// What to keep for this microphone.
	var memory: (bands: [Double], hops: Int)? {
		guard let m = measured else { return nil }
		return (m, min((prior?.hops ?? 0) + hops, memoryHops))
	}

	private mutating func analyse() {
		let n = Self.size
		var total: Float = 0
		for s in buffer {
			total += s * s
		}
		let level = 10 * log10(Double(total) / Double(n) + 1e-20)
		guard level > noiseDBFS + speechDB else { return }
		let w = zip(buffer, Self.window).map(*)
		for (b, bins) in Self.bandBins.enumerated() {
			var sum = 0.0
			for k in bins {
				var re: Float = 0, im: Float = 0
				var idx = 0
				for i in 0..<n {
					re += w[i] * Self.cosT[idx]
					im -= w[i] * Self.sinT[idx]
					idx = (idx + k) & (n - 1)
				}
				sum += Double(re * re + im * im)
			}
			power[b] += sum
		}
		hops += 1
		sinceUpdate += 1
		if sinceUpdate >= updateHops, let want = wanted() {
			sinceUpdate = 0
			let to = Self.solve(want)
			set(zip(gains, to).map { $0 + max(-stepDB, min(stepDB, $1 - $0)) })
		}
	}

	/// Summed filter response wanted at the centres, or nil before any
	/// speech has been measured.
	private func wanted() -> [Double]? {
		guard let m = measured else { return nil }
		let heard = Double(min((prior?.hops ?? 0) + hops, memoryHops))
		let scale = min(1, heard / Double(fullHops))
		let target = zip(Self.studio, Self.onAir).map(+)
		let diff = zip(target, m).map(-)
		let mean = diff.reduce(0, +) / Double(diff.count)
		return diff.map { max(-maxDB, min(maxDB, $0 - mean)) * scale }
	}

	/// Filter gains whose summed response at the centres is want: the
	/// bands overlap, so correct by the residual a few times.
	private static func solve(_ want: [Double]) -> [Double] {
		var g = want
		for _ in 0..<10 {
			let filters = zip(centres, g).map { Biquad.peaking(f0: $0, gainDB: $1, q: q, fs: 8000) }
			for (k, f) in centres.enumerated() {
				let got = filters.reduce(0) { $0 + $1.gainDB(at: f, fs: 8000) }
				g[k] = max(-12, min(12, g[k] + want[k] - got))
			}
		}
		return g
	}

	private mutating func set(_ g: [Double]) {
		gains = g
		for i in filters.indices {
			filters[i].retune(to: Biquad.peaking(f0: Self.centres[i], gainDB: g[i], q: Self.q, fs: 8000))
		}
	}
}
