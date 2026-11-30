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
		/// The talker's radio ID (DMR, NXDN) and, once looked up, its
		/// registration.
		var radioID: RadioID? = nil
		var user: RadioUser? = nil

		/// The description with the callsign and name in front, once known.
		var display: String { SourceConnection.describe(who, user) }
	}

	private(set) var status = Status.disconnected
	/// While connecting: the link's current step, if it reports one.
	private(set) var progress: String?
	private(set) var talker: String?
	/// The current talker's radio ID (DMR, NXDN), and its radioid.net
	/// registration once looked up.
	private(set) var talkerID: RadioID?
	private(set) var talkerUser: RadioUser?
	/// talker with the callsign and name in front, once known.
	var talkerDisplay: String? { talker.map { Self.describe($0, talkerUser) } }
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
	/// Microphone 200 Hz high-pass and 350 Hz cut (AudioInput).
	var txHighPass = true
	var txLowMidCut = true
	var txVoiceEQ = true
	/// Apple voice processing on the microphone (AudioInput).
	var txVoiceProcessing = false
	/// Compressor after the input level (AudioInput); off: the target
	/// app's own chain compresses.
	var txCompressor = false
	/// Save each transmission's encoder input as a WAV in
	/// the app's Documents folder.
	var recordTransmissions = false
	/// Save everything received while connected (raw frames and talker
	/// changes) to "<name> <time> RX.rxc" in the app's Documents folder.
	var recordReceived = false
	@ObservationIgnored private var rxRecorder: ReceiveRecorder?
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
	/// Microphone speech level, and its input level setting (dB; nil when
	/// the device has no control), while transmitting.
	private(set) var micLevelDBFS: Double = -90
	private(set) var micInputDB: Double?
	/// Compressor gain reduction now, dB (nil when off).
	private(set) var micCompDB: Double?
	/// Spectrum of the last transmission or echo test's encoder input,
	/// refreshed every 100 ms while the microphone runs.
	private(set) var micSpectrum: SpectrumSnapshot?
	/// The AGC turned the microphone input down within the last second.
	private(set) var micLimiting = false
	/// Echo test recording (button held), and playing back.
	private(set) var echoTesting = false
	private(set) var echoPlaying = false
	@ObservationIgnored private var echoPCM: [Int16] = []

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

	/// What the engine still needs before it can transmit.
	var txNeeds: String? { engine?.canTransmit == true ? nil : engine?.txNeeds }

	var isActive: Bool {
		switch status {
		case .connecting, .connected: return true
		default: return false
		}
	}

	func connect(_ item: CodecSource) {
		guard !isActive, let src = item.src else { return }
		guard let engine = src.makeEngine() else {
			status = .failed("No frame engine for \(src.codecId.codec.rawValue.uppercased()) yet")
			return
		}
		guard let decoder = VoiceDecoder(mode: engine.vocoderMode) else {
			status = .failed("The vocals library was built without the \(engine.vocoderMode) mode")
			return
		}
		// The transport comes from the connection details.
		let link: Link
		switch src.codecId.codec {
		case .dmr:
			guard let id = UInt32(src.codecId.sourceId.trimmingCharacters(in: .whitespaces)), id > 0 else {
				status = .failed("Enter a valid DMR ID")
				return
			}
			if src.port == DMRPreset.bmTerminalPort {
				link = BMTerminalLink(host: src.host, port: src.port, id: id, password: item.creds,
									  talkgroup: UInt32(clamping: src.talkgroup))
			} else {
				link = DMRLink(host: src.host, port: src.port, id: id, password: item.creds,
							   callsign: item.user, talkgroup: UInt32(clamping: src.talkgroup))
			}
		case .dstar:
			guard let module = src.module.uppercased().first, module.isLetter else {
				status = .failed("Enter a module letter (A-Z)")
				return
			}
			link = DStarLink(host: src.host, port: src.port, callsign: item.user,
							 reflector: src.codecId.sourceId.trimmingCharacters(in: .whitespaces), module: module)
		case .nxdn:
			guard let tg = UInt16(src.codecId.sourceId.trimmingCharacters(in: .whitespaces)) else {
				status = .failed("Enter a valid NXDN talkgroup (1-65535)")
				return
			}
			link = NXDNLink(host: src.host, port: src.port, callsign: item.user, talkgroup: tg,
							source: UInt16(clamping: src.radioID))
		case .p25:
			link = P25Link(host: src.host, port: src.port, callsign: item.user)
		case .echolink:
			link = EchoLinkLink(account: EchoLinkAccount(item)!,
								destination: src.codecId.sourceId)
		default:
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
		talkerID = nil
		status = .connecting
		progress = nil
		connLog.info("\(item.name): connecting to \(src.host):\(src.port) as \(item.user)")
		if recordReceived {
			rxRecorder = ReceiveRecorder(name: item.name, mode: engine.vocoderMode)
		}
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
		talkerID = nil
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
	/// "W5GGW Gregg · ID 3219103 → TG 313136".
	static func describe(_ who: String, _ user: RadioUser?) -> String {
		guard let user else { return who }
		return "\(user.callsign)\(user.name.isEmpty ? "" : " " + user.name) · \(who)"
	}

	private func lookUp(_ rid: RadioID) {
		RadioIDDirectory.shared.lookup(rid) { [weak self] user in
			guard let self, let user else { return }
			if talkerID == rid {
				talkerUser = user
			}
			for i in lastHeard.indices where lastHeard[i].radioID == rid && lastHeard[i].user == nil {
				lastHeard[i].user = user
			}
		}
	}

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
		guard canTransmit, !transmitting, !echoTesting, let engine, let link,
			  let encoder = VoiceEncoder(mode: engine.vocoderMode) else { return }
		let mic = makeMic(item, frameSamples: encoder.frameSamples, label: "TX")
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
			self.showMic()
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

	/// Microphone with this source's settings; recorded as
	/// "<label> <time> <MODE>.wav" when recording is on.
	private func makeMic(_ item: CodecSource, frameSamples: Int, label: String) -> AudioInput {
		let mic = AudioInput(frameSamples: frameSamples)
		mic.highPass = txHighPass
		mic.lowMidCut = txLowMidCut
		mic.voiceEQ = txVoiceEQ
		mic.voiceProcessing = txVoiceProcessing
		mic.compress = txCompressor
		if recordTransmissions,
		   let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first {
			let stamp = Date.now.formatted(.iso8601.year().month().day().dateSeparator(.dash)
				.time(includingFractionalSeconds: false).timeSeparator(.omitted))
			let mode = item.src?.codecId.codec.rawValue.uppercased() ?? "TX"
			mic.recordURL = docs.appendingPathComponent("\(label) \(stamp) \(mode).wav")
		}
		return mic
	}

	/// Level, input setting and limiting from the microphone's AGC.
	private func showMic() {
		guard let agc = mic?.agc else { return }
		micLevelDBFS = agc.levelDBFS
		micInputDB = agc.range == nil ? nil : agc.inputDB
		micLimiting = agc.isLimiting
		micCompDB = mic?.compress == true ? mic?.comp.reductionDB : nil
		if txFrames % 5 == 0, let s = mic?.spectrum {
			micSpectrum = SpectrumSnapshot(live: s.live, speech: s.speech, noise: s.noise, speechHops: s.speechHops)
		}
	}

	// MARK: Echo test

	/// Hold to record: microphone -> this source's vocoder encoder ->
	/// decoder, kept; on release it plays back through a separate output
	/// with the playback settings. Nothing goes to the network, so it
	/// works connected or not, and tests the microphone, the AGC and the2Q123WS
	/// vocoder with no reflector in the way.
	func startEchoTest(_ item: CodecSource) {
		guard !transmitting, mic == nil, let src = item.src,
			  let mode = src.makeEngine()?.vocoderMode,
			  let encoder = VoiceEncoder(mode: mode), let decoder = VoiceDecoder(mode: mode) else { return }
		let mic = makeMic(item, frameSamples: encoder.frameSamples, label: "ECHO")
		self.mic = mic
		echoPCM = []
		txError = nil
		txAdvice = nil
		txFrames = 0
		echoTesting = true
		connLog.info("echo test started (\(mode))")
		mic.onFrame = { [weak self] pcm in
			guard let self, self.echoTesting else { return }
			self.echoPCM += decoder.decode(encoder.encode(pcm)).pcm
			self.txFrames += 1
			self.showMic()
		}
		mic.start { [weak self] problem in
			guard let self, let problem else { return }
			connLog.warning("microphone: \(problem)")
			self.txError = problem
			self.stopEchoTest()
		}
		txTimer = Timer.scheduledTimer(withTimeInterval: Self.txTimeout, repeats: false) { [weak self] _ in
			MainActor.assumeIsolated { self?.stopEchoTest() }
		}
	}

	/// Released: play back what was recorded.
	func stopEchoTest() {
		guard echoTesting else { return }
		mic?.stop()
		txAdvice = mic?.agc.advice
		if let txAdvice {
			connLog.info("mic: \(txAdvice)")
		}
		echoTesting = false
		micLimiting = false
		mic = nil
		txTimer?.invalidate()
		txTimer = nil
		let pcm = echoPCM
		echoPCM = []
		connLog.info("echo test: playing back \(txFrames) frames")
		guard !pcm.isEmpty else { return }
		let out = AudioOutput()
		out.gainDB = outputGainDB
		out.highPass = outputHighPass
		out.lowMidCut = outputLowMidCut
		out.lowPass = outputLowPass
		out.start()
		echoPlaying = true
		out.play(pcm)
		// Keep the output alive until it has played.
		DispatchQueue.main.asyncAfter(deadline: .now() + Double(pcm.count) / 8000 + out.prebuffer + 0.3) { [weak self] in
			out.stop()
			self?.echoPlaying = false
		}
	}

	/// PTT released: flush and send the terminator.
	func stopTransmit() {
		guard transmitting else { return }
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
		rxRecorder?.close()
		rxRecorder = nil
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
		case .progress(let what):
			connLog.info("connecting: \(what)")
			progress = what
		case .failed(let why):
			connLog.warning("connection failed: \(why)")
			stopTransmit()
			link = nil
			stopAudio()
			talker = nil
			talkerID = nil
			status = .failed(why)
		case .talker(let who, let radioID):
			connLog.fine(who.map { "talker: \($0)" } ?? "talker ended")
			rxRecorder?.talker(who)
			talker = who
			talkerID = who == nil ? nil : radioID
			talkerUser = radioID.flatMap(RadioIDDirectory.shared.cached)
			talkerIgnored = who.map(isIgnoredTalker) ?? false
			if talkerIgnored, let until = echoUntil, Date.now < until {
				connLog.info("playing our own transmission back (echo/parrot)")
				talkerIgnored = false
				echoUntil = nil
			}
			if let who {
				lastHeard.insert(Heard(who: who, at: .now, radioID: radioID, user: talkerUser), at: 0)
				if lastHeard.count > 20 {
					lastHeard.removeLast()
				}
				if let radioID {
					lookUp(radioID)
				}
			}
		case .packet:
			packets += 1
		case .frame(let frame, let info):
			radioFrames += 1
			rxRecorder?.frame(frame, info: info)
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

/// Receive capture for offline analysis. File: "RXC1" + mode name (NUL-terminated, e.g. "gsm", "imbe"), then
/// records of uint64 microseconds since connect and uint16 length (both
/// little-endian), a type byte, and the body:
///   type 0  frame: info byte + the link's raw frame (for EchoLink the RTP
///           payload, 4 GSM frames of 33 bytes; for P25 the whole record)
///   type 1  talker: UTF-8 description, empty when the transmission ended
final class ReceiveRecorder {
	private let file: FileHandle
	private let start = Date.now
	let url: URL

	init?(name: String, mode: String) {
		guard let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first else { return nil }
		let stamp = Date.now.formatted(.iso8601.year().month().day().dateSeparator(.dash)
			.time(includingFractionalSeconds: false).timeSeparator(.omitted))
		url = docs.appendingPathComponent("\(name) \(stamp) RX.rxc")
		guard FileManager.default.createFile(atPath: url.path, contents: Data(Array("RXC1".utf8) + Array(mode.utf8) + [0])),
			  let h = try? FileHandle(forWritingTo: url) else {
			connLog.warning("could not create \(url.lastPathComponent)")
			return nil
		}
		h.seekToEndOfFile()
		file = h
		connLog.info("recording received traffic to \(url.lastPathComponent)")
	}

	func frame(_ bytes: [UInt8], info: UInt8) { write(0, [info] + bytes) }
	func talker(_ who: String?) { write(1, Array((who ?? "").utf8)) }

	func close() {
		try? file.close()
		connLog.info("recorded \(url.lastPathComponent)")
	}

	private func write(_ type: UInt8, _ body: [UInt8]) {
		let us = UInt64(max(0, Date.now.timeIntervalSince(start)) * 1e6)
		let n = UInt16(min(body.count + 1, Int(UInt16.max)))
		var rec = (0..<8).map { UInt8(truncatingIfNeeded: us >> (8 * $0)) }
		rec += [UInt8(n & 0xFF), UInt8(n >> 8), type]
		rec += body.prefix(Int(n) - 1)
		file.write(Data(rec))
	}
}
