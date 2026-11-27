//
//  ContentView.swift
//  CodecAll
//
//  Created by gregg on 10/31/26.
//

import SwiftUI
import SwiftData

struct ContentView: View {
    @Environment(\.modelContext) private var modelContext
	@Environment(ConnectionStore.self) private var connections
    @Query(sort: \CodecSource.timestamp) private var items: [CodecSource]
    @State private var selection: CodecSource?
	/// EchoLink shortcuts registered with EchoLinkPresence.
	@State private var echoLinkRegistered: Set<ObjectIdentifier> = []

	var body: some View {
		NavigationSplitView {
			List(selection: $selection) {
				ForEach(items) { item in
					HStack {
						Label(item.name, systemImage: icon(for: item))
						Spacer()
						if connections.connection(for: item).isActive {
							StatusDot(status: connections.connection(for: item).status)
						}
					}
					.tag(item)
				}
				.onDelete(perform: deleteItems)
			}
			.navigationSplitViewColumnWidth(min: 180, ideal: 200)
			.toolbar {
				ToolbarItem {
					Menu {
						Menu("Add DMR Source") {
							ForEach(DMRPreset.all) { p in
								Button(p.title) { addItem(CodecSource(p.makeSource())) }
							}
						}
						Menu("Add YSF Source") {
							ForEach(YSFPreset.all) { p in
								Button(p.title) { addItem(CodecSource(p.makeSource())) }
							}
						}
						Button("Add NXDN Source") { addItem(CodecSource(Source.nxdn(31313))) }
						Button("Add P25 Source (Kansas City Wide)") { addItem(CodecSource(Source.p25(31313))) }
						Menu("Add EchoLink Source") {
							Button("*ECHOTEST* (node 9999, test server: echoes you back)") {
								addItem(CodecSource(Source.echolink("*ECHOTEST*")))
							}
							Button("W0FH-L") { addItem(CodecSource(Source.echolink("W0FH-L"))) }
						}
						Button("Add Broadcastify (web player)") {
							addItem(CodecSource(Source.broadcastify()))
						}
						Menu("Add D-STAR Source") {
							ForEach(DSTARPreset.all) { p in
								Button(p.title) { addItem(CodecSource(p.makeSource())) }
							}
						}
					} label: {
						Label("Add Source", systemImage: "plus")
					}
				}
			}
			.task(id: echoLinkShortcuts) {
				// Settle first, so editing a password does not log in on
				// every keystroke.
				try? await Task.sleep(for: .seconds(2))
				guard !Task.isCancelled else { return }
				syncEchoLink()
			}
		} detail: {
			if let selection, selection.src?.codecId.codec == .bcastify {
				// A fresh page per source, so leaving one stops its player.
				BroadcastifyView(item: selection)
					.id(ObjectIdentifier(selection))
			} else if let selection {
				TabView {
					SourceDetailView(item: selection)
						.tabItem() {
							Text("Connection")
						}
					AudioSpectrumView(item: selection)
						.tabItem() {
							Text("Spectrum")
						}

				}
			} else {
				ContentUnavailableView("Select a source", systemImage: "antenna.radiowaves.left.and.right")
			}
		}
	}

	private func icon(for item: CodecSource) -> String {
		switch item.src?.codecId.codec {
		case .dmr: return "dot.radiowaves.left.and.right"
		case .ysf: return "dot.radiowaves.up.forward"
		case .nxdn: return "dot.radiowaves.forward"
		case .dstar: return "star.circle"
		case .p25: return "antenna.radiowaves.left.and.right"
		case .echolink: return "globe"
		case .bcastify: return "speaker.wave.2"
		default: return "questionmark.circle"
		}
	}

	private struct EchoLinkShortcut: Equatable {
		let id: ObjectIdentifier
		let account: EchoLinkAccount
	}

	private var echoLinkShortcuts: [EchoLinkShortcut] {
		items.compactMap { item in
			EchoLinkAccount(item).map { EchoLinkShortcut(id: ObjectIdentifier(item), account: $0) }
		}
	}

	/// While any EchoLink shortcut exists, its account stays logged in to
	/// the directory, so stations accept connections from it.
	private func syncEchoLink() {
		let now = echoLinkShortcuts
		for s in now {
			EchoLinkPresence.shared.register(s.id, s.account)
		}
		for gone in echoLinkRegistered.subtracting(now.map(\.id)) {
			EchoLinkPresence.shared.unregister(gone)
		}
		echoLinkRegistered = Set(now.map(\.id))
	}

    private func addItem(_ newItem: CodecSource) {
        withAnimation {
            modelContext.insert(newItem)
			selection = newItem
        }
    }

    private func deleteItems(offsets: IndexSet) {
        withAnimation {
            for index in offsets {
				if items[index] == selection {
					selection = nil
				}
				connections.remove(items[index])
                modelContext.delete(items[index])
            }
        }
    }
}

#Preview {
    ContentView()
		.environment(ConnectionStore())
		.modelContainer(for: [CodecID.self, Source.self, CodecSource.self], inMemory: true)
}

/// YSF reflectors offered in the Add menu (host list: pistar.uk YSF_Hosts).
struct YSFPreset: Identifiable {
	let id: Int64
	let title: String
	let host: String
	let port: Int

	static let all = [
		YSFPreset(id: 32453, title: "US-KCWide (Kansas City Wide)", host: "76.196.111.155", port: 42000),
		YSFPreset(id: 99999, title: "DE-Parrot (echo test)", host: "207.180.235.10", port: 42020),
		YSFPreset(id: 22022, title: "US-PA Parrot (echo test)", host: "24.229.253.31", port: 42101),
	]

	func makeSource() -> Source {
		let s = Source.ysf(id)
		s.host = host
		s.port = port
		return s
	}
}

/// D-STAR reflectors reachable over DExtra (UDP 30001), from the DVRef
/// directory; the Japanese XLX245/274/296 cluster is busy in Asian daytime.
struct DSTARPreset: Identifiable {
	var id: String { reflector + module }
	let reflector: String
	let module: String
	let title: String
	let host: String

	static let all = [
		DSTARPreset(reflector: "XRF458", module: "A", title: "XRF458 A (Kansas City Wide)", host: "136.35.141.187"),
		DSTARPreset(reflector: "XLX245", module: "Z", title: "XLX245 Z (Japan)", host: "153.171.107.170"),
		DSTARPreset(reflector: "XLX296", module: "Z", title: "XLX296 Z (Japan, linked to XLX245)", host: "153.127.50.48"),
		DSTARPreset(reflector: "XLX301", module: "C", title: "XLX301 C (Canberra, Australia)", host: "44.32.9.156"),
		DSTARPreset(reflector: "XLX033", module: "E", title: "XLX033 E (France, linked to XLX933)", host: "164.132.230.151"),
	]

	func makeSource() -> Source {
		let s = Source.dstar(reflector, module: module)
		s.host = host
		return s
	}
}

/// DMR networks offered in the Add menu. BrandMeister is reached through
/// its Open DMR Terminal interface (port 54006); the others take the
/// Homebrew hotspot login.
struct DMRPreset: Identifiable {
	var id: String { title }
	let title: String
	let host: String
	let port: Int
	let talkgroup: Int64

	static let bmTerminalPort = 54006

	static let all = [
		DMRPreset(title: "BrandMeister TG 313136 (Kansas City Wide)", host: "3104.master.brandmeister.network", port: bmTerminalPort, talkgroup: 313136),
		DMRPreset(title: "TGIF (talkgroup set in TGIF Self Care)", host: "tgif.network", port: 62031, talkgroup: 0),
		DMRPreset(title: "XLX458 (Kansas City Wide, TG 4001)", host: "136.35.141.187", port: 62030, talkgroup: 4001),
	]

	func makeSource() -> Source {
		let s = Source.dmr(0, talkgroup: talkgroup)
		s.host = host
		s.port = port
		return s
	}
}
