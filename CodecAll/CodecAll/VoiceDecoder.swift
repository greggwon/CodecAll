//
//  VoiceDecoder.swift
//  CodecAll
//
//  Swift wrapper around a vocals decoder (voc_codec.h).
//

import Foundation

final class VoiceDecoder {
	private let dec: OpaquePointer
	let frameBits: Int
	let frameSamples: Int

	/// mode is a vocals mode name ("hr", "hr72", ...); nil if not built in.
	init?(mode: String) {
		let m = voc_mode_by_name(mode)
		guard m >= 0, let d = voc_dec_new(voc_mode(rawValue: UInt32(m))) else { return nil }
		dec = d
		frameBits = Int(voc_dec_frame_bits(d))
		frameSamples = Int(voc_dec_frame_samples(d))
	}

	deinit {
		voc_dec_free(dec)
	}

	/// bits: one bit per element (0/1), frameBits long. Returns the PCM and
	/// whether the frame had to be concealed.
	func decode(_ bits: [UInt8]) -> (pcm: [Int16], concealed: Bool) {
		var pcm = [Int16](repeating: 0, count: frameSamples)
		let r = bits.withUnsafeBufferPointer { b in
			pcm.withUnsafeMutableBufferPointer { p in
				voc_decode(dec, b.baseAddress, p.baseAddress)
			}
		}
		return (pcm, r < 0)
	}
}

/// Swift wrapper around a vocals encoder; used for the playout self-test.
final class VoiceEncoder {
	private let enc: OpaquePointer
	let frameBits: Int
	let frameSamples: Int

	init?(mode: String) {
		let m = voc_mode_by_name(mode)
		guard m >= 0, let e = voc_enc_new(voc_mode(rawValue: UInt32(m))) else { return nil }
		enc = e
		frameBits = Int(voc_enc_frame_bits(e))
		frameSamples = Int(voc_enc_frame_samples(e))
	}

	deinit {
		voc_enc_free(enc)
	}

	func encode(_ pcm: [Int16]) -> [UInt8] {
		var bits = [UInt8](repeating: 0, count: frameBits)
		pcm.withUnsafeBufferPointer { p in
			bits.withUnsafeMutableBufferPointer { b in
				voc_encode(enc, p.baseAddress, b.baseAddress)
			}
		}
		return bits
	}
}
