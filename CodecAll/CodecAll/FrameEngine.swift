//
//  FrameEngine.swift
//  CodecAll
//
//  A frame engine turns one codec's radio frames (as delivered by a Link)
//  into vocoder frames for VoiceDecoder. Each Source subclass supplies its
//  own engine through EngineProviding, in that engine's file.
//

import Foundation

/// Who is transmitting.
struct TxIdentity {
	let callsign: String
	/// Network ID (DMR/NXDN radio ID); 0 if the codec has none.
	let id: UInt32
}

/// One radio frame for a Link to send; info carries transport-specific
/// flags.
struct RadioFrame {
	let bytes: [UInt8]
	let info: UInt8

	/// info bit for the last frame of a transmission.
	static let endOfTransmission: UInt8 = 0x01
}

protocol FrameEngine: AnyObject {
	/// vocals decoder mode for the frames this engine produces ("hr", "hr72").
	var vocoderMode: String { get }

	/// Radio frames the engine could not use (failed checks, unsupported
	/// sub-mode), for the activity display.
	var rejectedFrames: Int { get }

	/// Shown under Audio when voice cannot (yet) be played faithfully.
	var note: String? { get }

	/// One radio frame in; zero or more vocoder frames out, one bit per
	/// element in transmission order.
	func process(_ frame: [UInt8], info: UInt8) -> [[UInt8]]

	// TX: the reverse direction.

	var canTransmit: Bool { get }

	/// Frames to send when PTT is pressed (e.g. a header).
	func beginTransmission(_ id: TxIdentity) -> [RadioFrame]

	/// One vocoder frame in; zero or more radio frames out (an engine
	/// collects as many vocoder frames as its radio frame holds).
	func encode(_ vocoderFrame: [UInt8]) -> [RadioFrame]

	/// Frames to send when PTT is released (the rest, a terminator).
	func endTransmission() -> [RadioFrame]
}

/// Receive-only engines need not implement TX.
extension FrameEngine {
	var canTransmit: Bool { false }
	func beginTransmission(_ id: TxIdentity) -> [RadioFrame] { [] }
	func encode(_ vocoderFrame: [UInt8]) -> [RadioFrame] { [] }
	func endTransmission() -> [RadioFrame] { [] }
}

protocol EngineProviding {
	func makeEngine() -> FrameEngine
}

/// Shared helper: bytes to bits, most significant bit first.
func unpackBits(_ bytes: ArraySlice<UInt8>) -> [UInt8] {
	var bits = [UInt8]()
	bits.reserveCapacity(bytes.count * 8)
	for b in bytes {
		for i in 0..<8 {
			bits.append((b >> (7 - UInt8(i))) & 1)
		}
	}
	return bits
}

/// Shared helper: bits (most significant first) to bytes.
func packBits(_ bits: [UInt8]) -> [UInt8] {
	var out = [UInt8](repeating: 0, count: bits.count / 8)
	for (i, b) in bits.enumerated() where b != 0 {
		out[i >> 3] |= 0x80 >> UInt8(i & 7)
	}
	return out
}
