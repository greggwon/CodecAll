//
//  Links.swift
//  CodecAll
//
//  Network transports. Each one logs in, keeps the session alive, hands
//  over raw radio frames and, where supported, sends the radio frames a
//  FrameEngine produces for transmission. Coding them is the engine's job.
//
//  YSF reflector (UDP, port 42000):
//    client -> reflector  "YSFP" + callsign(10)  poll, every 5 s
//                         "YSFU" + callsign(10)  unlink
//    reflector -> client  "YSFP" + name          poll reply
//                         "YSFD" + gateway(10) + source(10) + destination(10)
//                         + 1 byte (bit 0: end of transmission)
//                         + 120-byte radio frame                (155 bytes)
//
//  DMR Homebrew/MMDVM hotspot protocol (UDP, port 62031):
//    RPTL id -> RPTACK salt; RPTK id sha256(salt|password) -> RPTACK;
//    RPTC id config -> RPTACK; RPTO id options -> RPTACK; RPTPING / MSTPONG.
//    DMRD: "DMRD", seq(1), src(3), dst(3), repeater(4), flags(1), stream(4),
//    33-byte DMR burst.
//

import CryptoKit
import Foundation
import Network

enum LinkEvent {
	/// Session is up (the far end answered).
	case linked(String)
	case failed(String)
	/// A transmission started (talker description) or ended (nil).
	case talker(String?)
	/// One packet received (any kind).
	case packet
	/// One raw radio frame for the codec's FrameEngine; info carries
	/// transport-specific flags (DMRD flags byte for DMR, 0 for YSF).
	case frame([UInt8], info: UInt8)
}

protocol Link: AnyObject {
	var onEvent: (LinkEvent) -> Void { get set }
	func start()
	func stop()
	/// Sends one radio frame from the FrameEngine (TX).
	func send(_ frame: RadioFrame)
}

/// Receive-only transports ignore TX frames.
extension Link {
	func send(_ frame: RadioFrame) {}
}

/// UDP plumbing shared by the links: connection, receive loop, periodic
/// timer and a no-reply timeout. Everything runs on the main queue.
class UDPLink {
	var onEvent: (LinkEvent) -> Void = { _ in }
	private let conn: NWConnection
	private var timer: Timer?
	private var lastRx = Date.now
	private var stopped = false
	var timeout: TimeInterval = 30

	init(host: String, port: Int) {
		conn = NWConnection(host: NWEndpoint.Host(host),
							port: NWEndpoint.Port(rawValue: UInt16(clamping: port)) ?? 42000,
							using: .udp)
	}

	func start() {
		conn.stateUpdateHandler = { [weak self] state in
			MainActor.assumeIsolated {
				guard let self else { return }
				switch state {
				case .ready:
					self.lastRx = Date.now
					self.didStart()
				case .failed(let err):
					self.fail("Network error: \(err.localizedDescription)")
				default:
					break
				}
			}
		}
		conn.start(queue: .main)
		receive()
		timer = Timer.scheduledTimer(withTimeInterval: 5, repeats: true) { [weak self] _ in
			MainActor.assumeIsolated {
				guard let self else { return }
				if Date.now.timeIntervalSince(self.lastRx) > self.timeout {
					self.fail("No reply for \(Int(self.timeout)) s")
				} else {
					self.tick()
				}
			}
		}
	}

	func stop() {
		guard !stopped else { return }
		willStop()
		stopped = true
		timer?.invalidate()
		timer = nil
		conn.cancel()
	}

	func send(_ data: Data) {
		conn.send(content: data, completion: .contentProcessed { _ in })
	}

	func fail(_ why: String) {
		guard !stopped else { return }
		stop()
		onEvent(.failed(why))
	}

	private func receive() {
		conn.receiveMessage { [weak self] data, _, _, error in
			MainActor.assumeIsolated {
				guard let self, !self.stopped else { return }
				if let data, !data.isEmpty {
					self.lastRx = Date.now
					self.onEvent(.packet)
					self.received([UInt8](data))
				}
				if error == nil {
					self.receive()
				}
			}
		}
	}

	// Overridden by the protocols.
	func didStart() {}
	func tick() {}
	func willStop() {}
	func received(_ b: [UInt8]) {}
}

// MARK: - YSF

final class YSFLink: UDPLink, Link {
	private let call10: [UInt8]
	private var linked = false
	private var talker: [UInt8]?
	private var txCounter = 0

	init(host: String, port: Int, callsign: String) {
		call10 = Array(callsign.uppercased().utf8.prefix(10)) + Array(repeating: 0x20, count: max(0, 10 - callsign.utf8.count))
		super.init(host: host, port: port)
	}

	private func sendTag(_ tag: String) {
		send(Data(tag.utf8) + Data(call10))
	}

	override func didStart() { sendTag("YSFP") }
	override func tick() { sendTag("YSFP") }
	override func willStop() { sendTag("YSFU") }

	/// "YSFD" + gateway + source + destination + (counter << 1 | end) + frame.
	func send(_ frame: RadioFrame) {
		let end = frame.info & RadioFrame.endOfTransmission
		var p = Array("YSFD".utf8) + call10 + call10 + Array("ALL       ".utf8)
		p.append(UInt8((txCounter & 0x7F) << 1) | end)
		p += frame.bytes
		send(Data(p))
		txCounter = end != 0 ? 0 : txCounter + 1
	}

	override func received(_ b: [UInt8]) {
		guard b.count >= 4 else { return }
		let tag = String(decoding: b[0..<4], as: UTF8.self)
		if tag == "YSFP" {
			if !linked {
				linked = true
				let name = String(decoding: b[4...], as: UTF8.self).trimmingCharacters(in: .whitespaces)
				onEvent(.linked("Linked to \(name.isEmpty ? "reflector" : name)"))
			}
		} else if tag == "YSFD", b.count == 155 {
			let src = Array(b[14..<24])
			if talker != src {
				talker = src
				let s = String(decoding: src, as: UTF8.self).trimmingCharacters(in: .whitespaces)
				let gw = String(decoding: b[4..<14], as: UTF8.self).trimmingCharacters(in: .whitespaces)
				onEvent(.talker(gw.isEmpty || gw == s ? s : "\(s) via \(gw)"))
			}
			onEvent(.frame(Array(b[35..<155]), info: 0))
			if b[34] & 1 != 0 {
				talker = nil
				onEvent(.talker(nil))
			}
		}
	}
}

// MARK: - NXDN

/// NXDN reflector (UDP, port 41400):
///   client -> reflector  "NXDNP" + callsign(10) + talkgroup(2, big-endian)
///                        every 5 s; "NXDNU" + same on exit
///   reflector -> client  "NXDNP" ... poll reply
///                        "NXDND" + source(2) + destination(2) + flags(1)
///                        + 33-byte frame                     (43 bytes)
///   flags: 0x01 voice, 0x04 header, 0x08 terminator (as observed).
final class NXDNLink: UDPLink, Link {
	private let poll: [UInt8]
	private var linked = false
	private var source: Int?

	init(host: String, port: Int, callsign: String, talkgroup: UInt16) {
		let call = Array(callsign.uppercased().utf8.prefix(10))
		poll = call + Array(repeating: 0x20, count: 10 - call.count)
			+ [UInt8(talkgroup >> 8), UInt8(talkgroup & 0xFF)]
		super.init(host: host, port: port)
	}

	private func sendTag(_ tag: String) {
		send(Data(tag.utf8) + Data(poll))
	}

	override func didStart() { sendTag("NXDNP") }
	override func tick() { sendTag("NXDNP") }
	override func willStop() { sendTag("NXDNU") }

	override func received(_ b: [UInt8]) {
		guard b.count >= 5 else { return }
		let tag = String(decoding: b[0..<5], as: UTF8.self)
		if tag == "NXDNP" {
			if !linked {
				linked = true
				onEvent(.linked("Linked to talkgroup"))
			}
		} else if tag == "NXDND", b.count == 43 {
			let src = Int(b[5]) << 8 | Int(b[6])
			if source != src {
				source = src
				onEvent(.talker("NXDN ID \(src)"))
			}
			onEvent(.frame(Array(b[10..<43]), info: b[9]))
			if b[9] & 0x08 != 0 {
				source = nil
				onEvent(.talker(nil))
			}
		}
	}
}

// MARK: - DMR

final class DMRLink: UDPLink, Link {
	private enum State { case login, auth, config, options, running }
	private var state = State.login
	private let id: UInt32
	private let password: String
	private let callsign: String
	private let talkgroup: UInt32
	private var stream: UInt32 = 0

	init(host: String, port: Int, id: UInt32, password: String, callsign: String, talkgroup: UInt32) {
		self.id = id
		self.password = password
		self.callsign = callsign.uppercased()
		self.talkgroup = talkgroup
		super.init(host: host, port: port)
	}

	private func sendCmd(_ tag: String, _ payload: [UInt8] = []) {
		var d = Data(tag.utf8)
		d.append(contentsOf: [UInt8(id >> 24), UInt8((id >> 16) & 0xFF), UInt8((id >> 8) & 0xFF), UInt8(id & 0xFF)])
		d.append(contentsOf: payload)
		send(d)
	}

	override func didStart() { sendCmd("RPTL") }
	override func willStop() { sendCmd("RPTCL") }

	override func tick() {
		if state == .running {
			sendCmd("RPTPING")
		} else {
			state = .login
			sendCmd("RPTL")
		}
	}

	private static func pad(_ s: String, _ n: Int) -> String {
		let t = String(s.prefix(n))
		return t + String(repeating: " ", count: n - t.count)
	}

	/// 294-byte hotspot configuration. The reported frequency is dashboard
	/// metadata only; this client never transmits.
	private func configString() -> String {
		let freq = "438800000"
		return Self.pad(callsign, 8) + freq + freq + "01" + "01"
			+ "000.0000" + "0000.0000" + "000"
			+ Self.pad("", 20) + Self.pad("CodecAll RX-only", 19) + "4"
			+ Self.pad("", 124) + Self.pad("CodecAll 1.0", 40) + Self.pad("CodecAll", 40)
	}

	override func received(_ b: [UInt8]) {
		func starts(_ s: String) -> Bool { b.count >= s.utf8.count && b.starts(with: Array(s.utf8)) }

		if starts("DMRD"), b.count >= 53 {
			handleDMRD(b)
		} else if starts("RPTACK") {
			switch state {
			case .login:
				guard b.count >= 10 else { return }
				let digest = SHA256.hash(data: Data(b[6..<10]) + Data(password.utf8))
				sendCmd("RPTK", Array(digest))
				state = .auth
			case .auth:
				sendCmd("RPTC", Array(configString().utf8))
				state = .config
			case .config:
				sendCmd("RPTO", Array("TS2=\(talkgroup)".utf8))
				state = .options
			case .options:
				state = .running
				onEvent(.linked("Logged in, listening to TG \(talkgroup)"))
			case .running:
				break
			}
		} else if starts("MSTNAK") {
			switch state {
			case .login, .auth: fail("Master refused the login (check DMR ID and hotspot password)")
			case .config: fail("Master refused the hotspot configuration")
			case .options:
				state = .running
				onEvent(.linked("Logged in (static TG option refused)"))
			case .running: fail("Master dropped the session")
			}
		} else if starts("MSTCL") {
			fail("Master closed the connection")
		}
	}

	private func handleDMRD(_ b: [UInt8]) {
		let flags = b[15]
		let frameType = (flags >> 4) & 3
		let stream = UInt32(b[16]) << 24 | UInt32(b[17]) << 16 | UInt32(b[18]) << 8 | UInt32(b[19])
		let src = UInt32(b[5]) << 16 | UInt32(b[6]) << 8 | UInt32(b[7])
		let dst = UInt32(b[8]) << 16 | UInt32(b[9]) << 8 | UInt32(b[10])

		if frameType == 2 {                     // data sync
			let dataType = flags & 15
			if dataType == 1, stream != self.stream {           // voice LC header
				self.stream = stream
				onEvent(.talker("ID \(src) → \(flags & 0x40 != 0 ? "" : "TG ")\(dst)"))
			} else if dataType == 2 {                           // terminator
				self.stream = 0
				onEvent(.talker(nil))
			}
			return
		}
		onEvent(.frame(Array(b[20..<53]), info: flags))
	}
}
