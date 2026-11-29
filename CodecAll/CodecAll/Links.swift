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
//  BrandMeister Open DMR Terminal (Rewind, UDP, port 54006):
//    "REWIND01" + type(2) + flags(2) + sequence(4) + length(2), little-endian.
//    keep-alive (our DMR ID, service 0x21) every 5 s -> challenge (salt);
//    authentication sha256(salt|password) -> empty keep-alive;
//    subscription (7, TG) -> subscription. Voice header (LC), audio frames
//    (three 9-byte AMBE+2 channel frames), terminator.
//

import CryptoKit
import Foundation
import Network

private let linkLog = MyLogger(logger: "Links")

enum LinkEvent {
	/// Session is up (the far end answered).
	case linked(String)
	case failed(String)
	/// Still connecting: what the link is doing or waiting for.
	case progress(String)
	/// A transmission started (talker description) or ended (nil); the
	/// talker's numeric radio ID when the network uses them, for the
	/// callsign lookup.
	case talker(String?, radioID: RadioID? = nil)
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

/// UDP plumbing shared by the links: connection, receive loop and a
/// periodic timer. Everything runs on the main queue.
class UDPLink {
	var onEvent: (LinkEvent) -> Void = { _ in }
	private let conn: NWConnection
	private var timer: Timer?
	private var stopped = false
	private var opened = Date.now
	/// "host:port", for the log.
	let peer: String

	init(host: String, port: Int) {
		peer = "\(host):\(port)"
		conn = NWConnection(host: NWEndpoint.Host(host),
							port: NWEndpoint.Port(rawValue: UInt16(clamping: port)) ?? 42000,
							using: .udp)
	}

	func start() {
		opened = Date.now
		linkLog.info("\(peer): connecting")
		conn.stateUpdateHandler = { [weak self] state in
			MainActor.assumeIsolated {
				guard let self else { return }
				switch state {
				case .ready:
					linkLog.fine("\(self.peer): socket ready")
					self.didStart()
				case .waiting(let err):
					linkLog.warning("\(self.peer): waiting for network: \(err.localizedDescription)")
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
			MainActor.assumeIsolated { self?.tick() }
		}
	}

	func stop() {
		guard !stopped else { return }
		linkLog.info("\(peer): closing after \(Int(Date.now.timeIntervalSince(opened))) s")
		willStop()
		stopped = true
		timer?.invalidate()
		timer = nil
		// cancel() discards sends still queued, which would lose the
		// goodbye from willStop() (RPTCL, YSFU, ...): cancel once it is out.
		conn.send(content: nil, contentContext: .finalMessage, isComplete: true,
				  completion: .contentProcessed { [conn] _ in conn.cancel() })
	}

	func send(_ data: Data) {
		conn.send(content: data, completion: .contentProcessed { _ in })
	}

	func fail(_ why: String) {
		guard !stopped else { return }
		linkLog.warning("\(peer): \(why)")
		stop()
		onEvent(.failed(why))
	}

	private func receive() {
		conn.receiveMessage { [weak self] data, _, _, error in
			MainActor.assumeIsolated {
				guard let self, !self.stopped else { return }
				if let data, !data.isEmpty {
					self.onEvent(.packet)
					self.received([UInt8](data))
				}
				if let error {
					linkLog.warning("\(self.peer): receive stopped: \(error)")
				} else {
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
///   flags: 0x01 voice, 0x04 header, 0x08 terminator (as observed:
///   header 0x05, voice 0x01, terminator 0x09). Sent the same way for TX.
final class NXDNLink: UDPLink, Link {
	private let poll: [UInt8]
	private var linked = false
	private var source: Int?
	private let txHeader: [UInt8]

	init(host: String, port: Int, callsign: String, talkgroup: UInt16, source: UInt16) {
		txHeader = [UInt8(source >> 8), UInt8(source & 0xFF), UInt8(talkgroup >> 8), UInt8(talkgroup & 0xFF)]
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

	/// "NXDND" + source + talkgroup + flags (frame.info) + 33-byte frame.
	func send(_ frame: RadioFrame) {
		send(Data(Array("NXDND".utf8) + txHeader + [frame.info] + frame.bytes))
	}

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
				onEvent(.talker("NXDN ID \(src)", radioID: RadioID(network: .nxdn, id: src)))
			}
			onEvent(.frame(Array(b[10..<43]), info: b[9]))
			if b[9] & 0x08 != 0 {
				source = nil
				onEvent(.talker(nil))
			}
		}
	}
}

// MARK: - P25

/// P25 reflector (MMDVM P25Reflector, UDP 41000):
///   client -> reflector  0xF0 + callsign(10)  poll, every 5 s
///                        0xF1 + callsign(10)  unlink
///   reflector -> client  the poll echoed; voice records, one IMBE frame
///   each: LDU1 0x62 (22 bytes), 0x63 (14), 0x64-0x69 (17), 0x6A (16);
///   LDU2 0x6B-0x73 the same sizes; terminator 0x80 (17). 0x65 carries
///   the talkgroup and 0x66 the source ID (3 bytes from offset 1).
///   Found by a receive-only probe of KCW reflector 31313 as W5GGW.
///   TX sends the same records (P25Engine builds them).
final class P25Link: UDPLink, Link {
	private let call: [UInt8]
	private var linked = false
	private var source: Int?
	private var talkgroup = 0

	init(host: String, port: Int, callsign: String) {
		let c = Array(callsign.uppercased().utf8.prefix(10))
		call = c + Array(repeating: 0x20, count: 10 - c.count)
		super.init(host: host, port: port)
	}

	override func didStart() { send(Data([0xF0] + call)) }
	override func tick() { send(Data([0xF0] + call)) }
	override func willStop() { send(Data([0xF1] + call)) }

	/// TX: each record is its own datagram, as received.
	func send(_ frame: RadioFrame) {
		send(Data(frame.bytes))
	}

	private static func id24(_ b: [UInt8]) -> Int {
		Int(b[1]) << 16 | Int(b[2]) << 8 | Int(b[3])
	}

	override func received(_ b: [UInt8]) {
		guard let type = b.first else { return }
		switch type {
		case 0xF0:
			if !linked {
				linked = true
				onEvent(.linked("Linked to reflector"))
			}
		case 0x80:
			if source != nil {
				source = nil
				onEvent(.talker(nil))
			}
		case 0x62...0x73:
			if type == 0x65, b.count >= 4 {
				talkgroup = Self.id24(b)
			} else if type == 0x66, b.count >= 4 {
				let src = Self.id24(b)
				if source != src {
					source = src
					// P25 radio IDs are DMR IDs (one radioid.net registration
					// covers both).
					onEvent(.talker("P25 ID \(src) → TG \(talkgroup)", radioID: RadioID(network: .dmr, id: Int(src))))
				}
			}
			onEvent(.frame(b, info: type))
		default:
			break
		}
	}
}

// MARK: - D-STAR

/// D-STAR reflector over DExtra (XRF/XLX, UDP 30001):
///   link   callsign(7) + local module, local module, reflector module, 0x00
///   poll   callsign(8) + 0x00, every 3 s
///   unlink as link, with reflector module ' '
///   reflector -> client: 14-byte link reply ("ACK"/"NAK" at offset 10),
///   polls, "DSVT" streams: 56-byte header (MY callsign at 42, suffix at
///   50) and 27-byte voice packets (sequence at 14, bit 6 = last frame;
///   9-byte AMBE frame at 15, 3 bytes slow data).
///   TX uses the same packets, as captured from the reflector:
///   header "DSVT" 10 00 00 00 20 00 01 02 + stream(2) + 80 + flags(3)
///   + RPT2 (reflector + module) + RPT1 (our callsign + local module)
///   + UR "CQCQCQ" + MY(8) + suffix(4) + CRC(2);
///   voice  "DSVT" 20 00 00 00 20 00 01 02 + stream(2) + sequence
///   + 9 voice + 3 slow-data bytes.
///
/// Or over DPlus (REF, UDP 20001), when the port is 20001:
///   connect 05 00 18 00 01 (echoed back), then login 1C C0 04 00 +
///   callsign(16, zero-padded) + "DV019999"; reply 08 C0 04 00 + "OKRW"
///   (may transmit), "OKRO" (receive only: the callsign is not
///   registered for transmit there), or a refusal ("BUSY").
///   poll 03 60 00 every second, both ways; disconnect 05 00 18 00 00.
///   The same DSVT packets, each after a 2-byte length (0x80 in the high
///   bits): header 3A 80, voice 1D 80. The reflector sends every module's
///   traffic, so headers are filtered on the module in RPT1/RPT2; the
///   header we send carries RPT1 reflector + module, RPT2 reflector + G.
///   Found by a receive-only probe of REF001/030/035/069 as W5GGW
///   (REF069 answered OKRW, the others OKRO).
///   Before linking, DPlus clients tell the trust's auth server (TCP
///   auth.dstargateway.org:20001) the callsign they use from this
///   address: 38 C0 01 00 + callsign(8, space-padded) + "DV019999" and
///   client fields, 56 bytes; the reply (the reflector list) is read to
///   the end and not used. W5GGW was unregistered (regist.dstargateway.org
///   regcheck) until 2026-11-13; it registered with terminals ' ' and Z.
final class DStarLink: UDPLink, Link {
	private let call8: [UInt8]
	private let module: UInt8
	private static let localModule = UInt8(ascii: "B")
	private var linked = false
	private var stream: UInt16?
	private let my8: [UInt8]
	private let reflector8: [UInt8]
	private var txStream: UInt16 = 0
	/// DPlus framing (REF) instead of DExtra.
	private let dplus: Bool
	private let callsign: [UInt8]
	private var pollTimer: Timer?
	private var readOnly = false

	init(host: String, port: Int, callsign: String, reflector: String, module: Character) {
		dplus = port == 20001
		self.callsign = Array(callsign.uppercased().utf8.prefix(8))
		let c = Array(callsign.uppercased().utf8.prefix(7))
		call8 = c + Array(repeating: 0x20, count: 7 - c.count) + [Self.localModule]
		my8 = c + Array(repeating: 0x20, count: 8 - c.count)
		self.module = module.asciiValue ?? UInt8(ascii: "A")
		let r = Array(reflector.uppercased().utf8.prefix(7))
		reflector8 = r + Array(repeating: 0x20, count: 7 - r.count) + [self.module]
		super.init(host: host, port: port)
	}

	/// The 41-byte D-STAR radio header (flags, RPT2, RPT1, UR, MY, suffix,
	/// CRC-CCITT reflected, poly 0x8408, preset 0xFFFF, inverted, low
	/// byte first; the JARL header layout).
	private func radioHeader() -> [UInt8] {
		let rpt2 = dplus ? Array(reflector8.prefix(7)) + [UInt8(ascii: "G")] : reflector8
		let rpt1 = dplus ? reflector8 : call8
		var h: [UInt8] = [0, 0, 0] + rpt2 + rpt1 + Array("CQCQCQ  ".utf8) + my8 + Array("    ".utf8)
		var crc: UInt16 = 0xFFFF
		for b in h {
			crc ^= UInt16(b)
			for _ in 0..<8 {
				crc = crc & 1 != 0 ? crc >> 1 ^ 0x8408 : crc >> 1
			}
		}
		crc = ~crc
		h += [UInt8(crc & 0xFF), UInt8(crc >> 8)]
		return h
	}

	/// One radio frame from DSTAREngine: 9 voice + 3 slow-data bytes, info
	/// = sequence byte (0x40 = last). A new transmission starts with the
	/// header, sent twice: one lost header loses the whole transmission.
	func send(_ frame: RadioFrame) {
		if readOnly {
			return
		}
		let prefix: [UInt8] = [0x00, 0x00, 0x00, 0x20, 0x00, 0x01, 0x02]
		if txStream == 0 {
			txStream = UInt16.random(in: 1...UInt16.max)
			let hdr = (dplus ? [0x3A, 0x80] : []) + Array("DSVT".utf8) + [0x10] + prefix
				+ [UInt8(txStream & 0xFF), UInt8(txStream >> 8), 0x80] + radioHeader()
			send(Data(hdr))
			send(Data(hdr))
			linkLog.fine("\(peer): TX header, stream \(String(txStream, radix: 16))")
		}
		let p = (dplus ? [0x1D, 0x80] : []) + Array("DSVT".utf8) + [0x20] + prefix
			+ [UInt8(txStream & 0xFF), UInt8(txStream >> 8), frame.info] + frame.bytes
		send(Data(p))
		if frame.info & DSTAREngine.lastFrame != 0 {
			txStream = 0
		}
	}

	private func sendLink(_ remote: UInt8) {
		send(Data(call8 + [Self.localModule, remote, 0]))
	}

	override func didStart() {
		if dplus {
			authenticate { [weak self] in
				self?.send(Data([0x05, 0x00, 0x18, 0x00, 0x01]))
			}
		} else {
			sendLink(module)
		}
	}

	/// The auth server step, then next() (also when it fails: REF069
	/// links without it).
	private func authenticate(then next: @escaping () -> Void) {
		var p = [UInt8](repeating: 0, count: 56)
		p[0..<4] = [0x38, 0xC0, 0x01, 0x00]
		p[4..<12] = ArraySlice(callsign + Array(repeating: 0x20, count: 8 - callsign.count))
		p[12..<20] = ArraySlice(Array("DV019999".utf8))
		p[28..<33] = ArraySlice(Array("W7IB2".utf8))
		p[40..<47] = ArraySlice(Array("DHS0257".utf8))
		let conn = NWConnection(host: "auth.dstargateway.org", port: 20001, using: .tcp)
		var got = 0
		var done = false
		func finish(_ why: String) {
			guard !done else { return }
			done = true
			linkLog.info("DPlus auth: \(why)")
			conn.cancel()
			next()
		}
		func read() {
			conn.receive(minimumIncompleteLength: 1, maximumLength: 65536) { data, _, complete, error in
				MainActor.assumeIsolated {
					got += data?.count ?? 0
					if complete || error != nil {
						finish("\(got) bytes from auth.dstargateway.org" + (error.map { " (\($0.localizedDescription))" } ?? ""))
					} else {
						read()
					}
				}
			}
		}
		conn.stateUpdateHandler = { state in
			MainActor.assumeIsolated {
				switch state {
				case .ready:
					conn.send(content: Data(p), completion: .contentProcessed { _ in })
					read()
				case .failed(let err):
					finish("failed: \(err.localizedDescription)")
				default:
					break
				}
			}
		}
		conn.start(queue: .main)
	}

	override func tick() {
		if !dplus {
			send(Data(call8 + [0]))
		}
	}

	override func willStop() {
		pollTimer?.invalidate()
		pollTimer = nil
		if dplus {
			send(Data([0x05, 0x00, 0x18, 0x00, 0x00]))
		} else {
			sendLink(0x20)
		}
	}

	/// DPlus control packets; true when b was one.
	private func dplusControl(_ b: [UInt8]) -> Bool {
		if b == [0x05, 0x00, 0x18, 0x00, 0x01] {
			send(Data([0x1C, 0xC0, 0x04, 0x00] + callsign + Array(repeating: 0, count: 16 - callsign.count)
					  + Array("DV019999".utf8)))
			return true
		}
		if b.count == 8, b.starts(with: [0x08, 0xC0, 0x04, 0x00]) {
			let reply = String(decoding: b[4..<8], as: UTF8.self)
			guard reply.hasPrefix("OK") else {
				fail("Reflector refused the login (\(reply))")
				return true
			}
			readOnly = reply == "OKRO"
			if !linked {
				linked = true
				pollTimer = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] _ in
					MainActor.assumeIsolated { self?.send(Data([0x03, 0x60, 0x00])) }
				}
				onEvent(.linked("Linked to module \(Character(UnicodeScalar(module)))"
								+ (readOnly ? " (receive only: callsign not registered for transmit)" : "")))
			}
			return true
		}
		return b.count < 8
	}

	override func received(_ p: [UInt8]) {
		var b = p
		if dplus {
			if dplusControl(b) {
				return
			}
			guard b.count > 2 else { return }
			b.removeFirst(2)
		} else if b.count == 14 {
			let reply = String(decoding: b[10..<13], as: UTF8.self)
			if reply == "ACK" {
				if !linked {
					linked = true
					onEvent(.linked("Linked to module \(Character(UnicodeScalar(module)))"))
				}
			} else {
				fail("Reflector refused the link (\(reply))")
			}
			return
		}
		guard b.count >= 27, b.starts(with: Array("DSVT".utf8)) else { return }
		let sid = UInt16(b[12]) | UInt16(b[13]) << 8
		if b.count == 56 {
			// DPlus carries every module: only ours (RPT1 or RPT2).
			if dplus && b[25] != module && b[33] != module {
				return
			}
			if stream != sid {
				stream = sid
				let my = String(decoding: b[42..<50], as: UTF8.self).trimmingCharacters(in: .whitespaces)
				let sfx = String(decoding: b[50..<54], as: UTF8.self).trimmingCharacters(in: .whitespaces)
				onEvent(.talker(sfx.isEmpty ? my : "\(my)/\(sfx)"))
			}
		} else if b.count >= 27 {
			if dplus && stream != sid {
				return
			}
			onEvent(.frame(Array(b[15..<24]), info: b[14]))
			if b[14] & 0x40 != 0 {
				stream = nil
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
	private var txSeq: UInt8 = 0
	private var txStream: UInt32 = 0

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

	/// Keepalive every 10 s (every other tick), as MMDVM hotspots do: no
	/// more traffic than the master expects.
	private var ticks = 0
	override func tick() {
		ticks += 1
		if state == .running, ticks % 2 == 0 {
			linkLog.finest("\(peer): RPTPING")
			sendCmd("RPTPING")
		}
	}

	private static func pad(_ s: String, _ n: Int) -> String {
		let t = String(s.prefix(n))
		return t + String(repeating: " ", count: n - t.count)
	}

	/// 294-byte hotspot configuration. The reported frequency is dashboard
	/// metadata only; there is no radio.
	private func configString() -> String {
		let freq = "438800000"
		return Self.pad(callsign, 8) + freq + freq + "01" + "01"
			+ "000.0000" + "0000.0000" + "000"
			+ Self.pad("", 20) + Self.pad("CodecAll", 19) + "4"
			+ Self.pad("", 124) + Self.pad("CodecAll 1.0", 40) + Self.pad("CodecAll", 40)
	}

	/// "DMRD" + sequence + source + talkgroup + our ID + flags (frame.info)
	/// + stream ID + 33-byte burst + BER + RSSI. A voice LC header starts a
	/// new stream ID; the terminator (data type 2) ends it.
	func send(_ frame: RadioFrame) {
		let flags = frame.info
		let dataSync = (flags >> 4) & 3 == 2
		if txStream == 0 {
			txStream = UInt32.random(in: 1...UInt32.max)
		}
		func be(_ v: UInt32, _ n: Int) -> [UInt8] { (0..<n).map { UInt8((v >> (8 * UInt32(n - 1 - $0))) & 0xFF) } }
		var p = Array("DMRD".utf8)
		p.append(txSeq)
		p += be(id, 3) + be(talkgroup, 3) + be(id, 4)
		p.append(flags)
		p += be(txStream, 4) + frame.bytes + [0, 0]
		send(Data(p))
		txSeq &+= 1
		if dataSync && flags & 15 == 2 {
			txStream = 0
			txSeq = 0
		}
	}

	override func received(_ b: [UInt8]) {
		func starts(_ s: String) -> Bool { b.count >= s.utf8.count && b.starts(with: Array(s.utf8)) }

		if starts("DMRD"), b.count >= 53 {
			handleDMRD(b)
		} else if starts("RPTACK") {
			linkLog.fine("\(peer): RPTACK in \(state)")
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
				onEvent(.linked("Logged in, requested TG \(talkgroup) (TGIF: set the TG in Self Care)"))
			case .running:
				break
			}
		} else if starts("MSTNAK") {
			linkLog.warning("\(peer): MSTNAK in \(state)")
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
		} else if starts("MSTPONG") {
			linkLog.finest("\(peer): MSTPONG")
		} else {
			linkLog.fine("\(peer): unhandled \(b.count)-byte packet \(String(decoding: b.prefix(7), as: UTF8.self))")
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
				linkLog.fine("\(peer): call from \(src) to \(dst), stream \(String(stream, radix: 16))")
				onEvent(.talker("ID \(src) → \(flags & 0x40 != 0 ? "" : "TG ")\(dst)", radioID: RadioID(network: .dmr, id: Int(src))))
			} else if dataType == 2 {                           // terminator
				self.stream = 0
				onEvent(.talker(nil))
			}
			return
		}
		onEvent(.frame(Array(b[20..<53]), info: flags))
	}
}

// MARK: - BrandMeister Open DMR Terminal

/// BrandMeister's Open DMR Terminal interface (wiki "Open DMR Terminal
/// Protocol"): the Rewind transport with our own DMR ID and the SelfCare
/// hotspot password, no hotspot emulation. Voice arrives as triples of
/// 9-byte AMBE+2 channel frames ("mode 33"), not as DMR bursts, so the
/// link takes the frames out of the engine's bursts for TX.
final class BMTerminalLink: UDPLink, Link {
	private enum State { case login, auth, subscribe, running }
	private var state = State.login
	private let id: UInt32
	private let password: String
	private let talkgroup: UInt32
	/// Sequence counters: [routine, real time].
	private var seq: [UInt32] = [0, 0]
	private var challenges = 0
	private var inCall = false

	private static let keepAlive: UInt16 = 0x0000
	private static let close: UInt16 = 0x0001
	private static let challenge: UInt16 = 0x0002
	private static let authentication: UInt16 = 0x0003
	private static let report: UInt16 = 0x0100
	private static let subscription: UInt16 = 0x0901
	private static let cancelling: UInt16 = 0x0902
	private static let voiceHeader: UInt16 = 0x0911
	private static let voiceTerminator: UInt16 = 0x0912
	private static let audioFrame: UInt16 = 0x0920
	private static let embeddedData: UInt16 = 0x0927
	private static let failureCode: UInt16 = 0x0929
	private static let messageText: UInt16 = 0x0a10
	private static let openTerminal: UInt8 = 0x21
	private static let realTime: UInt16 = 0x0001
	/// BrandMeister's Parrot: a private call, answered with a private call
	/// to our ID, so there is no talkgroup to subscribe to.
	static let parrot: UInt32 = 9990
	private var privateCall: Bool { talkgroup == Self.parrot }

	init(host: String, port: Int, id: UInt32, password: String, talkgroup: UInt32) {
		self.id = id
		self.password = password
		self.talkgroup = talkgroup
		super.init(host: host, port: port)
	}

	private static func le(_ v: UInt32, _ n: Int) -> [UInt8] { (0..<n).map { UInt8((v >> (8 * UInt32($0))) & 0xFF) } }

	/// "REWIND01", type, flags, sequence, length (little-endian), data.
	private func sendRewind(_ type: UInt16, _ data: [UInt8] = [], flags: UInt16 = 0) {
		let counter = Int(flags & Self.realTime)
		var p = Array("REWIND01".utf8)
		p += Self.le(UInt32(type), 2) + Self.le(UInt32(flags), 2) + Self.le(seq[counter], 4) + Self.le(UInt32(data.count), 2)
		p += data
		send(Data(p))
		seq[counter] &+= 1
	}

	/// Our DMR ID, the terminal service and the software name.
	private func sendKeepAlive() {
		sendRewind(Self.keepAlive, Self.le(id, 4) + [Self.openTerminal] + Array("CodecAll 1.0".utf8))
	}

	override func didStart() { sendKeepAlive() }
	override func tick() { sendKeepAlive() }
	override func willStop() { sendRewind(Self.close) }

	override func received(_ b: [UInt8]) {
		guard b.count >= 18, b.starts(with: Array("REWIND01".utf8)) else {
			linkLog.fine("\(peer): unhandled \(b.count)-byte packet")
			return
		}
		let type = UInt16(b[8]) | UInt16(b[9]) << 8
		let length = Int(b[16]) | Int(b[17]) << 8
		let data = Array(b[18..<min(b.count, 18 + length)])
		switch type {
		case Self.challenge:
			challenges += 1
			linkLog.fine("\(peer): challenge \(challenges) in \(state)")
			// A wrong password gets no reply, just a new challenge on the
			// next keep-alive.
			guard challenges <= 3 else {
				fail("BrandMeister did not accept the password (use the SelfCare hotspot security password)")
				return
			}
			sendRewind(Self.authentication, Array(SHA256.hash(data: Data(data) + Data(password.utf8))))
			state = .auth
		case Self.keepAlive:
			linkLog.finest("\(peer): keep-alive in \(state)")
			if state == .auth, privateCall {
				state = .running
				onEvent(.linked("Logged in to BrandMeister; push to talk for a private call to Parrot (\(talkgroup))"))
			} else if state == .auth {
				state = .subscribe
				sendRewind(Self.subscription, Self.le(7, 4) + Self.le(talkgroup, 4))
			}
		case Self.subscription:
			if state == .subscribe {
				state = .running
				onEvent(.linked("Logged in to BrandMeister, listening to TG \(talkgroup)"))
			}
		case Self.cancelling:
			linkLog.fine("\(peer): subscriptions cancelled")
		case Self.report:
			linkLog.info("\(peer): report: \(String(decoding: data, as: UTF8.self))")
		case Self.failureCode:
			linkLog.warning("\(peer): failure code \(data.map { String(format: "%02x", $0) }.joined())")
		case Self.voiceHeader:
			// LC: FLCO, FID, options, destination(3), source(3), CRC(3);
			// repeated 2-3 times per call.
			guard data.count >= 9, !inCall else { return }
			inCall = true
			let dst = UInt32(data[3]) << 16 | UInt32(data[4]) << 8 | UInt32(data[5])
			let src = UInt32(data[6]) << 16 | UInt32(data[7]) << 8 | UInt32(data[8])
			let group = data[0] & 0x3F == 0
			linkLog.fine("\(peer): call from \(src) to \(dst)")
			onEvent(.talker("ID \(src) → \(group ? "TG " : "")\(dst)", radioID: RadioID(network: .dmr, id: Int(src))))
		case Self.voiceTerminator:
			if inCall {
				inCall = false
				onEvent(.talker(nil))
			}
		case Self.audioFrame:
			if data.count == 27 {
				onEvent(.frame(data, info: 0))
			}
		case Self.embeddedData:
			break
		case Self.messageText:
			linkLog.fine("\(peer): text message \(data.count) bytes")
		default:
			linkLog.fine("\(peer): unhandled type \(String(type, radix: 16)), \(data.count) bytes")
		}
	}

	/// The engine's DMR bursts (DMRD flags in info): the voice LC header
	/// and terminator become the terminal's header and terminator, voice
	/// bursts give up their three 72-bit frames.
	func send(_ frame: RadioFrame) {
		guard state == .running, frame.bytes.count == 33 else { return }
		let flags = frame.info
		if (flags >> 4) & 3 == 2 {
			switch flags & 15 {
			case 1:
				var lc = DMRCodec.groupVoiceLC(talkgroup: talkgroup, source: id)
				if privateCall {
					lc[0] = 3                   // FLCO: unit to unit voice
				}
				sendRewind(Self.voiceHeader, lc + [0, 0, 0], flags: Self.realTime)
			case 2:
				sendRewind(Self.voiceTerminator, flags: Self.realTime)
			default:
				break
			}
			return
		}
		let bits = unpackBits(frame.bytes[...])
		let voice = Array(bits[0..<108]) + Array(bits[156..<264])
		sendRewind(Self.audioFrame, packBits(voice), flags: Self.realTime)
	}
}
