//
//  DSTAREngine.swift
//  CodecAll
//
//  D-STAR frame engine. Each 20 ms voice frame is DVSI's 72-bit AMBE
//  (2400 bps voice + FEC) frame, laid out (found from our captures; see
//  docs/ROADMAP.md section 19) as 12 groups of 6 bits, slot s of group g
//  at bit 6g+s:
//    s0  c0 data  (u0, 12 bits, group 0 first)   Golay(23,12), gen 0xC75
//    s1  c0 parity (+ bit 67)
//    s2  c1 data  (u1), XORed with a PN sequence seeded 16*u0
//    s3  c1 parity (+ bit 69)
//    s4  u2, s5  u3: unprotected
//  The 48 voice bits are u0 + u1 + u2 + u3. The vocals library's "dstar"
//  mode decodes them (pitch, gain, voicing and spectral tables estimated
//  from paired Kansas City Wide traffic; see src/dstar.c) and encodes them
//  by searching the same tables (docs/DSTAR.md D30).
//
//  TX: each radio frame is the 9-byte voice frame + 3 bytes of slow data,
//  info = the DSVT sequence byte (0-20, 0x40 on the last frame). Slow
//  data (as in our captures): 55 2D 16 sync on frame 0 of every 21, the
//  idle filler 16 29 F5 otherwise; the last frame is the end pattern
//  55 C8 7A 00.. with 25 1A C6.
//

import Foundation

final class DSTAREngine: FrameEngine {
	let vocoderMode = "dstar"
	private(set) var rejectedFrames = 0
	let note: String? = "D-STAR decoding is experimental: its codebooks are estimated from captured traffic."
	private var txSeq: UInt8 = 0

	static let lastFrame: UInt8 = 0x40
	private static let sync: [UInt8] = [0x55, 0x2D, 0x16]
	private static let idle: [UInt8] = [0x16, 0x29, 0xF5]
	private static let endVoice: [UInt8] = [0x55, 0xC8, 0x7A, 0, 0, 0, 0, 0, 0]
	private static let endData: [UInt8] = [0x25, 0x1A, 0xC6]

	var canTransmit: Bool { true }

	func beginTransmission(_ id: TxIdentity) -> [RadioFrame] {
		txSeq = 0
		return []
	}

	/// One 72-bit frame from the "dstar" encoder, already packed with FEC.
	func encode(_ vocoderFrame: [UInt8]) -> [RadioFrame] {
		let data = txSeq == 0 ? Self.sync : Self.idle
		let f = RadioFrame(bytes: packBits(vocoderFrame) + data, info: txSeq)
		txSeq = (txSeq + 1) % 21
		return [f]
	}

	func endTransmission() -> [RadioFrame] {
		let f = RadioFrame(bytes: Self.endVoice + Self.endData, info: txSeq | Self.lastFrame)
		txSeq = 0
		return [f]
	}

	func process(_ frame: [UInt8], info: UInt8) -> [[UInt8]] {
		guard frame.count == 9 else {
			rejectedFrames += 1
			return []
		}
		let b = unpackBits(frame[...])
		// c0: data slots then parity slots form a Golay(23,12) codeword. A
		// corrupted c0 is counted here; the decoder conceals the frame.
		let c0 = (0..<12).map { b[6 * $0] } + (0..<11).map { b[6 * $0 + 1] }
		if Self.golaySyndrome(c0) != 0 {
			rejectedFrames += 1
		}
		return [b]
	}

	/// Remainder of the 23-bit word (first bit = x^22) modulo 0xC75.
	static func golaySyndrome(_ w: [UInt8]) -> UInt32 {
		var v: UInt32 = 0
		for bit in w {
			v = v << 1 | UInt32(bit)
		}
		for i in stride(from: 22, through: 11, by: -1) where v >> UInt32(i) & 1 != 0 {
			v ^= 0xC75 << UInt32(i - 11)
		}
		return v
	}
}
