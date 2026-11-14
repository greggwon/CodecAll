//
//  DMREngine.swift
//  CodecAll
//
//  DMR frame engine: a 33-byte voice burst (264 bits = 108 voice + 48
//  sync/embedded signalling + 108 voice, ETSI TS 102 361-1) carries three
//  72-bit AMBE+2 channel frames, decoded by the vocals "hr72" mode.
//
//  TX builds the bursts an MS-sourced (hotspot) stream carries: voice LC
//  header, superframes of six voice bursts (sync, then embedded LC in B-E),
//  terminator with LC. Coding is from ETSI TS 102 361-1 V2.7.1 annex B and
//  checked bit for bit against TGIF traffic by tools/dmr/dmr_tx.py.
//

import Foundation

extension DMRSource: EngineProviding {
	func makeEngine() -> FrameEngine { DMREngine(talkgroup: UInt32(clamping: talkgroup)) }
}

final class DMREngine: FrameEngine {
	let vocoderMode = "hr72"
	private(set) var rejectedFrames = 0
	let note: String? = nil
	private let talkgroup: UInt32

	init(talkgroup: UInt32) {
		self.talkgroup = talkgroup
	}

	/// info is the DMRD flags byte: bits 5-4 frame type (0 voice, 1 voice
	/// sync, 2 data sync). BrandMeister's Open DMR Terminal sends the three
	/// 9-byte channel frames without the burst (27 bytes, info 0).
	func process(_ frame: [UInt8], info: UInt8) -> [[UInt8]] {
		let frameType = (info >> 4) & 3
		guard frameType <= 1 else { return [] }
		if frame.count == 27 {
			return (0..<3).map { unpackBits(frame[($0 * 9)..<($0 * 9 + 9)]) }
		}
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

	// MARK: TX

	/// RadioFrame.info is the DMRD flags byte, slot 2 (bit 7) included.
	let canTransmit = true
	private var txLC: [UInt8] = []
	private var txEmbedded: [[UInt8]] = []
	private var txPending: [[UInt8]] = []
	private var txSeq = 0          // voice burst A-F

	func beginTransmission(_ id: TxIdentity) -> [RadioFrame] {
		txLC = DMRCodec.groupVoiceLC(talkgroup: talkgroup, source: id.id)
		txEmbedded = DMRCodec.embeddedLC(txLC)
		txPending = []
		txSeq = 0
		let header = DMRCodec.dataBurst(lc: txLC, mask: DMRCodec.maskHeader, dataType: 1)
		let f = RadioFrame(bytes: header, info: DMRCodec.slot2 | 0x20 | 1)
		return [f, f]
	}

	func encode(_ vocoderFrame: [UInt8]) -> [RadioFrame] {
		txPending.append(vocoderFrame)
		guard txPending.count == 3 else { return [] }
		let voice = txPending[0] + txPending[1] + txPending[2]
		txPending = []
		let middle: [UInt8]
		let info: UInt8
		switch txSeq {
		case 0:
			middle = DMRCodec.syncMSVoice
			info = DMRCodec.slot2 | 0x10
		case 1...4:
			middle = DMRCodec.embeddedMiddle(lcss: [1, 3, 3, 2][txSeq - 1], fragment: txEmbedded[txSeq - 1])
			info = DMRCodec.slot2 | UInt8(txSeq)
		default:
			middle = DMRCodec.embeddedMiddle(lcss: 0, fragment: [UInt8](repeating: 0, count: 32))
			info = DMRCodec.slot2 | UInt8(txSeq)
		}
		txSeq = (txSeq + 1) % 6
		return [RadioFrame(bytes: packBits(Array(voice[0..<108]) + middle + Array(voice[108...])), info: info)]
	}

	func endTransmission() -> [RadioFrame] {
		var out: [RadioFrame] = []
		while !txPending.isEmpty {
			out += encode(DMRCodec.silence72)
		}
		let term = DMRCodec.dataBurst(lc: txLC, mask: DMRCodec.maskTerminator, dataType: 2)
		out.append(RadioFrame(bytes: term, info: DMRCodec.slot2 | 0x20 | 2))
		return out
	}
}

/// DMR burst coding (ETSI TS 102 361-1), transmit direction. Bits are one
/// per element, first transmitted first.
enum DMRCodec {
	static let slot2: UInt8 = 0x80
	static let colourCode: UInt8 = 1
	static let maskHeader: UInt32 = 0x969696       // table B.21
	static let maskTerminator: UInt32 = 0x999999

	/// Table 9.2, MS sourced (as hotspots send).
	static let syncMSVoice = bitsOf(0x7F7D5DD57DFD, 48)
	static let syncMSData = bitsOf(0xD5D7F77FD757, 48)

	/// AMBE+2 silence, 72-bit channel form (NXDN TS 1-A 7.2.1.2).
	static let silence72 = unpackBits([0xB9, 0xE8, 0x81, 0x52, 0x61, 0x73, 0x00, 0x2A, 0x6B][...])

	/// Parity parts of the generator matrices, one entry per data bit
	/// (tables B.11, B.12, B.14, B.15, B.16).
	static let golay208: [UInt32] = [0x3DA, 0xD99, 0x6CD, 0x367, 0xDC6, 0xA97, 0x93E, 0x8EB]
	static let qr167: [UInt32] = [0x4F, 0x11E, 0x1B7, 0x1E2, 0x1C9, 0xE5, 0x73]
	static let hamming139: [UInt32] = [0xF, 0xE, 0x7, 0xA, 0x5, 0xB, 0xC, 0x6, 0x3]
	static let hamming1511: [UInt32] = [0x9, 0xD, 0xF, 0xE, 0x7, 0xA, 0x5, 0xB, 0xC, 0x6, 0x3]
	static let hamming1611: [UInt32] = [0x13, 0x1A, 0x1F, 0x1C, 0xE, 0x15, 0xB, 0x16, 0x19, 0xD, 0x7]

	static func bitsOf(_ v: UInt64, _ n: Int) -> [UInt8] {
		(0..<n).map { UInt8((v >> UInt64(n - 1 - $0)) & 1) }
	}

	static func parity(_ rows: [UInt32], _ bits: Int, _ data: [UInt8]) -> [UInt8] {
		var p: UInt32 = 0
		for (i, d) in data.enumerated() where d != 0 {
			p ^= rows[i]
		}
		return bitsOf(UInt64(p), bits)
	}

	/// TS 102 361-2 Group Voice Channel User LC (FLCO 0, FID 0).
	static func groupVoiceLC(talkgroup: UInt32, source: UInt32) -> [UInt8] {
		[0, 0, 0, UInt8(talkgroup >> 16 & 0xFF), UInt8(talkgroup >> 8 & 0xFF), UInt8(talkgroup & 0xFF),
		 UInt8(source >> 16 & 0xFF), UInt8(source >> 8 & 0xFF), UInt8(source & 0xFF)]
	}

	// B.3.6 Reed-Solomon (12,9) over GF(2^8), alpha^8 = alpha^4 + alpha^3 + alpha^2 + 1.
	private static let gf: (exp: [Int], log: [Int]) = {
		var exp = [Int](repeating: 0, count: 510), log = [Int](repeating: 0, count: 256)
		var x = 1
		for e in 0..<255 {
			exp[e] = x
			exp[e + 255] = x
			log[x] = e
			x <<= 1
			if x & 0x100 != 0 { x ^= 0x11D }
		}
		return (exp, log)
	}()
	private static let rsG: [[Int]] = [[0x1C, 0xBC, 0xFD], [0x89, 0x31, 0x08], [0xAD, 0x41, 0x36],
									   [0x7D, 0x71, 0x16], [0xF3, 0xA6, 0x3A], [0x08, 0x83, 0x7B],
									   [0x3F, 0x6F, 0x02], [0x6C, 0x0D, 0xA7], [0x0E, 0x38, 0x40]]

	static func rs129(_ m: [UInt8]) -> [UInt8] {
		var p = [0, 0, 0]
		for (i, s) in m.enumerated() where s != 0 {
			for j in 0..<3 {
				p[j] ^= gf.exp[gf.log[Int(s)] + gf.log[rsG[i][j]]]
			}
		}
		return p.map { UInt8($0) }
	}

	/// B.1.1 BPTC (196,96): 96 information bits -> 196 transmitted bits.
	static func bptc196(_ info: [UInt8]) -> [UInt8] {
		let data = [0, 0, 0] + info                    // R(2) R(1) R(0), I(95)...
		var m = [[UInt8]](repeating: [UInt8](repeating: 0, count: 15), count: 13)
		for r in 0..<9 {
			let row = Array(data[r * 11..<(r + 1) * 11])
			m[r] = row + parity(hamming1511, 4, row)
		}
		for c in 0..<15 {
			let p = parity(hamming139, 4, (0..<9).map { m[$0][c] })
			for r in 0..<4 {
				m[9 + r][c] = p[r]
			}
		}
		let flat = [0] + m.joined()                  // R(3) at index 0
		var out = [UInt8](repeating: 0, count: 196)
		for (i, b) in flat.enumerated() {
			out[i * 181 % 196] = b
		}
		return out
	}

	/// Voice LC header or terminator: LC + masked RS parity, BPTC, slot
	/// type around the data sync. Returns the 33 burst bytes.
	static func dataBurst(lc: [UInt8], mask: UInt32, dataType: UInt8) -> [UInt8] {
		let p = rs129(lc)
		let full = lc + [p[0] ^ UInt8(mask >> 16), p[1] ^ UInt8(mask >> 8 & 0xFF), p[2] ^ UInt8(mask & 0xFF)]
		let info = bptc196(unpackBits(full[...]))
		let st = bitsOf(UInt64(colourCode), 4) + bitsOf(UInt64(dataType), 4)
		let slot = st + parity(golay208, 12, st)
		return packBits(Array(info[0..<98]) + slot[0..<10] + syncMSData + slot[10...] + info[98...])
	}

	/// B.2.1: 72-bit LC -> the four 32-bit fragments for bursts B-E.
	static func embeddedLC(_ lc: [UInt8]) -> [[UInt8]] {
		let b = unpackBits(lc[...])
		let cs = bitsOf(UInt64(lc.reduce(0) { $0 + Int($1) } % 31), 5)
		var rows = [Array(b[0..<11]), Array(b[11..<22])]
		for r in 0..<5 {
			rows.append(Array(b[22 + r * 10..<32 + r * 10]) + [cs[r]])
		}
		var m = rows.map { $0 + parity(hamming1611, 5, $0) }
		m.append((0..<16).map { c in m.reduce(0) { $0 ^ $1[c] } })
		let t = (0..<16).flatMap { c in m.map { $0[c] } }
		return (0..<4).map { Array(t[$0 * 32..<($0 + 1) * 32]) }
	}

	/// EMB (CC, PI = 0, LCSS, QR parity) split around a 32-bit fragment.
	static func embeddedMiddle(lcss: UInt8, fragment: [UInt8]) -> [UInt8] {
		let d = bitsOf(UInt64(colourCode), 4) + [0] + bitsOf(UInt64(lcss), 2)
		let e = d + parity(qr167, 9, d)
		return Array(e[0..<8]) + fragment + e[8...]
	}
}
