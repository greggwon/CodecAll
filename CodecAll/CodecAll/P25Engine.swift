//
//  P25Engine.swift
//  CodecAll
//
//  P25 Phase 1 frame engine for reflector traffic. Each voice record
//  (P25Link, info = record type) carries one IMBE voice frame: the 88
//  information bits u0..u7 (TIA-102.BABA), FEC already removed, in 11
//  bytes at a fixed offset per record type. Offsets found from KCW
//  reflector 31313 traffic, which decodes to clear speech.
//
import Foundation

final class P25Engine: FrameEngine {
	let vocoderMode = "imbe"
	private(set) var rejectedFrames = 0
	let note: String? = nil

	/// Offset of the IMBE frame in each record type (LDU1, LDU2).
	private static func offset(_ type: UInt8) -> Int? {
		switch type {
		case 0x62, 0x6B: return 10
		case 0x63, 0x6C: return 1
		case 0x64...0x69, 0x6D...0x72: return 5
		case 0x6A, 0x73: return 4
		default: return nil
		}
	}

	func process(_ frame: [UInt8], info: UInt8) -> [[UInt8]] {
		guard let o = Self.offset(info) else { return [] }
		guard frame.count >= o + 11 else {
			rejectedFrames += 1
			return []
		}
		return [unpackBits(frame[o..<o + 11])]
	}
}
