//
//  AudioOutput.swift
//  CodecAll
//
//  Plays decoded 8 kHz mono PCM through the default output device.
//

import AVFoundation

final class AudioOutput {
	private let engine = AVAudioEngine()
	private let player = AVAudioPlayerNode()
	private let format = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: 8000,
									   channels: 1, interleaved: false)!
	private var running = false

	func start() {
		guard !running else { return }
		engine.attach(player)
		engine.connect(player, to: engine.mainMixerNode, format: format)
		do {
			try engine.start()
			player.play()
			running = true
		} catch {
			print("AudioOutput: \(error)")
		}
	}

	func stop() {
		guard running else { return }
		player.stop()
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
		for i in 0..<pcm.count {
			out[i] = Float(pcm[i]) / 32768
		}
		player.scheduleBuffer(buf)
	}
}
