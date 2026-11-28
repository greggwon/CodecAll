//
//  RadioID.swift
//  CodecAll
//
//  Callsign lookup for the numeric radio IDs DMR, P25 (which uses DMR
//  IDs) and NXDN carry, from
//  radioid.net's public user API (https://radioid.net/api/dmr/user/?id=N,
//  .../api/nxdn/user/?id=N). Answers are cached in memory and on disk, so
//  each ID is asked for once a week at most.
//

import Foundation

private let idLog = MyLogger(logger: "RadioID")

/// A numeric radio ID and the network whose ID plan it belongs to.
struct RadioID: Hashable, Codable, CustomStringConvertible {
	enum Network: String, Codable {
		case dmr, nxdn
	}
	let network: Network
	let id: Int

	var description: String { "\(network.rawValue.uppercased()) ID \(id)" }
}

/// radioid.net's registration for a radio ID.
struct RadioUser: Codable, Equatable {
	let callsign: String
	let name: String
	let city: String
	let state: String
	let country: String

	/// "Tulsa, Oklahoma, United States", skipping empty parts.
	var place: String {
		[city, state, country].filter { !$0.isEmpty }.joined(separator: ", ")
	}
}

/// Main queue only (like the links).
final class RadioIDDirectory {
	static let shared = RadioIDDirectory()
	/// Age after which a cached answer (or a not-found) is asked for again.
	static let maxAge: TimeInterval = 7 * 24 * 3600

	private struct Entry: Codable {
		let user: RadioUser?          // nil: not registered
		let fetched: Date
	}

	private var cache: [RadioID: Entry] = [:]
	private var waiting: [RadioID: [(RadioUser?) -> Void]] = [:]
	private var saveScheduled = false

	private static var fileURL: URL? {
		FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first?
			.appendingPathComponent("radioid.json")
	}

	private init() {
		if let url = Self.fileURL, let data = try? Data(contentsOf: url),
		   let list = try? JSONDecoder().decode([RadioID: Entry].self, from: data) {
			cache = list
		}
	}

	/// The cached registration, without asking the network.
	func cached(_ rid: RadioID) -> RadioUser? { cache[rid]?.user }

	/// Calls done on the main queue with the registration, or nil if the ID
	/// is not registered or the lookup failed.
	func lookup(_ rid: RadioID, done: @escaping (RadioUser?) -> Void) {
		if let e = cache[rid], Date.now.timeIntervalSince(e.fetched) < Self.maxAge {
			done(e.user)
			return
		}
		if waiting[rid] != nil {
			waiting[rid]!.append(done)
			return
		}
		waiting[rid] = [done]
		guard let url = URL(string: "https://radioid.net/api/\(rid.network.rawValue)/user/?id=\(rid.id)") else {
			finish(rid, nil, store: false)
			return
		}
		URLSession.shared.dataTask(with: url) { data, response, error in
			let status = (response as? HTTPURLResponse)?.statusCode ?? 0
			let user = data.flatMap(Self.parse)
			DispatchQueue.main.async {
				if let error {
					idLog.warning("\(rid): lookup failed: \(error.localizedDescription)")
					self.finish(rid, nil, store: false)
				} else if status != 200 || user == nil && data.map(Self.isEmptyAnswer) != true {
					idLog.warning("\(rid): lookup failed: HTTP \(status)")
					self.finish(rid, nil, store: false)
				} else {
					idLog.fine("\(rid): \(user?.callsign ?? "not registered")")
					self.finish(rid, user, store: true)
				}
			}
		}.resume()
	}

	private func finish(_ rid: RadioID, _ user: RadioUser?, store: Bool) {
		if store {
			cache[rid] = Entry(user: user, fetched: .now)
			scheduleSave()
		}
		for done in waiting.removeValue(forKey: rid) ?? [] {
			done(user)
		}
	}

	private func scheduleSave() {
		guard !saveScheduled else { return }
		saveScheduled = true
		DispatchQueue.main.asyncAfter(deadline: .now() + 5) {
			self.saveScheduled = false
			guard let url = Self.fileURL, let data = try? JSONEncoder().encode(self.cache) else { return }
			try? data.write(to: url, options: .atomic)
		}
	}

	/// {"count":1,"results":[{"callsign":"W5GGW","fname":"Gregg",
	///   "surname":"","city":...,"state":...,"country":...}]}
	private nonisolated static func parse(_ data: Data) -> RadioUser? {
		guard let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
			  let first = (obj["results"] as? [[String: Any]])?.first,
			  let call = first["callsign"] as? String, !call.isEmpty else { return nil }
		func s(_ k: String) -> String { (first[k] as? String)?.trimmingCharacters(in: .whitespaces) ?? "" }
		let name = [s("fname"), s("surname")].filter { !$0.isEmpty }.joined(separator: " ")
		return RadioUser(callsign: call.uppercased(), name: name,
						 city: s("city"), state: s("state"), country: s("country"))
	}

	/// A well-formed "no such ID" answer ({"count":0,"results":[]}).
	private nonisolated static func isEmptyAnswer(_ data: Data) -> Bool {
		guard let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return false }
		return (obj["count"] as? Int) == 0
	}
}
