//
//  DMREngine.swift
//  CodecAll
//
//  DMR frame engine: a 33-byte voice burst (264 bits = 108 voice + 48
//  sync/embedded signalling + 108 voice, ETSI TS 102 361-1) carries three
//  72-bit AMBE+2 channel frames, decoded by the vocals "hr72" mode.
//

import Foundation

extension DMRSource: EngineProviding {
	func makeEngine() -> FrameEngine { DMREngine() }
}

final class DMREngine: FrameEngine {
	let vocoderMode = "hr72"
	private(set) var rejectedFrames = 0
	let note: String? = "Experimental: the 72-bit frame's scrambler and bit order are not yet verified, so audio may be garbled."

	/// info is the DMRD flags byte: bits 5-4 frame type (0 voice, 1 voice
	/// sync, 2 data sync).
	func process(_ frame: [UInt8], info: UInt8) -> [[UInt8]] {
		let frameType = (info >> 4) & 3
		guard frameType <= 1 else { return [] }
		guard frame.count == 33 else {
			rejectedFrames += 1
			return []
		}
		let bits = unpackBits(frame[...])
		return [
			Array(bits[0..<72]),
			Array(bits[72..<108]) + Array(bits[156..<192]),
			Array(bits[192..<264]),
		]
	}
}
