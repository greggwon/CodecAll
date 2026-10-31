//
//  SourceConnection.swift
//  CodecAll
//
//  Live connection state for each CodecSource, shared by all views.
//

import Foundation
import Observation
import SwiftData

@Observable
final class SourceConnection {
	enum Status: Equatable {
		case disconnected
		case connecting
		case connected(String)
		case failed(String)
	}

	struct Heard: Identifiable {
		let id = UUID()
		let who: String
		let at: Date
	}

	private(set) var status = Status.disconnected
	private(set) var talker: String?
	private(set) var lastHeard: [Heard] = []
	private(set) var packets = 0
	private(set) var radioFrames = 0
	private(set) var rejectedFrames = 0
	private(set) var decodedFrames = 0
	private(set) var concealedFrames = 0
	/// Why voice from this source cannot be heard yet, if it cannot.
	private(set) var voiceNote: String?
	var muted = false
	/// The current transmission is our own (from MSeven); not played.
	private(set) var talkerIgnored = false
	private(set) var ignoredFrames = 0
	private(set) var transmitting = false
	private(set) var txFrames = 0
	private(set) var txError: String?
	/// Microphone level before gain, and the AGC gain, while transmitting.
	private(set) var micLevelDBFS: Double = -90
	private(set) var micGainDB: Double = 0

	@ObservationIgnored private var link: Link?
	@ObservationIgnored private let audio = AudioOutput()
	@ObservationIgnored private var engine: FrameEngine?
	@ObservationIgnored private var decoder: VoiceDecoder?
	@ObservationIgnored private var mic: AudioInput?
	@ObservationIgnored private var encoder: VoiceEncoder?
	@ObservationIgnored private var txTimer: Timer?

	/// Longest transmission before PTT is released automatically.
	static let txTimeout: TimeInterval = 180

	var canTransmit: Bool {
		if case .connected = status, engine?.canTransmit == true {
			return true
		}
		return false
	}

	var isActive: Bool {
		switch status {
		case .connecting, .connected: return true
		default: return false
		}
	}

	func connect(_ item: CodecSource) {
		guard !isActive, let src = item.src else { return }
		guard let engine = (src as? EngineProviding)?.makeEngine() else {
			status = .failed("No frame engine for \(src.codecId.codec.rawValue.uppercased()) yet")
			return
		}
		guard let decoder = VoiceDecoder(mode: engine.vocoderMode) else {
			status = .failed("The vocals library was built without the \(engine.vocoderMode) mode")
			return
		}
		// The transport comes from the connection details.
		let link: Link
		if let dmr = src as? DMRSource {
			guard let id = UInt32(src.codecId.sourceId.trimmingCharacters(in: .whitespaces)), id > 0 else {
				status = .failed("Enter a valid DMR ID")
				return
			}
			link = DMRLink(host: src.host, port: src.port, id: id, password: item.creds,
						   callsign: item.user, talkgroup: UInt32(clamping: dmr.talkgroup))
		} else if src is NXDNSource {
			guard let tg = UInt16(src.codecId.sourceId.trimmingCharacters(in: .whitespaces)) else {
				status = .failed("Enter a valid NXDN talkgroup (1-65535)")
				return
			}
			link = NXDNLink(host: src.host, port: src.port, callsign: item.user, talkgroup: tg)
		} else {
			link = YSFLink(host: src.host, port: src.port, callsign: item.user)
		}
		self.engine = engine
		self.decoder = decoder
		voiceNote = engine.note
		link.onEvent = { [weak self] event in self?.handle(event) }
		self.link = link
		packets = 0
		radioFrames = 0
		rejectedFrames = 0
		decodedFrames = 0
		concealedFrames = 0
		talker = nil
		status = .connecting
		audio.start()
		link.start()
	}

	func disconnect() {
		stopTransmit()
		link?.stop()
		link = nil
		stopAudio()
		talker = nil
		status = .disconnected
	}

	// MARK: Own transmissions

	/// Our own DMR ID: its transmissions are not played.
	func isIgnored(dmrid: Int64) -> Bool {
		dmrid == 3219103
	}

	/// Our own callsign: its transmissions are not played.
	func isIgnored(callsign: String) -> Bool {
		callsign == "W5GGW"
	}

	/// Talker text from the links: "CALL", "CALL via GATEWAY" (YSF) or
	/// "ID n → TG m" (DMR).
	private func isIgnoredTalker(_ who: String) -> Bool {
		if who.hasPrefix("ID "), let id = Int64(who.dropFirst(3).prefix { $0.isNumber }) {
			return isIgnored(dmrid: id)
		}
		let source = who.uppercased().components(separatedBy: " VIA ")[0]
		let base = source.prefix { $0.isLetter || $0.isNumber }      // drop -7, /M
		return isIgnored(callsign: String(base))
	}

	// MARK: TX

	/// PTT pressed: header frames out, then microphone -> encoder -> engine
	/// -> link until stopTransmit().
	func startTransmit(_ item: CodecSource) {
		guard canTransmit, !transmitting, let engine, let link,
			  let encoder = VoiceEncoder(mode: engine.vocoderMode) else { return }
		let mic = AudioInput(frameSamples: encoder.frameSamples)
		self.encoder = encoder
		self.mic = mic
		txError = nil
		txFrames = 0
		transmitting = true
		let id = UInt32(item.src?.codecId.sourceId.trimmingCharacters(in: .whitespaces) ?? "") ?? 0
		for f in engine.beginTransmission(TxIdentity(callsign: item.user, id: id)) {
			link.send(f)
		}
		mic.onFrame = { [weak self] pcm in
			guard let self, self.transmitting, let engine = self.engine, let link = self.link,
				  let encoder = self.encoder else { return }
			for f in engine.encode(encoder.encode(pcm)) {
				link.send(f)
			}
			self.txFrames += 1
			if let agc = self.mic?.agc {
				self.micLevelDBFS = agc.levelDBFS
				self.micGainDB = agc.gainDB
			}
		}
		mic.start { [weak self] problem in
			guard let self, let problem else { return }
			self.txError = problem
			self.stopTransmit()
		}
		txTimer = Timer.scheduledTimer(withTimeInterval: Self.txTimeout, repeats: false) { [weak self] _ in
			MainActor.assumeIsolated { self?.stopTransmit() }
		}
	}

	/// PTT released: flush and send the terminator.
	func stopTransmit() {
		guard transmitting else { return }
		transmitting = false
		txTimer?.invalidate()
		txTimer = nil
		mic?.stop()
		mic = nil
		encoder = nil
		if let engine, let link {
			for f in engine.endTransmission() {
				link.send(f)
			}
		}
	}

	private func stopAudio() {
		audio.stop()
		engine = nil
		decoder = nil
		voiceNote = nil
	}

	/// Plays two seconds of a 1 kHz tone through the half-rate encoder and
	/// decoder, to check the playout path without a network.
	func playTestTone() {
		guard let enc = VoiceEncoder(mode: "hr"), let dec = VoiceDecoder(mode: "hr") else { return }
		let test = AudioOutput()
		test.start()
		var t = 0
		for _ in 0..<100 {
			var pcm = [Int16](repeating: 0, count: enc.frameSamples)
			for i in 0..<pcm.count {
				pcm[i] = Int16(8000 * sin(2 * Double.pi * 1000 * Double(t) / 8000))
				t += 1
			}
			test.play(dec.decode(enc.encode(pcm)).pcm)
		}
		// Keep the engine alive until the buffers have played.
		DispatchQueue.main.asyncAfter(deadline: .now() + 2.5) { test.stop() }
	}

	private func handle(_ event: LinkEvent) {
		switch event {
		case .linked(let what):
			status = .connected(what)
		case .failed(let why):
			stopTransmit()
			link = nil
			stopAudio()
			talker = nil
			status = .failed(why)
		case .talker(let who):
			talker = who
			talkerIgnored = who.map(isIgnoredTalker) ?? false
			if let who {
				lastHeard.insert(Heard(who: who, at: .now), at: 0)
				if lastHeard.count > 20 {
					lastHeard.removeLast()
				}
			}
		case .packet:
			packets += 1
		case .frame(let frame, let info):
			radioFrames += 1
			if talkerIgnored {
				ignoredFrames += 1
				return
			}
			guard let engine, let decoder else { return }
			for bits in engine.process(frame, info: info) {
				let (pcm, concealed) = decoder.decode(bits)
				decodedFrames += 1
				if concealed {
					concealedFrames += 1
				}
				if !muted {
					audio.play(pcm)
				}
			}
			rejectedFrames = engine.rejectedFrames
			voiceNote = engine.note
		}
	}
}

/// One SourceConnection per CodecSource, created on first use.
@Observable
final class ConnectionStore {
	@ObservationIgnored private var connections: [PersistentIdentifier: SourceConnection] = [:]

	func connection(for item: CodecSource) -> SourceConnection {
		if let c = connections[item.persistentModelID] {
			return c
		}
		let c = SourceConnection()
		connections[item.persistentModelID] = c
		return c
	}

	/// Disconnects and forgets a source that is being deleted.
	func remove(_ item: CodecSource) {
		connections.removeValue(forKey: item.persistentModelID)?.disconnect()
	}
}
