//
//  NXDNEngine.swift
//  CodecAll
//
//  NXDN frame engine for reflector traffic. Each 33-byte network frame
//  (80 ms) carries the LICH and four 49-bit AMBE+2 (EHR) voice frames,
//  unprotected, in the same bit order as YSF DN:
//    [LICH 7 + 1][SACCH 32][49][49][14 spare][49][49][14 spare]
//  Layout found by matching simultaneous YSF traffic on the Kansas City
//  Wide bridge (all 428 NXDN frames identical to the YSF ones). LICH per
//  NXDN TS 1-A v2.1, Table 5.2-1: RF channel type (2), functional channel
//  type (2), option/steal flag (2), direction (1).
//
//  TX: header and terminator frames carry VCALL / TX_REL in FACCH1 (both
//  halves); voice frames carry the first 72 bits of VCALL in a four-frame
//  SACCH superframe. CRCs from TS 1-A 4.5.2 (both preset to all ones);
//  tools/nxdn/nxdn_tx.py rebuilds every captured frame byte for byte.
//
import Foundation

extension NXDNSource: EngineProviding {
	func makeEngine() -> FrameEngine {
		NXDNEngine(source: UInt16(clamping: radioID),
				   talkgroup: UInt16(codecId.sourceId.trimmingCharacters(in: .whitespaces)) ?? 0)
	}
}

final class NXDNEngine: FrameEngine {
	let vocoderMode = "hr"
	private(set) var rejectedFrames = 0
	let note: String? = nil
	private let source: UInt16
	private let talkgroup: UInt16

	init(source: UInt16, talkgroup: UInt16) {
		self.source = source
		self.talkgroup = talkgroup
	}

	private static let offsets = [40, 89, 152, 201]

	/// info is the reflector's flags byte (0x04 header, 0x08 terminator).
	func process(_ frame: [UInt8], info: UInt8) -> [[UInt8]] {
		guard info & 0x0C == 0 else { return [] }
		guard frame.count == 33 else {
			rejectedFrames += 1
			return []
		}
		let lich = frame[0] >> 1
		let rfChannel = lich >> 5               // 0 RCCH (control): no voice
		let functional = (lich >> 3) & 3        // 1 UDCH (data): no voice
		guard rfChannel != 0, functional != 1 else { return [] }
		// Steal flag: 3 no steal, 2 second half is FACCH1, 1 first half is
		// FACCH1, 0 both halves FACCH1.
		let voice: [Int]
		switch (lich >> 1) & 3 {
		case 3: voice = [0, 1, 2, 3]
		case 2: voice = [0, 1]
		case 1: voice = [2, 3]
		default: voice = []
		}
		let bits = unpackBits(frame[...])
		return voice.map { k in
			let o = Self.offsets[k]
			return Array(bits[o..<o + 49])
		}
	}

	// MARK: TX

	/// RadioFrame.info is the reflector flags byte.
	var canTransmit: Bool { source != 0 && talkgroup != 0 }
	private var txPending: [[UInt8]] = []
	private var txFN = 0

	func beginTransmission(_ id: TxIdentity) -> [RadioFrame] {
		txPending = []
		txFN = 0
		return [RadioFrame(bytes: NXDNCodec.controlFrame(message: 0x01, source: source, talkgroup: talkgroup),
						   info: 0x05)]
	}

	func encode(_ vocoderFrame: [UInt8]) -> [RadioFrame] {
		txPending.append(vocoderFrame)
		guard txPending.count == 4 else { return [] }
		let f = NXDNCodec.voiceFrame(n: txFN, source: source, talkgroup: talkgroup, voice: txPending)
		txPending = []
		txFN += 1
		return [RadioFrame(bytes: f, info: 0x01)]
	}

	func endTransmission() -> [RadioFrame] {
		var out: [RadioFrame] = []
		while !txPending.isEmpty {
			out += encode(YSFCodec.silence49)
		}
		out.append(RadioFrame(bytes: NXDNCodec.controlFrame(message: 0x08, source: source, talkgroup: talkgroup),
							  info: 0x09 | RadioFrame.endOfTransmission))
		return out
	}
}

/// NXDN reflector frame building (NXDN TS 1-A v2.1), transmit direction.
/// Bits are one per element, first transmitted first.
enum NXDNCodec {
	static let ran: UInt32 = 1

	static func bitsOf(_ v: UInt32, _ n: Int) -> [UInt8] {
		(0..<n).map { UInt8((v >> UInt32(n - 1 - $0)) & 1) }
	}

	/// MSB-first CRC with all-ones preset.
	static func crc(_ data: [UInt8], poly: UInt32, bits n: Int) -> UInt32 {
		let mask: UInt32 = (1 << n) - 1
		var r = mask
		for d in data {
			let fb = (r >> UInt32(n - 1) & 1) ^ UInt32(d)
			r = (r << 1) & mask
			if fb != 0 { r ^= poly & mask }
		}
		return r
	}

	/// 4.5.3: 7 bits plus even parity over the 4 most significant.
	static func lich(rf: UInt32, functional: UInt32, option: UInt32) -> [UInt8] {
		let b = bitsOf(rf << 5 | functional << 3 | option << 1, 7)
		return b + [(b[0] ^ b[1] ^ b[2] ^ b[3])]
	}

	/// 4.5.2.1: structure, RAN, 18 data bits, CRC-6 X6+X5+X2+X+1.
	static func sacch(structure: UInt32, data: [UInt8]) -> [UInt8] {
		let d = bitsOf(structure, 2) + bitsOf(ran, 6) + data
		return d + bitsOf(crc(d, poly: 0x67, bits: 6), 6)
	}

	/// VCALL (0x01) or TX_REL (0x08): group call, no cipher (as captured).
	static func message(_ type: UInt8, source: UInt16, talkgroup: UInt16) -> [UInt8] {
		unpackBits([type, 0x00, 0x20, UInt8(source >> 8), UInt8(source & 0xFF),
					UInt8(talkgroup >> 8), UInt8(talkgroup & 0xFF), 0, 0, 0][...])
	}

	private static let spare = [UInt8](repeating: 0, count: 14)

	/// Header (VCALL) or terminator (TX_REL): FACCH1 in both halves, 4.5.2.2
	/// CRC-12 X12+X11+X3+X2+X+1, four tail bits, padded to 98.
	static func controlFrame(message type: UInt8, source: UInt16, talkgroup: UInt16) -> [UInt8] {
		let m = message(type, source: source, talkgroup: talkgroup)
		let f = m + bitsOf(crc(m, poly: 0x80F, bits: 12), 12) + [UInt8](repeating: 0, count: 6)
		let s = sacch(structure: 0, data: bitsOf(0x04000, 18))     // as captured
		return packBits(lich(rf: 2, functional: 0, option: 0) + s + f + spare + f + spare)
	}

	/// Voice frame n of the transmission: four 49-bit frames, SACCH part
	/// n % 4 of VCALL's first 72 bits.
	static func voiceFrame(n: Int, source: UInt16, talkgroup: UInt16, voice: [[UInt8]]) -> [UInt8] {
		let m = message(0x01, source: source, talkgroup: talkgroup)
		let part = n % 4
		let s = sacch(structure: UInt32(3 - part), data: Array(m[part * 18..<(part + 1) * 18]))
		return packBits(lich(rf: 2, functional: 2, option: 3) + s + voice[0] + voice[1] + spare
						+ voice[2] + voice[3] + spare)
	}
}
