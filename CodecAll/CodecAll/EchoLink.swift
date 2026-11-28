//
//  EchoLink.swift
//  CodecAll
//
//  EchoLink: directory login and station lookup (TCP 5200), presence
//  while EchoLink shortcuts exist, and the station connection (RTCP on
//  UDP 5199, RTP GSM audio on UDP 5198). Protocol facts from the user's
//  Javecho (ServerAccess, RTPacket, Connection, ConnectionManager,
//  MicIO), which follows the Windows client and theBridge.
//
//  Directory (TCP 5200, one request per connection; servers.echolink.org,
//  whose A/AAAA records rotate, so each request resolves it again, except
//  that a Connect fetches the list from the address that took its login):
//    login   "l" + call + AC AC + password + CR + "ONLINE"|"BUSY" + version
//            + "(HH:mm)" + CR + location + CR  ->  "OK"
//    logoff  the same with "OFF-V" + version in place of the status
//    list    "S"  ->  4-byte length (little-endian) + zlib stream:
//            "@@@", count, then per station call, info, node number, IP
//            (one line each), "+++". Only for a logged-in address.
//  Javecho logs in again every 360 s (120 s minimum); the directory lists
//  a station only while it does. The login is also what opens UDP
//  5198-5199 on routers with port triggering, so it is repeated before
//  every station contact.
//
//  Station (UDP; RTP version 3, first byte 0xC0):
//    5199  RR + SDES (CNAME "CALLSIGN", NAME call padded to 14 + name, TOOL,
//          EMAIL "CALLSIGN", PHONE "08:30"), padded, every 8 s while
//          connected; the station answers with its own SDES.
//          RR + BYE (reason) to disconnect.
//    5198  audio: C0 03 + sequence(2) + 8 zero bytes + four 33-byte GSM
//          frames (80 ms); "oNDATA" + text: station information.
//

import Compression
import Foundation
import Network

private let elLog = MyLogger(logger: "EchoLink")

/// Directory account of one EchoLink shortcut.
struct EchoLinkAccount: Equatable {
	var server: String
	var callsign: String
	var password: String
	var location: String

	/// The account of an EchoLink shortcut; nil for other codecs.
	init?(_ item: CodecSource) {
		guard let src = item.src, src.codecId.codec == .echolink else { return nil }
		server = src.host.isEmpty ? "servers.echolink.org" : src.host
		callsign = item.user.trimmingCharacters(in: .whitespaces)
		password = item.creds
		location = src.location
	}
}

struct EchoLinkStation {
	let callsign: String
	let info: String
	let node: String
	let ip: String
}

/// One request/response exchange with a directory server.
enum EchoLinkDirectory {
	static let port: UInt16 = 5200
	static let version = "1.0C"

	/// server may be a name (servers.echolink.org rotates its A/AAAA
	/// records) or an address; done also gets the address actually used.
	private static func exchange(_ server: String, request: Data,
								 done: @escaping (Result<Data, Error>, String) -> Void) {
		let conn = NWConnection(host: NWEndpoint.Host(server), port: NWEndpoint.Port(rawValue: port)!, using: .tcp)
		var reply = Data()
		var finished = false
		var used = server
		func finish(_ r: Result<Data, Error>) {
			guard !finished else { return }
			finished = true
			conn.cancel()
			done(r, used)
		}
		func read() {
			conn.receive(minimumIncompleteLength: 1, maximumLength: 65536) { data, _, complete, error in
				MainActor.assumeIsolated {
					if let data { reply += data }
					if let error {
						finish(reply.isEmpty ? .failure(error) : .success(reply))
					} else if complete {
						finish(.success(reply))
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
					if case .hostPort(let host, _) = conn.currentPath?.remoteEndpoint {
						used = "\(host)".components(separatedBy: "%").first ?? server
					}
					conn.send(content: request, completion: .contentProcessed { _ in })
					read()
				case .failed(let err):
					finish(.failure(err))
				default:
					break
				}
			}
		}
		conn.start(queue: .main)
	}

	private static func loginRequest(_ a: EchoLinkAccount, status: String) -> Data {
		let time = Date.now.formatted(.dateTime.hour(.twoDigits(amPM: .omitted)).minute(.twoDigits))
		var d = Data("l".utf8)
		d += Data(a.callsign.uppercased().utf8) + Data([0xAC, 0xAC]) + Data(a.password.utf8) + Data([0x0D])
		let location = a.location.trimmingCharacters(in: .whitespaces)
		d += Data("\(status)(\(time))\r\(location.isEmpty ? "CodecAll" : location)\r".utf8)
		return d
	}

	/// status: "ONLINE" or "BUSY". Succeeds on "OK", with the address of
	/// the server that answered.
	static func login(_ a: EchoLinkAccount, busy: Bool, done: @escaping (Result<String, Error>) -> Void) {
		exchange(a.server, request: loginRequest(a, status: (busy ? "BUSY" : "ONLINE") + version)) { r, used in
			elLog.fine("\(a.server) (\(used)): login \(a.callsign.uppercased()) \(busy ? "BUSY" : "ONLINE")")
			switch r {
			case .success(let reply) where reply.starts(with: Data("OK".utf8)):
				done(.success(used))
			case .success(let reply):
				let text = String(decoding: reply.prefix(80), as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines)
				done(.failure(EchoLinkError("Directory login refused\(text.isEmpty ? "" : ": \(text)")")))
			case .failure(let err):
				done(.failure(err))
			}
		}
	}

	static func logoff(_ a: EchoLinkAccount) {
		elLog.fine("\(a.server): logoff \(a.callsign.uppercased())")
		exchange(a.server, request: loginRequest(a, status: "OFF-V" + version)) { _, _ in }
	}

	/// The station list (log in first: the directory answers a logged-out
	/// address with a "NOT LOGGED IN" message list).
	static func stations(_ server: String, done: @escaping (Result<[EchoLinkStation], Error>) -> Void) {
		exchange(server, request: Data("S".utf8)) { r, _ in
			done(r.flatMap { parseList($0) })
		}
	}

	static func parseList(_ d: Data) -> Result<[EchoLinkStation], Error> {
		let b = [UInt8](d)
		var text: String
		if b.starts(with: Array("@@@".utf8)) {
			text = String(decoding: b, as: UTF8.self)
		} else {
			// 4-byte length, then a zlib stream (2-byte header + deflate).
			guard b.count > 6 else { return .failure(EchoLinkError("Short station list")) }
			let size = Int(b[0]) | Int(b[1]) << 8 | Int(b[2]) << 16 | Int(b[3]) << 24
			guard size > 0, size < 64 << 20 else { return .failure(EchoLinkError("Bad station list length")) }
			var out = [UInt8](repeating: 0, count: size)
			let n = b.withUnsafeBufferPointer { src in
				compression_decode_buffer(&out, size, src.baseAddress! + 6, b.count - 6, nil, COMPRESSION_ZLIB)
			}
			guard n > 0 else { return .failure(EchoLinkError("Station list did not decompress")) }
			text = String(decoding: out[0..<n], as: UTF8.self)
		}
		var lines = text.components(separatedBy: "\n").map { $0.trimmingCharacters(in: CharacterSet(charactersIn: "\r")) }
		guard lines.first == "@@@", lines.count > 1, let count = Int(lines[1].trimmingCharacters(in: .whitespaces)) else {
			return .failure(EchoLinkError("Unexpected station list"))
		}
		lines.removeFirst(2)
		var list: [EchoLinkStation] = []
		for i in 0..<count where i * 4 + 3 < lines.count {
			let r = lines[(i * 4)..<(i * 4 + 4)].map { $0.trimmingCharacters(in: .whitespaces) }
			list.append(EchoLinkStation(callsign: r[0], info: r[1], node: r[2], ip: r[3]))
		}
		if list.allSatisfy({ $0.ip == "127.0.0.1" }) {
			let msg = list.map(\.info).joined(separator: " ").split(separator: " ").joined(separator: " ")
			return .failure(EchoLinkError(msg.isEmpty ? "Directory sent no stations" : msg))
		}
		return .success(list)
	}
}

struct EchoLinkError: LocalizedError {
	let message: String
	init(_ m: String) { message = m }
	var errorDescription: String? { message }
}

/// Keeps each registered account logged in to its directory while at
/// least one shortcut uses it, so other stations accept connections from
/// it: a login at once, then every 360 s (BUSY while a station connection
/// is up), and a logoff when the last shortcut goes. The target app
/// registers its shortcuts the same way.
@Observable
final class EchoLinkPresence {
	static let shared = EchoLinkPresence()
	static let refresh: TimeInterval = 360

	struct Status {
		var lastLogin: Date?
		var error: String?
	}

	private(set) var status: [String: Status] = [:]     // by callsign
	@ObservationIgnored private var shortcuts: [AnyHashable: EchoLinkAccount] = [:]
	@ObservationIgnored private var busy: Set<String> = []
	@ObservationIgnored private var timer: Timer?

	private var accounts: [String: EchoLinkAccount] {
		var a: [String: EchoLinkAccount] = [:]
		for s in shortcuts.values where !s.callsign.isEmpty && !s.password.isEmpty {
			a[s.callsign.uppercased()] = s
		}
		return a
	}

	/// Adds or updates a shortcut; logs its account in if it is new.
	func register(_ id: AnyHashable, _ account: EchoLinkAccount) {
		let before = accounts
		shortcuts[id] = account
		let key = account.callsign.uppercased()
		if before[key] != accounts[key], accounts[key] != nil {
			login(key)
		}
		startTimer()
	}

	func unregister(_ id: AnyHashable) {
		guard let old = shortcuts.removeValue(forKey: id) else { return }
		let key = old.callsign.uppercased()
		if accounts[key] == nil, !old.password.isEmpty {
			EchoLinkDirectory.logoff(old)
			status[key] = nil
		}
		if shortcuts.isEmpty {
			timer?.invalidate()
			timer = nil
		}
	}

	/// A station connection for this callsign started or ended.
	func setBusy(_ callsign: String, _ on: Bool) {
		let key = callsign.uppercased()
		if on { busy.insert(key) } else { busy.remove(key) }
		if !on, accounts[key] != nil {
			login(key)
		}
	}

	/// Logs in now (also before every station contact); done gets the result.
	func login(_ account: EchoLinkAccount, busy: Bool, done: @escaping (Result<String, Error>) -> Void) {
		let key = account.callsign.uppercased()
		EchoLinkDirectory.login(account, busy: busy) { [weak self] r in
			switch r {
			case .success: self?.status[key] = Status(lastLogin: .now, error: nil)
			case .failure(let e): self?.status[key, default: Status()].error = e.localizedDescription
			}
			done(r)
		}
	}

	private func login(_ key: String) {
		guard let a = accounts[key] else { return }
		login(a, busy: busy.contains(key)) { r in
			if case .failure(let e) = r {
				elLog.warning("\(key): \(e.localizedDescription)")
			}
		}
	}

	private func startTimer() {
		guard timer == nil else { return }
		timer = Timer.scheduledTimer(withTimeInterval: Self.refresh, repeats: true) { [weak self] _ in
			MainActor.assumeIsolated {
				guard let self else { return }
				for key in self.accounts.keys {
					self.login(key)
				}
			}
		}
	}
}

// MARK: - Station connection

/// RTCP packets as the Windows client and Javecho build them.
enum EchoLinkRTCP {
	static let sdesNames: [UInt8: String] = [1: "CNAME", 2: "NAME", 3: "EMAIL", 4: "PHONE", 5: "LOC", 6: "TOOL", 7: "NOTE"]

	/// Pads a composite packet whose last part starts at 8: four more
	/// bytes, padding bit on, last byte the pad count, length + 1.
	private static func pad(_ p: inout [UInt8], declared l: Int) {
		let pl = l + 4
		p += [UInt8](repeating: 0, count: max(0, pl - p.count))
		p[8] |= 0x20
		p[pl - 1] = UInt8(pl - l)
		let len = (Int(p[10]) << 8 | Int(p[11])) + 1
		p[10] = UInt8(len >> 8)
		p[11] = UInt8(len & 0xFF)
	}

	static func sdes(callsign: String, name: String, tool: String) -> [UInt8] {
		var p: [UInt8] = [0xC0, 201, 0, 1, 0, 0, 0, 0]          // empty RR
		p += [0xC1, 202, 0, 0, 0, 0, 0, 0]                      // SDES, 1 chunk, SSRC 0
		func item(_ type: UInt8, _ s: String) {
			let b = Array(s.utf8.prefix(255))
			p += [type, UInt8(b.count)] + b
		}
		let call = callsign.uppercased()
		item(1, "CALLSIGN")
		item(2, call + String(repeating: " ", count: max(0, 14 - call.count)) + name)
		item(6, tool)
		item(3, "CALLSIGN")
		item(4, "08:30")
		p += [0, 0]
		let l2 = (p.count - 8 + 3) / 4 - 1
		p[10] = UInt8(l2 >> 8)
		p[11] = UInt8(l2 & 0xFF)
		pad(&p, declared: (l2 + 1) * 4 + 8)
		return p
	}

	static func bye(reason: String) -> [UInt8] {
		var p: [UInt8] = [0xC0, 201, 0, 1, 0, 0, 0, 0]
		p += [0xC1, 203, 0, 0, 0, 0, 0, 0]                      // BYE, SSRC 0
		let r = Array(reason.utf8.prefix(255))
		if !r.isEmpty { p += [UInt8(r.count)] + r }
		while p.count % 4 != 0 { p.append(0) }
		let nl = (p.count - 8) / 4 - 1
		p[10] = UInt8(nl >> 8)
		p[11] = UInt8(nl & 0xFF)
		pad(&p, declared: p.count)
		return p
	}

	enum Kind { case sdes([UInt8: String]), bye, other }

	/// Walks a composite RTCP packet (version 3 or 1, starting with SR/RR).
	static func parse(_ p: [UInt8]) -> Kind {
		guard p.count >= 8, [3, 1].contains(p[0] >> 6), p[0] & 0x20 == 0, [200, 201].contains(p[1]) else { return .other }
		var base = 0
		var items: [UInt8: String] = [:]
		var bye = false
		while base + 4 <= p.count {
			let len = ((Int(p[base + 2]) << 8 | Int(p[base + 3])) + 1) * 4
			if p[base + 1] == 203 { bye = true }
			if p[base + 1] == 202 {
				var i = base + 8
				let end = min(p.count, base + len)
				while i + 2 <= end, p[i] != 0 {
					let n = Int(p[i + 1])
					guard i + 2 + n <= end else { break }
					items[p[i]] = String(decoding: p[(i + 2)..<(i + 2 + n)], as: UTF8.self)
					i += 2 + n
				}
			}
			base += len
			if base >= p.count || p[base] >> 6 != 3 { break }
		}
		return bye ? .bye : items.isEmpty ? .other : .sdes(items)
	}
}

/// UDP from a fixed local port to the same port at the station.
private final class EchoLinkSocket {
	let conn: NWConnection
	let port: UInt16
	var onReceive: ([UInt8]) -> Void = { _ in }
	var onFailed: (String) -> Void = { _ in }
	/// Not usable yet, and why (e.g. the port is taken by another program).
	var onWaiting: (String) -> Void = { _ in }

	init(ip: String, port: UInt16) {
		let params = NWParameters.udp
		params.allowLocalEndpointReuse = true
		params.requiredLocalEndpoint = .hostPort(host: .ipv4(.any), port: NWEndpoint.Port(rawValue: port)!)
		conn = NWConnection(host: NWEndpoint.Host(ip), port: NWEndpoint.Port(rawValue: port)!, using: params)
		self.port = port
	}

	func start() {
		conn.stateUpdateHandler = { [weak self] state in
			MainActor.assumeIsolated {
				guard let self else { return }
				switch state {
				case .failed(let err):
					self.onFailed("UDP \(self.port): \(err.localizedDescription)")
				case .waiting(let err):
					self.onWaiting("UDP \(self.port): \(err.localizedDescription)")
				default:
					break
				}
			}
		}
		conn.start(queue: .main)
		receive()
	}

	private func receive() {
		conn.receiveMessage { [weak self] data, _, _, error in
			MainActor.assumeIsolated {
				guard let self else { return }
				if let data, !data.isEmpty {
					self.onReceive([UInt8](data))
				}
				if error == nil {
					self.receive()
				}
			}
		}
	}

	func send(_ b: [UInt8], then: (() -> Void)? = nil) {
		conn.send(content: Data(b), completion: .contentProcessed { _ in
			if let then { DispatchQueue.main.async(execute: then) }
		})
	}

	func cancel() { conn.cancel() }
}

/// Connection to one EchoLink station, node or conference: directory
/// login (port trigger, account check), station lookup, then SDES every
/// 8 s and GSM audio both ways until Disconnect sends BYE.
final class EchoLinkLink: Link {
	var onEvent: (LinkEvent) -> Void = { _ in }
	static let dataPort: UInt16 = 5198
	static let controlPort: UInt16 = 5199
	/// Audio gap that ends a received transmission (Javecho's receive hang).
	static let receiveHang: TimeInterval = 1.2

	private let account: EchoLinkAccount
	private let destination: String
	private var data: EchoLinkSocket?
	private var control: EchoLinkSocket?
	private var timer: Timer?
	private var hang: Timer?
	private var stopped = false
	private var linked = false
	private var remoteName: String
	private var receiving = false
	private var txSeq: UInt16 = 0
	/// SDES packets sent without a reply yet, and packets heard per port.
	private var sdesTries = 0
	private var heard5199 = 0
	private var heard5198 = 0
	private var station: EchoLinkStation?

	init(account: EchoLinkAccount, destination: String) {
		self.account = account
		self.destination = destination.uppercased().trimmingCharacters(in: .whitespaces)
		remoteName = self.destination
	}

	func start() {
		elLog.info("connecting to \(destination) via \(account.server)")
		onEvent(.progress("Logging in to the EchoLink directory (TCP 5200)…"))
		EchoLinkPresence.shared.login(account, busy: true) { [weak self] r in
			guard let self, !self.stopped else { return }
			switch r {
			case .failure(let e):
				self.fail(e.localizedDescription)
			case .success(let server):
				// The list comes from the server that took the login: the
				// rotating name could reach one that has not heard of it.
				self.onEvent(.progress("Directory login OK (\(server)); looking up \(self.destination)…"))
				EchoLinkDirectory.stations(server) { [weak self] r in
					guard let self, !self.stopped else { return }
					switch r {
					case .failure(let e):
						self.fail(e.localizedDescription)
					case .success(let list):
						guard let st = list.first(where: { $0.callsign.uppercased() == self.destination || $0.node == self.destination }) else {
							self.fail("\(self.destination) is not logged in to EchoLink")
							return
						}
						self.open(st)
					}
				}
			}
		}
	}

	private func open(_ st: EchoLinkStation) {
		elLog.info("\(st.callsign) (node \(st.node)) at \(st.ip): \(st.info)")
		remoteName = st.callsign
		station = st
		EchoLinkPresence.shared.setBusy(account.callsign, true)
		let c = EchoLinkSocket(ip: st.ip, port: Self.controlPort)
		let d = EchoLinkSocket(ip: st.ip, port: Self.dataPort)
		c.onReceive = { [weak self] b in self?.controlPacket(b) }
		d.onReceive = { [weak self] b in self?.dataPacket(b) }
		c.onFailed = { [weak self] why in self?.fail("Network error: \(why)") }
		d.onFailed = { [weak self] why in self?.fail("Network error: \(why)") }
		// A local port in use (Javecho or another EchoLink program
		// running) leaves the socket waiting.
		c.onWaiting = { [weak self] why in self?.onEvent(.progress("Cannot use \(why). Is another EchoLink program running?")) }
		d.onWaiting = { [weak self] why in self?.onEvent(.progress("Cannot use \(why). Is another EchoLink program running?")) }
		control = c
		data = d
		c.start()
		d.start()
		sendSDES()
		timer = Timer.scheduledTimer(withTimeInterval: 8, repeats: true) { [weak self] _ in
			MainActor.assumeIsolated { self?.sendSDES() }
		}
	}

	/// Our info text on the audio port, as Javecho sends on connecting
	/// ("oNDATACONF" + "Station CALL\r\rNAME\rQTH\r\r" + info). Being
	/// outbound on UDP 5198, it also opens the router's NAT mapping for the
	/// audio coming back, which nothing else we send would do until we
	/// transmit.
	private func sendInfo() {
		let text = "Station \(account.callsign.uppercased())\r\r\r\(account.location)\r\rCodecAll"
		data?.send(Array("oNDATACONF".utf8) + Array(text.utf8))
	}

	private func sendSDES() {
		control?.send(EchoLinkRTCP.sdes(callsign: account.callsign, name: "", tool: "CodecAll"))
		guard !linked, let st = station else { return }
		sdesTries += 1
		let to = "\(st.callsign) (node \(st.node), \(st.ip))"
		// The station answers station info with its own; no answer means
		// the UDP ports are not getting through. Keep sending (every 8 s)
		// until a reply or Disconnect.
		if sdesTries == 1 {
			onEvent(.progress("Calling \(to): sent station info to UDP 5199, waiting for its reply…"))
		} else {
			onEvent(.progress("Port check failing: no station-info reply from \(to) after \(sdesTries) tries. "
							  + "UDP 5198/5199 is not getting through to this Mac; check the router's port "
							  + "forwarding (or port triggering). Still trying every 8 s."))
		}
	}

	/// The connected status line: which UDP ports have carried traffic.
	private func connectedText() -> String {
		let audio = heard5198 > 0 ? "UDP 5198 audio arriving" : "UDP 5198: nothing received yet (no one has talked, or the router is blocking it)"
		return "Connected to \(remoteName). UDP 5199 replies arriving; \(audio)"
	}

	func stop() {
		guard !stopped else { return }
		stopped = true
		timer?.invalidate()
		hang?.invalidate()
		if let control {
			let reason = Date.now.formatted(.dateTime.month(.abbreviated).year())
				.replacingOccurrences(of: " ", with: "")
			control.send(EchoLinkRTCP.bye(reason: reason)) { [control, data] in
				control.cancel()
				data?.cancel()
			}
			EchoLinkPresence.shared.setBusy(account.callsign, false)
		}
	}

	private func fail(_ why: String) {
		guard !stopped else { return }
		elLog.warning("\(destination): \(why)")
		stop()
		onEvent(.failed(why))
	}

	private func controlPacket(_ b: [UInt8]) {
		onEvent(.packet)
		heard5199 += 1
		switch EchoLinkRTCP.parse(b) {
		case .sdes(let items):
			if !linked {
				linked = true
				if let name = items[2]?.trimmingCharacters(in: .whitespaces), !name.isEmpty {
					remoteName = name.split(separator: " ", omittingEmptySubsequences: true).joined(separator: " ")
				}
				onEvent(.linked(connectedText()))
				sendInfo()
			}
		case .bye:
			fail("\(remoteName) disconnected")
		case .other:
			break
		}
	}

	private func dataPacket(_ b: [UInt8]) {
		onEvent(.packet)
		heard5198 += 1
		if heard5198 == 1, linked {
			onEvent(.linked(connectedText()))
		}
		if b.count >= 6, b[0] == UInt8(ascii: "o"), b[1] == UInt8(ascii: "N") {
			let text = String(decoding: b[6...].prefix { $0 != 0 }, as: UTF8.self)
				.replacingOccurrences(of: "\r", with: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
			if !text.isEmpty {
				elLog.fine("info from \(remoteName): \(text)")
			}
			return
		}
		guard b.count >= 12 + 33, b[0] == 0xC0 else { return }
		let frames = (b.count - 12) / 33
		let off = b.count - frames * 33
		if !receiving {
			receiving = true
			onEvent(.talker(remoteName))
		}
		hang?.invalidate()
		hang = Timer.scheduledTimer(withTimeInterval: Self.receiveHang, repeats: false) { [weak self] _ in
			MainActor.assumeIsolated {
				guard let self, self.receiving else { return }
				self.receiving = false
				self.onEvent(.talker(nil))
			}
		}
		onEvent(.frame(Array(b[off...]), info: 0))
	}

	/// TX: RadioFrame bytes are four 33-byte GSM frames.
	func send(_ frame: RadioFrame) {
		guard linked, !frame.bytes.isEmpty, let data else { return }
		var p: [UInt8] = [0xC0, 0x03, UInt8(txSeq >> 8), UInt8(txSeq & 0xFF), 0, 0, 0, 0, 0, 0, 0, 0]
		p += frame.bytes
		txSeq &+= 1
		data.send(p)
	}
}

// MARK: - Engine

/// EchoLink audio: each RTP payload is whole 33-byte GSM 06.10 frames
/// (RFC 3551 packing), decoded by the vocals "gsm" mode.
final class EchoLinkEngine: FrameEngine {
	let vocoderMode = "gsm"
	private(set) var rejectedFrames = 0
	let note: String? = nil

	func process(_ frame: [UInt8], info: UInt8) -> [[UInt8]] {
		guard frame.count % 33 == 0 else {
			rejectedFrames += 1
			return []
		}
		return stride(from: 0, to: frame.count, by: 33).compactMap { o in
			guard frame[o] >> 4 == 0xD else {
				rejectedFrames += 1
				return nil
			}
			return unpackBits(frame[o..<o + 33])
		}
	}

	// TX: four frames per packet.
	var canTransmit: Bool { true }
	private var pending: [UInt8] = []

	func beginTransmission(_ id: TxIdentity) -> [RadioFrame] {
		pending = []
		return []
	}

	func encode(_ vocoderFrame: [UInt8]) -> [RadioFrame] {
		pending += packBits(vocoderFrame)
		guard pending.count == 4 * 33 else { return [] }
		defer { pending = [] }
		return [RadioFrame(bytes: pending, info: 0)]
	}

	/// A partial packet (under 80 ms) is dropped.
	func endTransmission() -> [RadioFrame] {
		pending = []
		return []
	}
}
