//
//  AudioInput.swift
//  CodecAll
//
//  Microphone capture as 8 kHz mono PCM, delivered on the main thread in
//  vocoder-sized frames. MicAGC measures it and sets the microphone's own
//  input level (MicVolume); the samples are not scaled.
//

import AVFoundation

private let micLog = MyLogger(logger: "Mic")

final class AudioInput {
	/// Called on the main thread with exactly frameSamples samples.
	var onFrame: ([Int16]) -> Void = { _ in }
	let frameSamples: Int
	/// Gain control: measures every frame, sets the input level; read for
	/// level display.
	private(set) var agc = MicAGC()
	private var volume: MicVolume?
	/// Compressor after the input level, threshold from MicAGC's sound
	/// check.
	var compress = false
	private(set) var comp = MicCompressor()
	/// Spectrum of what goes to the encoder, for display.
	let spectrum = SpectrumAnalyzer()

	private let engine = AVAudioEngine()
	private let outFormat = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: 8000,
										  channels: 1, interleaved: true)!
	private var pending: [Int16] = []
	private var running = false
	/// Voice shaping before the AGC. A laptop's built-in microphone a foot
	/// or more away hears the room as much as the voice: W5GGW's D-STAR
	/// (MacBook, 12-14 in) came out 7-9 dB heavier than other KCW stations
	/// at 300-500 Hz and 12-15 dB weaker at 1.5-2 kHz, relative to
	/// 650-1250 Hz, and room rumble is mostly below 200 Hz: a 4th-order
	/// 200 Hz high-pass, and -5 dB at 350 Hz. MicEQ learns each
	/// microphone instead of the fixed cut; the high-pass stays for rumble.
	/// Apple's voice processing (noise suppression and echo cancelling, as
	/// FaceTime uses; its own gain control is left off for MicAGC).
	var voiceProcessing = false
	var highPass = true
	/// The fixed 350 Hz cut, when the voice EQ is off.
	var lowMidCut = true
	/// MicEQ, learning this microphone; replaces the 350 Hz cut.
	var voiceEQ = true
	private(set) var eq = MicEQ()
	private var hpf = [Biquad.highPass(f0: 200, q: 0.5412, fs: 8000),
					   Biquad.highPass(f0: 200, q: 1.3066, fs: 8000)]
	private var cut = Biquad.peaking(f0: 350, gainDB: -5, q: 1.0, fs: 8000)
	/// When set, everything sent to the encoder is written
	/// here as an 8 kHz mono WAV when capture stops.
	var recordURL: URL?
	private var recorded: [Int16] = []

	/// Where this microphone's noise floor and spectrum are kept between
	/// transmissions.
	private static let deviceID = AVCaptureDevice.default(for: .audio)?.uniqueID ?? "default"
	private let noiseKey = "MicNoiseFloor." + deviceID
	private let eqKey = "MicEQ." + deviceID

	init(frameSamples: Int) {
		self.frameSamples = frameSamples
		if UserDefaults.standard.object(forKey: noiseKey) != nil {
			agc.priorNoiseDBFS = UserDefaults.standard.double(forKey: noiseKey)
		}
		// Seven band levels, then the speech hops they were measured over.
		if let kept = UserDefaults.standard.array(forKey: eqKey) as? [Double], kept.count == MicEQ.centres.count + 1 {
			eq.prior = (Array(kept.dropLast()), Int(kept.last!))
		}
	}

	/// Asks for microphone access if needed, then starts capturing.
	/// completion(nil) on success, otherwise a reason.
	func start(completion: @escaping (String?) -> Void) {
		switch AVCaptureDevice.authorizationStatus(for: .audio) {
		case .authorized:
			completion(begin())
		case .notDetermined:
			AVCaptureDevice.requestAccess(for: .audio) { granted in
				DispatchQueue.main.async {
					MainActor.assumeIsolated {
						completion(granted ? self.begin() : "Microphone access was not granted")
					}
				}
			}
		default:
			completion("Microphone access is off for CodecAll (System Settings › Privacy & Security › Microphone)")
		}
	}

	private func begin() -> String? {
		guard !running else { return nil }
		volume = MicVolume.defaultInput()
		if let v = volume {
			agc.begin(range: v.minDB...v.maxDB, db: v.db)
			micLog.info(String(format: "input level %.1f dB (%.0f...%.0f)", v.db, v.minDB, v.maxDB))
		} else {
			agc.begin(range: nil, db: 0)
			micLog.info("input level cannot be set on this device; AGC only reports")
		}
		eq.begin()
		let input = engine.inputNode
		do {
			try input.setVoiceProcessingEnabled(voiceProcessing)
			if voiceProcessing {
				input.isVoiceProcessingAGCEnabled = false
			}
		} catch {
			micLog.warning("voice processing: \(error.localizedDescription)")
		}
		let inFormat = input.outputFormat(forBus: 0)
		guard inFormat.sampleRate > 0,
			  let converter = AVAudioConverter(from: inFormat, to: outFormat)
		else { return "No usable microphone input" }
		// The default converter (48 kHz in) is already 3.7 dB down at 3 kHz,
		// 6.5 dB at 3.7 kHz, and lets 4.5 kHz alias to 3.5 kHz at only
		// -11 dB, 5 kHz to 3 kHz at -15 dB. Mastering at max quality is flat
		// to 3.85 kHz with nothing measurable above 4 kHz.
		converter.sampleRateConverterAlgorithm = AVSampleRateConverterAlgorithm_Mastering
		converter.sampleRateConverterQuality = AVAudioQuality.max.rawValue
		let outFormat = self.outFormat
		input.installTap(onBus: 0, bufferSize: 1024, format: inFormat) { [weak self] buffer, _ in
			// Audio thread: convert to 8 kHz Int16, then hand over.
			let capacity = AVAudioFrameCount(Double(buffer.frameLength) * 8000 / inFormat.sampleRate) + 32
			guard let out = AVAudioPCMBuffer(pcmFormat: outFormat, frameCapacity: capacity) else { return }
			var fed = false
			_ = converter.convert(to: out, error: nil) { _, status in
				if fed {
					status.pointee = .noDataNow
					return nil
				}
				fed = true
				status.pointee = .haveData
				return buffer
			}
			let samples = Array(UnsafeBufferPointer(start: out.int16ChannelData![0], count: Int(out.frameLength)))
			DispatchQueue.main.async {
				MainActor.assumeIsolated { self?.deliver(samples) }
			}
		}
		do {
			try engine.start()
		} catch {
			input.removeTap(onBus: 0)
			return "Could not start the microphone: \(error.localizedDescription)"
		}
		running = true
		return nil
	}

	/// Stops capture.
	func stop() {
		guard running else { return }
		if let url = recordURL {
			do {
				try Self.wav(recorded).write(to: url)
				micLog.info("recorded \(recorded.count / 8000) s to \(url.lastPathComponent)")
			} catch {
				micLog.warning("could not write \(url.lastPathComponent): \(error.localizedDescription)")
			}
		}
		recorded = []
		if let floor = agc.measuredNoiseDBFS {
			UserDefaults.standard.set(floor, forKey: noiseKey)
		}
		if voiceEQ, let m = eq.memory {
			UserDefaults.standard.set(m.bands + [Double(m.hops)], forKey: eqKey)
			micLog.info("voice eq: \(eq.hops) speech hops; bands " + m.bands.map { String(format: "%.1f", $0) }.joined(separator: " ")
						+ " over \(m.hops); gains " + eq.gains.map { String(format: "%.1f", $0) }.joined(separator: " ") + " dB")
		}
		let st = agc.stats, n = max(st.frames, 1)
		micLog.info(String(format: "agc: %d frames; voiced %.0f%%, clipped %d; noise %.1f dBFS; prior %@; speech %.1f dBFS; "
						   + "input level %.1f -> %.1f dB (%d down, %d up)",
						   st.frames, 100.0 * Double(st.voiced) / Double(n), st.clipped, agc.noiseDBFS,
						   agc.priorNoiseDBFS.map { String(format: "%.1f", $0) } ?? "none", agc.levelDBFS,
						   agc.startDB, agc.inputDB, st.downs, st.ups))
		if compress {
			let cs = comp.stats
			micLog.info(String(format: "compressor: threshold %.1f dBFS, %.0f%% of frames reduced 1 dB or more, deepest %.1f dB",
							   comp.thresholdDBFS, 100.0 * Double(cs.compressed) / Double(max(cs.frames, 1)), cs.deepestDB))
		}
		engine.inputNode.removeTap(onBus: 0)
		engine.stop()
		pending = []
		running = false
	}

	/// 8 kHz mono 16-bit PCM WAV.
	private static func wav(_ samples: [Int16]) -> Data {
		var d = Data()
		func u32(_ v: UInt32) { withUnsafeBytes(of: v.littleEndian) { d.append(contentsOf: $0) } }
		func u16(_ v: UInt16) { withUnsafeBytes(of: v.littleEndian) { d.append(contentsOf: $0) } }
		let bytes = UInt32(samples.count * 2)
		d.append(contentsOf: Array("RIFF".utf8)); u32(36 + bytes)
		d.append(contentsOf: Array("WAVEfmt ".utf8)); u32(16)
		u16(1); u16(1); u32(8000); u32(16000); u16(2); u16(16)
		d.append(contentsOf: Array("data".utf8)); u32(bytes)
		samples.withUnsafeBufferPointer { p in
			p.forEach { u16(UInt16(bitPattern: $0)) }
		}
		return d
	}

	private func deliver(_ samples: [Int16]) {
		guard running else { return }
		let cutting = lowMidCut && !voiceEQ
		if highPass || cutting || voiceEQ {
			eq.noiseDBFS = agc.noiseDBFS
			for s in samples {
				var x = Float(s)
				if highPass {
					x = hpf[1].process(hpf[0].process(x))
				}
				if cutting {
					x = cut.process(x)
				}
				if voiceEQ {
					x = eq.process(x)
				}
				pending.append(Int16(max(-32768, min(32767, x.rounded()))))
			}
		} else {
			pending += samples
		}
		while pending.count >= frameSamples {
			let frame = Array(pending[0..<frameSamples])
			pending.removeFirst(frameSamples)
			if let want = agc.process(frame), let v = volume {
				let was = agc.inputDB
				agc.inputChanged(to: v.set(db: want))
				micLog.info(String(format: "input level %.1f -> %.1f dB (speech %.1f dBFS)", was, agc.inputDB, agc.levelDBFS))
			}
			var out = frame
			if compress {
				comp.thresholdDBFS = (agc.loudDBFS ?? agc.peakDBFS) + MicCompressor.headroomDB
				comp.process(&out)
			}
			spectrum.add(out)
			if recordURL != nil {
				recorded += out
			}
			onFrame(out)
		}
	}
}
