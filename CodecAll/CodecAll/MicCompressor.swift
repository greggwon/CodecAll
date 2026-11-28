//
//  MicCompressor.swift
//  CodecAll
//
//  Compressor after the preamp (MicAGC's input level), as on a sound
//  board: the threshold sits headroomDB over the loud level of the
//  speaker's normal speech, found at the sound check, so normal speech
//  passes untouched and only bursts beyond it are pulled in. No make-up
//  gain (the fader stays at unity) and nothing is ever raised.
//
//  Detector: mean square with 10 ms attack and 150 ms release, so its
//  level reads like the 20 ms frame RMS MicAGC measures; 3:1 over a 6 dB
//  soft knee.
//

import Foundation

struct MicCompressor {
	/// Where compression starts (centre of the knee), dBFS RMS.
	var thresholdDBFS: Double = -17
	/// Over the threshold, every ratio dB in gives 1 dB out.
	var ratio: Double = 3
	var kneeDB: Double = 6
	/// Threshold above the loud level of normal speech.
	static let headroomDB: Double = 3
	private let attack = 1 - exp(-1 / (0.010 * 8000))
	private let release = 1 - exp(-1 / (0.150 * 8000))
	/// Mean-square envelope (full scale = 1).
	private var env = 0.0
	/// Deepest gain reduction in the last frame, dB (positive).
	private(set) var reductionDB = 0.0
	/// Counts for this transmission (logged by AudioInput).
	private(set) var stats = Stats()
	struct Stats {
		var frames = 0
		/// Frames reduced by 1 dB or more, and the deepest reduction.
		var compressed = 0
		var deepestDB = 0.0
	}

	mutating func process(_ frame: inout [Int16]) {
		var deepest = 0.0
		for i in frame.indices {
			let x = Double(frame[i]) / 32768
			let p = x * x
			env += (p > env ? attack : release) * (p - env)
			let over = 10 * log10(env + 1e-12) - thresholdDBFS
			var gr = 0.0
			if over >= kneeDB / 2 {
				gr = (1 - 1 / ratio) * over
			} else if over > -kneeDB / 2 {
				let k = over + kneeDB / 2
				gr = (1 - 1 / ratio) * k * k / (2 * kneeDB)
			}
			if gr > 0 {
				frame[i] = Int16(max(-32768, min(32767, (Double(frame[i]) * pow(10, -gr / 20)).rounded())))
				deepest = max(deepest, gr)
			}
		}
		reductionDB = deepest
		stats.frames += 1
		if deepest >= 1 {
			stats.compressed += 1
		}
		stats.deepestDB = max(stats.deepestDB, deepest)
	}
}
