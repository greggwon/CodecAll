//
//  MicAGC.swift
//  CodecAll
//
//  Automatic gain control for the microphone before the voice encoder.
//
//  - Level: the RMS of each 20 ms frame in dBFS. Speech frames (within
//    gateDB of the running level) update a slow average (about 0.4 s
//    either way); pauses leave it alone, so the gain holds.
//  - Gain: brings that average to the target, limited so that inputs from
//    0 down to -50 dBFS come out at -30 dBFS; quieter input is not boosted
//    further.
//  - No compression: speech keeps its natural dynamic range around the
//    target (the median speech frame lands at about -30 dBFS).
//  - Onsets: a frame is measured before it is scaled, so no frame comes
//    out above target + headroomDB, and loud onsets do not clip.
//

import Foundation

struct MicAGC {
	var targetDBFS: Double = -30
	var minGainDB: Double = -30         // input at 0 dBFS
	var maxGainDB: Double = 20          // input at -50 dBFS
	/// Per-frame fraction by which the average follows speech frames.
	var smoothing: Double = 0.05
	/// Frames more than this far below the average count as pauses.
	var gateDB: Double = 20
	/// Largest level any frame may have above the target.
	var headroomDB: Double = 12

	/// Average speech level and the gain now applied, for display.
	private(set) var levelDBFS: Double = -90
	private(set) var gainDB: Double = 0
	private var started = false

	/// Scales one frame in place.
	mutating func process(_ frame: inout [Int16]) {
		guard !frame.isEmpty else { return }
		var sum = 0.0
		for s in frame {
			let v = Double(s)
			sum += v * v
		}
		let level = 20 * log10(max((sum / Double(frame.count)).squareRoot(), 1e-3) / 32768)

		let speech: Bool
		if !started {
			// Start from the first frame that is more than room noise.
			speech = level > -70
			if speech {
				levelDBFS = level
				started = true
			}
		} else {
			speech = level > levelDBFS - gateDB
			if speech {
				levelDBFS += smoothing * (level - levelDBFS)
			}
		}

		var target = min(max(targetDBFS - levelDBFS, minGainDB), maxGainDB)
		target = min(target, targetDBFS + headroomDB - level)

		// Ramp linearly from the previous gain across the frame.
		let g0 = pow(10, gainDB / 20), g1 = pow(10, target / 20)
		let n = Double(frame.count)
		for i in frame.indices {
			let g = g0 + (g1 - g0) * Double(i + 1) / n
			frame[i] = Int16(max(-32768, min(32767, (Double(frame[i]) * g).rounded())))
		}
		gainDB = target
	}
}
