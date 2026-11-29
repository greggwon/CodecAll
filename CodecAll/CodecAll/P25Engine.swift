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
//  TX builds the same records, one per IMBE frame (as the captures show:
//  one record per datagram, the call ending mid-LDU with one 0x80):
//    0x62/0x6B  type + 02 02 0C 0B 12 64 00 00 80 (constant) + voice + 00
//    0x63/0x6C  type + voice + 00 02
//    0x64-0x69  type + 3 bytes + 00 + voice + 02: link control in LDU1
//               (opcode, MFID, service options | reserved, talkgroup(16) |
//               source(24) | RS(24,12,13) parity, 9 bytes), encryption
//               sync in LDU2 0x6D-0x72 (MI(72) | algorithm, key ID(16) |
//               RS(24,16,9) parity, 6 bytes)
//    0x6A/0x73  type + low-speed data(2) + 02 + voice + 00
//  The RS codes are over GF(64), x^6 + x + 1, generator roots alpha^1..:
//  the LDU2 parity on KCW (constant AC B8 A4 9B DC 75) is exactly that of
//  clear algorithm 0x80 with MI and key 0, and the LDU1 parity matches for
//  the LC the sender keyed (talkgroup 9, before the bridge rewrote it).
//
import Foundation

final class P25Engine: FrameEngine {
	let vocoderMode = "imbe"
	private(set) var rejectedFrames = 0
	let note: String? = nil
	private let talkgroup: UInt32
	private let source: UInt32

	init(talkgroup: UInt32, source: UInt32) {
		self.talkgroup = talkgroup
		self.source = source
	}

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

	// MARK: TX

	var canTransmit: Bool { source != 0 && talkgroup != 0 }
	var txNeeds: String? {
		source == 0 ? "Enter your DMR ID (for TX), then reconnect."
			: talkgroup == 0 ? "Enter the reflector number, then reconnect." : nil
	}
	private var txN = 0
	private var lc: [UInt8] = []
	private static let es = P25RS.encode([0, 0, 0, 0, 0, 0, 0, 0, 0, 0x80, 0, 0], parity: 8)

	func beginTransmission(_ id: TxIdentity) -> [RadioFrame] {
		txN = 0
		let tg = talkgroup & 0xFFFF
		lc = P25RS.encode([0, 0, 0, 0, UInt8(tg >> 8), UInt8(tg & 0xFF),
						   UInt8(source >> 16 & 0xFF), UInt8(source >> 8 & 0xFF), UInt8(source & 0xFF)], parity: 12)
		return []
	}

	func encode(_ vocoderFrame: [UInt8]) -> [RadioFrame] {
		let voice = packBits(vocoderFrame)
		let k = txN % 18
		txN += 1
		let type = UInt8(0x62 + k)
		let rec: [UInt8]
		switch k {
		case 0, 9:
			rec = [type, 0x02, 0x02, 0x0C, 0x0B, 0x12, 0x64, 0x00, 0x00, 0x80] + voice + [0x00]
		case 1, 10:
			rec = [type] + voice + [0x00, 0x02]
		case 8, 17:
			rec = [type, 0x00, 0x00, 0x02] + voice + [0x00]
		default:
			let words = k < 9 ? lc : Self.es
			let w = (k < 9 ? k : k - 9) - 2
			rec = [type] + words[w * 3..<w * 3 + 3] + [0x00] + voice + [0x02]
		}
		return [RadioFrame(bytes: rec, info: type)]
	}

	func endTransmission() -> [RadioFrame] {
		[RadioFrame(bytes: [0x80] + [UInt8](repeating: 0, count: 16), info: 0x80 | RadioFrame.endOfTransmission)]
	}
}

/// Systematic Reed-Solomon over GF(64) (x^6 + x + 1, generator roots
/// alpha^1..alpha^parity) on 6-bit symbols packed most significant first.
enum P25RS {
	private static let exp: [Int] = {
		var e = [Int](repeating: 0, count: 126)
		var x = 1
		for k in 0..<63 {
			e[k] = x
			e[k + 63] = x
			x <<= 1
			if x & 64 != 0 { x ^= 0x43 }
		}
		return e
	}()
	private static let log: [Int] = {
		var l = [Int](repeating: 0, count: 64)
		for k in 0..<63 { l[exp[k]] = k }
		return l
	}()

	private static func mul(_ a: Int, _ b: Int) -> Int {
		a == 0 || b == 0 ? 0 : exp[log[a] + log[b]]
	}

	/// data (whole bytes, a multiple of 3) followed by its parity symbols.
	static func encode(_ data: [UInt8], parity n: Int) -> [UInt8] {
		var g = [1]
		for k in 1...n {
			var ng = g + [0]
			for j in 0..<g.count { ng[j + 1] ^= mul(g[j], exp[k]) }
			g = ng
		}
		let bits = unpackBits(data[...])
		var r = [Int](repeating: 0, count: n)
		for s in stride(from: 0, to: bits.count, by: 6) {
			let d = bits[s..<s + 6].reduce(0) { $0 << 1 | Int($1) }
			let fb = d ^ r[0]
			r = Array(r.dropFirst()) + [0]
			for j in 0..<n { r[j] ^= mul(fb, g[j + 1]) }
		}
		let pbits = r.flatMap { v in (0..<6).map { UInt8(v >> (5 - $0) & 1) } }
		return data + packBits(pbits)
	}
}
