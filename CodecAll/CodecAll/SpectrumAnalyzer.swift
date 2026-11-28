//
//  SpectrumAnalyzer.swift
//  CodecAll
//
//  Spectrum of the microphone audio as the encoder gets it (8 kHz, after
//  the filters), for display: 512-point Hann-windowed DFT every 256
//  samples (32 ms hop, 15.6 Hz bins, 0 Hz to the 4 kHz Nyquist), in dBFS
//  per bin (a full-scale sine reads 0).
//
//  - live: power average over about 3 hops (100 ms).
//  - speech: power average of speech hops only (hop level openDB over the
//    quietest hop of the last 2 s), about 1 s.
//  - noise: per-bin minimum of the live spectrum over the last 2 s
//    (minimum statistics; it reads a few dB under the true mean floor).
//  Nothing here changes the audio.
//

import Foundation

final class SpectrumAnalyzer {
	static let size = 512
	static let bins = size / 2
	static let hzPerBin = 8000.0 / Double(size)
	/// Speech: hops this far above the quietest recent hop.
	var openDB: Float = 9

	private(set) var live = [Float](repeating: -120, count: bins)
	private(set) var speech = [Float](repeating: -120, count: bins)
	private(set) var noise = [Float](repeating: -120, count: bins)
	/// Hops analysed, and the speech ones.
	private(set) var hops = 0
	private(set) var speechHops = 0

	private var livePow = [Float](repeating: 0, count: bins)
	private var speechPow = [Float](repeating: 0, count: bins)
	private var history: [[Float]] = []
	private var hopLevels: [Float] = []
	private var buffer: [Float] = []
	private let window: [Float]
	private let cosT: [Float]
	private let sinT: [Float]
	/// Hops in 2 s.
	private let historyHops = 62

	init() {
		let n = Self.size
		window = (0..<n).map { 0.5 - 0.5 * Float(cos(2 * Double.pi * Double($0) / Double(n))) }
		cosT = (0..<n).map { Float(cos(2 * Double.pi * Double($0) / Double(n))) }
		sinT = (0..<n).map { Float(sin(2 * Double.pi * Double($0) / Double(n))) }
	}

	func add(_ pcm: [Int16]) {
		buffer += pcm.map { Float($0) / 32768 }
		while buffer.count >= Self.size {
			analyse(Array(buffer[0..<Self.size]))
			buffer.removeFirst(Self.size / 2)
		}
	}

	private func analyse(_ x: [Float]) {
		let n = Self.size
		let w = zip(x, window).map(*)
		// Full scale sine through a Hann window: |X| = n / 4.
		let scale = 1 / Float(n * n / 16)
		var p = [Float](repeating: 0, count: Self.bins)
		var total: Float = 0
		for k in 0..<Self.bins {
			var re: Float = 0, im: Float = 0
			var idx = 0
			for i in 0..<n {
				re += w[i] * cosT[idx]
				im -= w[i] * sinT[idx]
				idx = (idx + k) & (n - 1)
			}
			p[k] = (re * re + im * im) * scale
			total += p[k]
		}
		hops += 1
		for k in 0..<Self.bins {
			livePow[k] += 0.33 * (p[k] - livePow[k])
			live[k] = 10 * log10(livePow[k] + 1e-14)
		}
		history.append(live)
		if history.count > historyHops {
			history.removeFirst()
		}
		for k in 0..<Self.bins {
			noise[k] = history.reduce(Float(0)) { min($0, $1[k]) }
		}
		let level = 10 * log10(total + 1e-14)
		hopLevels.append(level)
		if hopLevels.count > historyHops {
			hopLevels.removeFirst()
		}
		if level > (hopLevels.min() ?? level) + openDB {
			speechHops += 1
			let a: Float = speechHops == 1 ? 1 : 0.03
			for k in 0..<Self.bins {
				speechPow[k] += a * (p[k] - speechPow[k])
				speech[k] = 10 * log10(speechPow[k] + 1e-14)
			}
		}
	}

	/// Mean power level (dBFS) of a spectrum between two frequencies.
	static func band(_ s: [Float], _ lo: Double, _ hi: Double) -> Float {
		let a = Int(lo / hzPerBin), b = min(Int(hi / hzPerBin), bins - 1)
		guard b >= a else { return -120 }
		let sum = s[a...b].reduce(Float(0)) { $0 + pow(10, $1 / 10) }
		return 10 * log10(sum + 1e-14)
	}
}

/// A copy for the view.
struct SpectrumSnapshot {
	var live: [Float]
	var speech: [Float]
	var noise: [Float]
	var speechHops: Int
}
