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

@Model
class Source {
    var timestamp: Date
	@Relationship(deleteRule: .cascade) var codecId : CodecID
	var host: String = ""
	var port: Int = 0
	var name: String = "Source"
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

@available( macOS 26, *)
@Model
final class DMRSource : Source {
	var talkgroup: Int64 = 0
	init( _ dmrId: Int64, talkgroup: Int64 = 313136 ) {
		self.talkgroup = talkgroup
		super.init("\(dmrId)", codec: .dmr,
				   host: "3104.master.brandmeister.network", port: 62031)
	}
}

@available( macOS 26, *)
@Model
final class YSFSource : Source {
	init( _ ysfId: Int64 ) {
		super.init("\(ysfId)", codec: .ysf, host: "76.196.111.155", port: 42000)
	}
}

@available( macOS 26, *)
@Model
final class NXDNSource : Source {
	/// Our NXDN radio ID (16 bit, radioid.net); 0 = receive only.
	var radioID: Int64 = 0
	init( _ talkgroup: Int64 ) {
		super.init("\(talkgroup)", codec: .nxdn, host: "172.236.106.61", port: 41400)
	}
}

@available( macOS 26, *)
@Model
final class DSTARSource : Source {
	var module: String = "A"
	init( _ reflector: String, module: String = "A" ) {
		self.module = module
		super.init(reflector, codec: .dstar, host: "136.35.141.187", port: 30001)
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
		if let dmr = src as? DMRSource {
			return "DMR \(dmr.talkgroup)"
		}
		return "\(src.codecId.codec.rawValue.uppercased()) \(src.codecId.sourceId)"
	}

	func setCredentials( _ name: String, creds : String ) {
		self.user = name
		self.creds = creds
	}
}
