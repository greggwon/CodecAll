//
//  SourceConnection.swift
//  CodecAll
//
//  Live connection state for each CodecSource, shared by all views.
//

import Foundation
import Observation
import SwiftData

private let connLog = MyLogger(logger: "Connection")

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
	/// Playback gain, dB.
	var outputGainDB: Double = 12 {
		didSet { audio.gainDB = outputGainDB }
	}
	/// 180 Hz high-pass on playback.
	var outputHighPass = true {
		didSet { audio.highPass = outputHighPass }
	}
	/// 250 Hz cut on playback.
	var outputLowMidCut = false {
		didSet { audio.lowMidCut = outputLowMidCut }
	}
	/// 3 kHz low-pass on playback.
	var outputLowPass = false {
		didSet { audio.lowPass = outputLowPass }
	}
	/// The current transmission is our own (from MSeven); not played.
	private(set) var talkerIgnored = false
	/// After our own transmission from here, the next one in our callsign
	/// starting before this time is a parrot (echo test) playing it back,
	/// and is played.
	@ObservationIgnored private var echoUntil: Date?
	/// Longest wait for a parrot's playback.
	static let echoWindow: TimeInterval = 30
	private(set) var ignoredFrames = 0
	private(set) var transmitting = false
	private(set) var txFrames = 0
	private(set) var txError: String?
	/// MicAGC's advice on the last transmission (too soft, noisy).
	private(set) var txAdvice: String?
	/// Microphone level before gain, and the AGC gain, while transmitting.
	private(set) var micLevelDBFS: Double = -90
	private(set) var micGainDB: Double = 0
	/// The AGC is holding the microphone down now.
	private(set) var micLimiting = false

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
		} else if let ds = src as? DSTARSource {
			guard let module = ds.module.uppercased().first, module.isLetter else {
				status = .failed("Enter a module letter (A-Z)")
				return
			}
			link = DStarLink(host: src.host, port: src.port, callsign: item.user,
							 reflector: src.codecId.sourceId.trimmingCharacters(in: .whitespaces), module: module)
		} else if let nx = src as? NXDNSource {
			guard let tg = UInt16(src.codecId.sourceId.trimmingCharacters(in: .whitespaces)) else {
				status = .failed("Enter a valid NXDN talkgroup (1-65535)")
				return
			}
			link = NXDNLink(host: src.host, port: src.port, callsign: item.user, talkgroup: tg,
							source: UInt16(clamping: nx.radioID))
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
		connLog.info("\(item.name): connecting to \(src.host):\(src.port) as \(item.user)")
		audio.start()
		link.start()
	}

	func disconnect() {
		if link != nil {
			connLog.info("disconnect requested")
		}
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
		txAdvice = nil
		txFrames = 0
		transmitting = true
		connLog.info("transmit started")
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
				self.micLimiting = agc.isLimiting
			}
		}
		mic.start { [weak self] problem in
			guard let self, let problem else { return }
			connLog.warning("microphone: \(problem)")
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
		// The microphone first delivers what its AGC look-ahead still holds
		// (260 ms), while transmitting is still on.
		mic?.stop()
		txAdvice = mic?.agc.advice
		if let txAdvice {
			connLog.info("mic: \(txAdvice)")
		}
		transmitting = false
		micLimiting = false
		connLog.info("transmit ended after \(txFrames) frames")
		echoUntil = Date.now + Self.echoWindow
		txTimer?.invalidate()
		txTimer = nil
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
			connLog.info("linked: \(what)")
			status = .connected(what)
		case .failed(let why):
			connLog.warning("connection failed: \(why)")
			stopTransmit()
			link = nil
			stopAudio()
			talker = nil
			status = .failed(why)
		case .talker(let who):
			connLog.fine(who.map { "talker: \($0)" } ?? "talker ended")
			talker = who
			talkerIgnored = who.map(isIgnoredTalker) ?? false
			if talkerIgnored, let until = echoUntil, Date.now < until {
				connLog.info("playing our own transmission back (echo/parrot)")
				talkerIgnored = false
				echoUntil = nil
			}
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
///
/// Keyed by the model object, not persistentModelID: a newly inserted
/// item's ID is temporary and changes when SwiftData first saves, which
/// left a playing connection that no view could reach.
@Observable
final class ConnectionStore {
	@ObservationIgnored private var connections: [ObjectIdentifier: SourceConnection] = [:]

	func connection(for item: CodecSource) -> SourceConnection {
		if let c = connections[ObjectIdentifier(item)] {
			return c
		}
		let c = SourceConnection()
		connections[ObjectIdentifier(item)] = c
		return c
	}

	/// Connects one source, closing every other connection first, so only
	/// one source plays at a time.
	func connect(_ item: CodecSource) {
		let c = connection(for: item)
		for other in connections.values where other !== c && other.isActive {
			other.disconnect()
		}
		c.connect(item)
	}

	/// Disconnects and forgets a source that is being deleted.
	func remove(_ item: CodecSource) {
		connections.removeValue(forKey: ObjectIdentifier(item))?.disconnect()
	}
}
