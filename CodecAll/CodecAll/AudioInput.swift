//
//  AudioInput.swift
//  CodecAll
//
//  Microphone capture as 8 kHz mono PCM, levelled by MicAGC and delivered
//  on the main thread in vocoder-sized frames.
//

import AVFoundation

private let micLog = MyLogger(logger: "Mic")

final class AudioInput {
	/// Called on the main thread with exactly frameSamples samples.
	var onFrame: ([Int16]) -> Void = { _ in }
	let frameSamples: Int
	/// Gain control applied to every frame; read for level/gain display.
	private(set) var agc = MicAGC()

	private let engine = AVAudioEngine()
	private let outFormat = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: 8000,
										  channels: 1, interleaved: true)!
	private var pending: [Int16] = []
	private var running = false

	/// Where this microphone's noise floor is kept between transmissions.
	private let noiseKey = "MicNoiseFloor." + (AVCaptureDevice.default(for: .audio)?.uniqueID ?? "default")

	init(frameSamples: Int) {
		self.frameSamples = frameSamples
		if UserDefaults.standard.object(forKey: noiseKey) != nil {
			agc.priorNoiseDBFS = UserDefaults.standard.double(forKey: noiseKey)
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
		let input = engine.inputNode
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

	/// Stops capture. The frames MicAGC still holds for its look-ahead
	/// are delivered first, so the end of the last word is sent.
	func stop() {
		guard running else { return }
		for frame in agc.flush() {
			onFrame(frame)
		}
		if let floor = agc.measuredNoiseDBFS {
			UserDefaults.standard.set(floor, forKey: noiseKey)
		}
		let st = agc.stats, n = max(st.frames, 1)
		micLog.info(String(format: "agc: %d frames; gate open %.0f%% (voiced %.0f%%, consonant %.0f%%); "
						   + "noise %.1f dBFS, high band %.1f; prior %@; speech %.1f dBFS; open gain %.1f dB",
						   st.frames, 100.0 * Double(st.open) / Double(n), 100.0 * Double(st.voiced) / Double(n),
						   100.0 * Double(st.consonant) / Double(n), agc.noiseDBFS, agc.noiseHighFloorDBFS,
						   agc.priorNoiseDBFS.map { String(format: "%.1f", $0) } ?? "none", agc.levelDBFS,
						   st.open > 0 ? st.openGainDB / Double(st.open) : 0))
		engine.inputNode.removeTap(onBus: 0)
		engine.stop()
		pending = []
		running = false
	}

	private func deliver(_ samples: [Int16]) {
		guard running else { return }
		pending += samples
		while pending.count >= frameSamples {
			let frame = Array(pending[0..<frameSamples])
			pending.removeFirst(frameSamples)
			if let out = agc.process(frame) {
				onFrame(out)
			}
		}
	}
}
