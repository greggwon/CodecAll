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
import Foundation

extension NXDNSource: EngineProviding {
	func makeEngine() -> FrameEngine { NXDNEngine() }
}

final class NXDNEngine: FrameEngine {
	let vocoderMode = "hr"
	private(set) var rejectedFrames = 0
	let note: String? = nil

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
}
