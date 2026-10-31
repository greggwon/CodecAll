//
//  YSFEngine.swift
//  CodecAll
//
//  System Fusion frame engine, from Yaesu "Amateur Radio Digital Specs"
//  rev. 1.01 (2014):
//    frame (960 bits) = FS 40 | FICH 200 | payload 720
//    HC/TC payload    = 5 x (DCH-1 72 | DCH-2 72)       CSD1 / CSD2 units
//    CC payload, V/D mode type 2 ("DN")
//                     = 5 x (DCH 40 | VCH 72 | VeCH 32)
//    FICH (sec. 4.5(1)): 32 info bits + CRC-16 (x^16+x^12+x^5+1, init 0,
//      inverted), 4 x Golay(24,12) (Appendix A matrix, data first), 4 tail
//      bits, rate 1/2 K=5 trellis code (G1 = 1+x^3+x^4, G2 = 1+x+x^2+x^4,
//      G1 first), dibits interleaved 5 wide x 20 deep.
//    DCH (sec. 4.5(2)): unit whitened with PN(9,5), CRC-16, trellis code,
//      interleaved 9 x 20 (HC/TC, 160-bit units) or 5 x 20 (DN, 80-bit).
//    VCH+VeCH (sec. 4.5(3)): the 49-bit AMBE+2 voice frame; first 27 bits
//      each sent three times, then the other 22, then one 0 bit (104);
//      whitened with PN(9,5); interleaved 26 wide x 4 deep.
//  Verified on US-KCWide traffic: every received frame is regenerated bit
//  for bit by the encoder below from its decoded contents.
//
//  Not handled: V/D mode type 1 and Voice FR (VW) mode; Golay correction
//  of the FICH (the trellis decoder already corrects channel errors).
//

import Foundation

extension YSFSource: EngineProviding {
	func makeEngine() -> FrameEngine { YSFEngine() }
}

final class YSFEngine: FrameEngine {
	let vocoderMode = "hr"
	private(set) var rejectedFrames = 0
	private(set) var note: String?

	// MARK: RX

	func process(_ frame: [UInt8], info: UInt8) -> [[UInt8]] {
		guard frame.count == 120 else {
			rejectedFrames += 1
			return []
		}
		let bits = unpackBits(frame[...])
		guard let fich = YSFCodec.decodeFICH(Array(bits[40..<240])) else {
			rejectedFrames += 1
			return []
		}
		guard fich.frameType == 1 else { return [] }    // header/terminator: no voice
		guard fich.dataType == 2 else {
			rejectedFrames += 1
			note = fich.dataType == 3
				? "This station is sending Voice FR (VW) mode, which is not decoded yet."
				: "This station is sending a YSF mode without DN voice; not decoded yet."
			return []
		}
		note = nil
		return (0..<5).map { unit in
			let base = 240 + unit * 144 + 40
			return YSFCodec.decodeVoice(Array(bits[base..<base + 104]))
		}
	}

	// MARK: TX

	let canTransmit = true
	private var txCSD1: [UInt8] = []
	private var txCSD2: [UInt8] = []
	private var txUnits: [[UInt8]] = []
	private var txPending: [[UInt8]] = []
	private var txFN = 0
	/// Frames 0...txFT rotate through the callsign data (Table 4-4, no data).
	private let txFT = 5

	func beginTransmission(_ id: TxIdentity) -> [RadioFrame] {
		let dest = YSFCodec.field("**********", 10)     // all stations
		let src = YSFCodec.field(id.callsign, 10)
		let blank = YSFCodec.field("", 10)
		txCSD1 = dest + src
		txCSD2 = blank + blank
		// CC data units by frame number: Dest, Src, Down, Up, Rem1+2, Rem3+4.
		txUnits = [dest, src, blank, blank, blank, blank]
		txPending = []
		txFN = 0
		return [RadioFrame(bytes: YSFCodec.headerFrame(fi: 0, ft: txFT, csd1: txCSD1, csd2: txCSD2), info: 0)]
	}

	func encode(_ vocoderFrame: [UInt8]) -> [RadioFrame] {
		txPending.append(vocoderFrame)
		guard txPending.count == 5 else { return [] }
		let frame = YSFCodec.voiceFrame(fn: txFN, ft: txFT, unit: txUnits[txFN], voice: txPending)
		txPending = []
		txFN = txFN == txFT ? 0 : txFN + 1
		return [RadioFrame(bytes: frame, info: 0)]
	}

	func endTransmission() -> [RadioFrame] {
		var out: [RadioFrame] = []
		// Complete the last voice frame with silence.
		while !txPending.isEmpty {
			out += encode(YSFCodec.silence49)
		}
		out.append(RadioFrame(bytes: YSFCodec.headerFrame(fi: 2, ft: txFT, csd1: txCSD1, csd2: txCSD2),
							  info: RadioFrame.endOfTransmission))
		return out
	}
}

/// Bit-level YSF channel coding, both directions. Bits are one per element,
/// first transmitted first.
enum YSFCodec {
	static let sync = unpackBits([0xD4, 0x71, 0xC9, 0x63, 0x4D][...])

	/// AMBE+2 silence frame (NXDN TS 1-A 7.2.1.2), used to pad the last
	/// voice frame of a transmission.
	static let silence49 = Array(unpackBits([0xF8, 0x01, 0xA9, 0x9F, 0x8C, 0xE0, 0x80][...]).prefix(49))

	/// FICH fields (Figure 4-9, Table 4-1).
	struct FICH {
		let raw: UInt32
		var frameType: Int { Int(raw >> 30) }          // 0 HC, 1 CC, 2 TC, 3 test
		var dataType: Int { Int((raw >> 8) & 3) }      // 0 V/D1, 1 data FR, 2 V/D2, 3 voice FR

		/// FI, CS=10 (callsigns), CM=00 (group/CQ), BN=BT=0, FN, FT,
		/// MR=000 (direct), VoIP=1 (via Internet), DT=10 (V/D type 2),
		/// SQL=0, SC=0.
		static func make(fi: Int, fn: Int, ft: Int) -> UInt32 {
			UInt32(fi) << 30 | 2 << 28 | UInt32(fn) << 19 | UInt32(ft) << 16 | 1 << 10 | 2 << 8
		}
	}

	// MARK: Primitives

	/// Text field, space padded, ASCII bits.
	static func field(_ s: String, _ n: Int) -> [UInt8] {
		var bytes = Array(s.uppercased().utf8.prefix(n))
		bytes += [UInt8](repeating: 0x20, count: n - bytes.count)
		return unpackBits(bytes[...])
	}

	/// Dibits written row by row, `width` per row, `depth` rows; read
	/// column by column.
	static func interleave(_ s: [UInt8], width: Int, depth: Int) -> [UInt8] {
		var out = [UInt8](repeating: 0, count: s.count)
		for k in 0..<width * depth {
			let src = (k % depth) * width + k / depth
			out[2 * k] = s[2 * src]
			out[2 * k + 1] = s[2 * src + 1]
		}
		return out
	}

	static func deinterleave(_ raw: [UInt8], width: Int, depth: Int) -> [UInt8] {
		var out = [UInt8](repeating: 0, count: raw.count)
		for k in 0..<width * depth {
			let dst = (k % depth) * width + k / depth
			out[2 * dst] = raw[2 * k]
			out[2 * dst + 1] = raw[2 * k + 1]
		}
		return out
	}

	/// CRC-16, x^16+x^12+x^5+1, registers start at 0, result inverted.
	static func crc16(_ bits: ArraySlice<UInt8>) -> UInt16 {
		var reg: UInt16 = 0
		for b in bits {
			let fb = (reg >> 15) & 1 ^ UInt16(b)
			reg <<= 1
			if fb != 0 {
				reg ^= 0x1021
			}
		}
		return ~reg
	}

	static func bits16(_ v: UInt16) -> [UInt8] {
		(0..<16).map { UInt8((v >> (15 - $0)) & 1) }
	}

	/// PN(9,5) whitening sequence (Figure 4-28), restarted per unit.
	static let whitening: [UInt8] = {
		var r: [UInt8] = [1, 1, 1, 0, 0, 1, 0, 0, 1]     // S08 ... S00
		var out = [UInt8]()
		for _ in 0..<160 {
			let s00 = r[8]
			out.append(s00)
			r = [s00 ^ r[4]] + r[0..<8]
		}
		return out
	}()

	static func whiten(_ bits: [UInt8]) -> [UInt8] {
		zip(bits, whitening).map { $0 ^ $1 }
	}

	/// Golay(24,12) parity rows of the Appendix A generator matrix, for
	/// data bits d11 ... d0.
	private static let golayRows: [UInt16] = [
		0xC75, 0x63B, 0xF68, 0x7B4, 0x3DA, 0xD99, 0x6CD, 0x367, 0xDC6, 0xA97, 0x93E, 0x8EB,
	]

	static func golay24(_ d: ArraySlice<UInt8>) -> [UInt8] {
		var p: UInt16 = 0
		for (i, b) in d.enumerated() where b != 0 {
			p ^= golayRows[i]
		}
		return Array(d) + (0..<12).map { UInt8((p >> (11 - $0)) & 1) }
	}

	/// Rate 1/2, K=5 trellis encoder (Appendix B) with 4 zero tail bits.
	static func convEncode(_ input: [UInt8]) -> [UInt8] {
		var st = 0                                  // bit j = input delayed by j+1
		var out = [UInt8]()
		out.reserveCapacity(2 * (input.count + 4))
		for u in input + [0, 0, 0, 0] {
			let x1 = st & 1, x2 = (st >> 1) & 1, x3 = (st >> 2) & 1, x4 = (st >> 3) & 1
			out.append(UInt8(Int(u) ^ x3 ^ x4))
			out.append(UInt8(Int(u) ^ x1 ^ x2 ^ x4))
			st = ((st << 1) | Int(u)) & 15
		}
		return out
	}

	/// Hard-decision Viterbi decoder for the trellis code above.
	static func viterbi(_ code: [UInt8], outputBits: Int) -> [UInt8] {
		let steps = code.count / 2
		var metric = [Int](repeating: Int.max / 2, count: 16)
		metric[0] = 0
		var history = [[UInt8]](repeating: [UInt8](repeating: 0, count: 16), count: steps)
		var prevState = [[UInt8]](repeating: [UInt8](repeating: 0, count: 16), count: steps)
		for i in 0..<steps {
			let r1 = code[2 * i], r2 = code[2 * i + 1]
			var next = [Int](repeating: Int.max / 2, count: 16)
			for st in 0..<16 where metric[st] < Int.max / 2 {
				for u in 0..<2 {
					let x1 = st & 1, x2 = (st >> 1) & 1, x3 = (st >> 2) & 1, x4 = (st >> 3) & 1
					let g1 = UInt8(u ^ x3 ^ x4)
					let g2 = UInt8(u ^ x1 ^ x2 ^ x4)
					let ns = ((st << 1) | u) & 15
					let m = metric[st] + (g1 != r1 ? 1 : 0) + (g2 != r2 ? 1 : 0)
					if m < next[ns] {
						next[ns] = m
						history[i][ns] = UInt8(u)
						prevState[i][ns] = UInt8(st)
					}
				}
			}
			metric = next
		}
		var st = 0
		var bits = [UInt8](repeating: 0, count: steps)
		for i in stride(from: steps - 1, through: 0, by: -1) {
			bits[i] = history[i][st]
			st = Int(prevState[i][st])
		}
		return Array(bits[0..<outputBits])
	}

	// MARK: FICH

	static func encodeFICH(_ info: UInt32) -> [UInt8] {
		let data = (0..<32).map { UInt8((info >> (31 - $0)) & 1) }
		let d48 = data + bits16(crc16(data[...]))
		var coded = [UInt8]()
		for j in 0..<4 {
			coded += golay24(d48[12 * j..<12 * j + 12])
		}
		return interleave(convEncode(coded), width: 5, depth: 20)
	}

	static func decodeFICH(_ raw: [UInt8]) -> FICH? {
		let decoded = viterbi(deinterleave(raw, width: 5, depth: 20), outputBits: 96)
		var data = [UInt8]()
		for j in 0..<4 {
			data += decoded[24 * j..<24 * j + 12]   // systematic: data first
		}
		var info: UInt32 = 0
		for b in data[0..<32] {
			info = info << 1 | UInt32(b)
		}
		var crc: UInt16 = 0
		for b in data[32..<48] {
			crc = crc << 1 | UInt16(b)
		}
		return crc16(data[0..<32]) == crc ? FICH(raw: info) : nil
	}

	// MARK: DCH

	/// unit: plain 80 or 160 bits -> 200 or 360 channel bits.
	static func encodeDCH(_ unit: [UInt8]) -> [UInt8] {
		let w = whiten(unit)
		return interleave(convEncode(w + bits16(crc16(w[...]))), width: unit.count == 80 ? 5 : 9, depth: 20)
	}

	/// Returns the plain unit, or nil if the CRC fails.
	static func decodeDCH(_ raw: [UInt8], unitBits: Int) -> [UInt8]? {
		let d = viterbi(deinterleave(raw, width: unitBits == 80 ? 5 : 9, depth: 20), outputBits: unitBits + 16)
		var crc: UInt16 = 0
		for b in d[unitBits...] {
			crc = crc << 1 | UInt16(b)
		}
		guard crc16(d[0..<unitBits]) == crc else { return nil }
		return whiten(Array(d[0..<unitBits]))
	}

	// MARK: Voice (VCH + VeCH)

	static func encodeVoice(_ v: [UInt8]) -> [UInt8] {
		var s = [UInt8]()
		s.reserveCapacity(104)
		for i in 0..<27 {
			s += [v[i], v[i], v[i]]
		}
		s += v[27..<49]
		s.append(0)
		s = zip(s, whitening).map { $0 ^ $1 }
		return (0..<104).map { k in s[(k % 4) * 26 + k / 4] }
	}

	/// 104 received bits -> 49-bit AMBE+2 voice frame (majority vote).
	static func decodeVoice(_ raw: [UInt8]) -> [UInt8] {
		var s = [UInt8](repeating: 0, count: 104)
		for k in 0..<104 {
			s[(k % 4) * 26 + k / 4] = raw[k] ^ whitening[(k % 4) * 26 + k / 4]
		}
		var v = [UInt8]()
		v.reserveCapacity(49)
		for i in 0..<27 {
			let n = Int(s[3 * i]) + Int(s[3 * i + 1]) + Int(s[3 * i + 2])
			v.append(n >= 2 ? 1 : 0)
		}
		v += s[81..<103]
		return v
	}

	// MARK: Frames

	static func pack(_ bits: [UInt8]) -> [UInt8] {
		var out = [UInt8](repeating: 0, count: bits.count / 8)
		for (i, b) in bits.enumerated() where b != 0 {
			out[i >> 3] |= 0x80 >> UInt8(i & 7)
		}
		return out
	}

	/// Header (fi 0) or terminator (fi 2) carrying CSD1 and CSD2.
	static func headerFrame(fi: Int, ft: Int, csd1: [UInt8], csd2: [UInt8]) -> [UInt8] {
		pack(sync + encodeFICH(FICH.make(fi: fi, fn: 0, ft: ft)) + headerPayload(csd1: csd1, csd2: csd2))
	}

	static func headerPayload(csd1: [UInt8], csd2: [UInt8]) -> [UInt8] {
		let d1 = encodeDCH(csd1), d2 = encodeDCH(csd2)
		var p = [UInt8]()
		for k in 0..<5 {
			p += d1[72 * k..<72 * k + 72]
			p += d2[72 * k..<72 * k + 72]
		}
		return p
	}

	/// V/D mode type 2 communication frame: one 80-bit data unit and five
	/// 49-bit voice frames.
	static func voiceFrame(fn: Int, ft: Int, unit: [UInt8], voice: [[UInt8]]) -> [UInt8] {
		pack(sync + encodeFICH(FICH.make(fi: 1, fn: fn, ft: ft)) + voicePayload(unit: unit, voice: voice))
	}

	static func voicePayload(unit: [UInt8], voice: [[UInt8]]) -> [UInt8] {
		let d = encodeDCH(unit)
		var p = [UInt8]()
		for k in 0..<5 {
			p += d[40 * k..<40 * k + 40]
			p += encodeVoice(voice[k])
		}
		return p
	}
}
