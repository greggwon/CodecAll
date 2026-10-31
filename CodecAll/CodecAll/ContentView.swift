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
						Button("Add DMR Source") { addItem(CodecSource(DMRSource(0))) }
						Menu("Add YSF Source") {
							ForEach(YSFPreset.all) { p in
								Button(p.title) { addItem(CodecSource(p.makeSource())) }
							}
						}
						Button("Add NXDN Source") { addItem(CodecSource(NXDNSource(31313))) }
					} label: {
						Label("Add Source", systemImage: "plus")
					}
                }
            }
        } detail: {
			if let selection {
				SourceDetailView(item: selection)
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
		default: return "questionmark.circle"
		}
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
		.modelContainer(for: [CodecID.self, Source.self, DMRSource.self, YSFSource.self, NXDNSource.self, CodecSource.self], inMemory: true)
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

	func makeSource() -> YSFSource {
		let s = YSFSource(id)
		s.host = host
		s.port = port
		return s
	}
}
