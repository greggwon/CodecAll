//
//  Item.swift
//  CodecAll
//
//  Created by gregg on 10/31/26.
//

import Foundation
import SwiftData

enum Codec: String, Codable {
	case dmr, ysf, m17, dstar, p25, allstar, nxdn, echolink, hoip, bcastify
}

@Model
final class CodecID {
	var sourceId : String
	var codec: Codec

	init(_ Id: String, codec: Codec) {
		self.sourceId = Id
		self.codec = codec
	}
}

/// One network target. The fields after name belong to one network each
/// (SwiftData model subclasses need macOS 26, so they live here to keep
/// macOS 15 and Intel Macs supported).
@Model
class Source {
    var timestamp: Date
	@Relationship(deleteRule: .cascade) var codecId : CodecID
	var host: String = ""
	var port: Int = 0
	var name: String = "Source"
	/// DMR: the talkgroup (or 9990, BrandMeister's Parrot).
	var talkgroup: Int64 = 0
	/// NXDN: our NXDN radio ID (16 bit, radioid.net); 0 = receive only.
	var radioID: Int64 = 0
	/// D-STAR: the reflector module.
	var module: String = "A"
	/// EchoLink: the location shown for us in the station list.
	var location: String = ""
	init(_ Id: String, codec: Codec, host: String = "", port: Int = 0) {
		self.timestamp = Date.now
		self.codecId = CodecID(Id, codec: codec)
		self.host = host
		self.port = port
		self.name = host
	}
	init(_ Id: String, codec: Codec, host: String = "", port: Int = 0, name: String) {
		self.timestamp = Date.now
		self.codecId = CodecID(Id, codec: codec)
		self.host = host
		self.port = port
		self.name = name
	}
}

/// Each network's Source, with its defaults.
extension Source {
	static func dmr(_ dmrId: Int64, talkgroup: Int64 = 313136) -> Source {
		let s = Source("\(dmrId)", codec: .dmr, host: "3104.master.brandmeister.network", port: 54006)
		s.talkgroup = talkgroup
		return s
	}

	static func ysf(_ ysfId: Int64) -> Source {
		Source("\(ysfId)", codec: .ysf, host: "76.196.111.155", port: 42000)
	}

	static func nxdn(_ talkgroup: Int64) -> Source {
		Source("\(talkgroup)", codec: .nxdn, host: "172.236.106.61", port: 41400)
	}

	static func p25(_ reflector: Int64) -> Source {
		Source("\(reflector)", codec: .p25, host: "172.238.171.106", port: 41000)
	}

	/// EchoLink: a station, link (-L), repeater (-R) or conference, by
	/// callsign or node number; the login is the shortcut's user and
	/// password.
	static func echolink(_ destination: String) -> Source {
		Source(destination, codec: .echolink, host: "servers.echolink.org", port: 5200)
	}

	/// Broadcastify, used through its own web pages: starts on the listen
	/// page, or on a feed's page when given a feed number.
	static func broadcastify(_ feed: String = "") -> Source {
		Source(feed, codec: .bcastify, host: "www.broadcastify.com", port: 443)
	}

	static func dstar(_ reflector: String, module: String = "A") -> Source {
		let s = Source(reflector, codec: .dstar, host: "136.35.141.187", port: 30001)
		s.module = module
		return s
	}
}

@Model
final class CodecSource {
	var timestamp: Date
	@Relationship(deleteRule: .cascade) var src: Source?
	var user: String
	var creds: String

	init() {
		self.user = ""
		self.creds = ""
		self.timestamp = Date.now
	}
	init(_ src: some Source) {
		self.src = src
		self.user = ""
		self.creds = ""
		self.timestamp = Date.now
	}
	/// Shown in the navigation pane.
	var name: String {
		guard let src else { return "New source" }
		// DMR's source ID is our own radio ID; the talkgroup names the target.
		if src.codecId.codec == .dmr {
			return "DMR \(src.talkgroup)"
		}
		if src.codecId.codec == .echolink {
			return "EchoLink \(src.codecId.sourceId)"
		}
		if src.codecId.codec == .bcastify {
			return src.codecId.sourceId.isEmpty ? "Broadcastify" : "Broadcastify \(src.codecId.sourceId)"
		}
		return "\(src.codecId.codec.rawValue.uppercased()) \(src.codecId.sourceId)"
	}

	func setCredentials( _ name: String, creds : String ) {
		self.user = name
		self.creds = creds
	}
}
