//
//  AudioOutput.swift
//  CodecAll
//
//  Plays decoded 8 kHz mono PCM through the default output device:
//  high-pass filter (180 Hz, optional) -> 250 Hz cut (optional) ->
//  low-pass filter (3 kHz, optional) -> gain -> clamp.
//
//  Network voice arrives with jitter (TGIF DMR: 1 % of packet gaps exceed
//  256 ms against a 60 ms frame time), so whenever the queue has run dry
//  playback restarts only after `prebuffer` of silence, giving later
//  frames that much lead. A queue that runs dry mid-transmission (new
//  audio within half a second) grows the lead by 0.2 s, up to 1 s:
//  BrandMeister passes bridged calls' bursts on as they come (2026-11-26:
//  15 % of TG 313136 calls broke up with a 0.3 s lead, under 3 % with 1 s).
//

import AVFoundation

private let audioLog = MyLogger(logger: "Audio")

final class AudioOutput {
	private let engine = AVAudioEngine()
	private let player = AVAudioPlayerNode()
	private let format = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: 8000,
									   channels: 1, interleaved: false)!
	private var running = false
	/// Playback gain in dB (a radio's volume control). Decoded AMBE speech
	/// typically sits around -40 dBFS.
	var gainDB: Double = 12
	/// 180 Hz high-pass at the front of the chain.
	var highPass = true
	private var hpf = Biquad.highPass(f0: 180, fs: 8000)
	/// -4 dB, one octave wide, at 250 Hz: the low-mid that muddies
	/// bass-heavy voices (on K0EHT's YSF audio 175-500 Hz sits 10-16 dB
	/// over 650-1250 Hz, against 2-13 dB for other talkers).
	var lowMidCut = false
	private var cut = Biquad.peaking(f0: 250, gainDB: -4, q: 1.4, fs: 8000)
	/// 3 kHz low-pass after it (4th-order Butterworth, 24 dB/octave): above
	/// 3 kHz the AMBE decoders render mostly harmonics, heard as buzz.
	var lowPass = false
	private var lpf = [Biquad.lowPass(f0: 3000, q: 0.5412, fs: 8000),
					   Biquad.lowPass(f0: 3000, q: 1.3066, fs: 8000)]
	/// Lead given to a talk spurt (or after an underrun), seconds.
	var prebuffer = 0.3
	var maxPrebuffer = 1.0
	/// When the queue last ran dry (render thread, under lock).
	private var dryAt: Date?
	/// Samples scheduled but not yet played; updated from the render thread.
	private var queued = 0
	private let lock = NSLock()

	func start() {
		guard !running else { return }
		engine.attach(player)
		engine.connect(player, to: engine.mainMixerNode, format: format)
		do {
			try engine.start()
			player.play()
			running = true
		} catch {
			audioLog.error(error, message: "output engine did not start")
		}
	}

	func stop() {
		guard running else { return }
		player.stop()
		lock.withLock { queued = 0; dryAt = nil }
		engine.stop()
		engine.detach(player)
		running = false
	}

	func play(_ pcm: [Int16]) {
		guard running, !pcm.isEmpty,
			  let buf = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(pcm.count))
		else { return }
		buf.frameLength = AVAudioFrameCount(pcm.count)
		let out = buf.floatChannelData![0]
		let g = Float(pow(10, gainDB / 20)) / 32768
		for i in 0..<pcm.count {
			var x = Float(pcm[i])
			if highPass {
				x = hpf.process(x)
			}
			if lowMidCut {
				x = cut.process(x)
			}
			if lowPass {
				x = lpf[1].process(lpf[0].process(x))
			}
			out[i] = max(-1, min(1, x * g))
		}
		let (empty, dry) = lock.withLock { (queued == 0, dryAt) }
		if empty {
			if let dry, Date.now.timeIntervalSince(dry) < 0.5, prebuffer < maxPrebuffer {
				prebuffer = min(maxPrebuffer, prebuffer + 0.2)
				audioLog.info("playback ran dry mid-transmission; lead now \(prebuffer) s")
			}
			schedule(silence: Int(prebuffer * format.sampleRate))
		}
		schedule(buf)
	}

	private func schedule(silence n: Int) {
		guard n > 0, let buf = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(n))
		else { return }
		buf.frameLength = AVAudioFrameCount(n)
		memset(buf.floatChannelData![0], 0, n * MemoryLayout<Float>.size)
		schedule(buf)
	}

	private func schedule(_ buf: AVAudioPCMBuffer) {
		let n = Int(buf.frameLength)
		lock.withLock { queued += n }
		player.scheduleBuffer(buf) { [weak self] in
			guard let self else { return }
			self.lock.withLock {
				self.queued = max(0, self.queued - n)   // stop() also completes buffers
				if self.queued == 0 { self.dryAt = .now }
			}
		}
	}
}

/// Second-order IIR section (RBJ audio-EQ cookbook), direct form I.
struct Biquad {
	private var b0: Float, b1: Float, b2: Float, a1: Float, a2: Float
	private var x1: Float = 0, x2: Float = 0, y1: Float = 0, y2: Float = 0

	/// Butterworth (Q = 1/sqrt 2) high-pass, -3 dB at f0, 12 dB/octave;
	/// two sections with Q 0.5412 and 1.3066 make a 4th-order Butterworth.
	static func highPass(f0: Double, q: Double = 1 / 2.0.squareRoot(), fs: Double) -> Biquad {
		let w = 2 * Double.pi * f0 / fs
		let c = cos(w), alpha = sin(w) / (2 * q)
		let a0 = 1 + alpha
		return Biquad(b0: Float((1 + c) / 2 / a0), b1: Float(-(1 + c) / a0), b2: Float((1 + c) / 2 / a0),
					  a1: Float(-2 * c / a0), a2: Float((1 - alpha) / a0))
	}

	/// Peaking EQ: gainDB at f0, bandwidth set by q.
	static func peaking(f0: Double, gainDB: Double, q: Double, fs: Double) -> Biquad {
		let a = pow(10, gainDB / 40), w = 2 * Double.pi * f0 / fs
		let c = cos(w), alpha = sin(w) / (2 * q)
		let a0 = 1 + alpha / a
		return Biquad(b0: Float((1 + alpha * a) / a0), b1: Float(-2 * c / a0), b2: Float((1 - alpha * a) / a0),
					  a1: Float(-2 * c / a0), a2: Float((1 - alpha / a) / a0))
	}

	/// Low-pass, -3 dB at f0 for Q = 1/sqrt 2; two sections with Q 0.5412
	/// and 1.3066 make a 4th-order Butterworth.
	static func lowPass(f0: Double, q: Double, fs: Double) -> Biquad {
		let w = 2 * Double.pi * f0 / fs
		let c = cos(w), alpha = sin(w) / (2 * q)
		let a0 = 1 + alpha
		return Biquad(b0: Float((1 - c) / 2 / a0), b1: Float((1 - c) / a0), b2: Float((1 - c) / 2 / a0),
					  a1: Float(-2 * c / a0), a2: Float((1 - alpha) / a0))
	}

	private init(b0: Float, b1: Float, b2: Float, a1: Float, a2: Float) {
		self.b0 = b0; self.b1 = b1; self.b2 = b2; self.a1 = a1; self.a2 = a2
	}

	/// Response in dB at f.
	func gainDB(at f: Double, fs: Double) -> Double {
		let w = 2 * Double.pi * f / fs
		let c1 = cos(w), s1 = sin(w), c2 = cos(2 * w), s2 = sin(2 * w)
		let nr = Double(b0) + Double(b1) * c1 + Double(b2) * c2, ni = -Double(b1) * s1 - Double(b2) * s2
		let dr = 1 + Double(a1) * c1 + Double(a2) * c2, di = -Double(a1) * s1 - Double(a2) * s2
		return 10 * log10((nr * nr + ni * ni) / (dr * dr + di * di))
	}

	/// Takes other's coefficients and keeps this filter's state, so a
	/// small change does not click.
	mutating func retune(to other: Biquad) {
		b0 = other.b0; b1 = other.b1; b2 = other.b2; a1 = other.a1; a2 = other.a2
	}

	mutating func process(_ x: Float) -> Float {
		let y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
		x2 = x1; x1 = x
		y2 = y1; y1 = y
		return y
	}
}
