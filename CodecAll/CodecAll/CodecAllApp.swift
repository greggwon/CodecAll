//
//  CodecAllApp.swift
//  CodecAll
//
//  Created by gregg on 10/31/26.
//

import SwiftUI
import SwiftData

@main
struct CodecAllApp: App {
    var sharedModelContainer: ModelContainer = {
        let schema = Schema([
			CodecID.self, DMRSource.self, YSFSource.self, NXDNSource.self, DSTARSource.self, CodecSource.self, Source.self
        ])
        let modelConfiguration = ModelConfiguration(schema: schema, isStoredInMemoryOnly: false)

        do {
            return try ModelContainer(for: schema, configurations: [modelConfiguration])
        } catch {
            fatalError("Could not create ModelContainer: \(error)")
        }
    }()

	@State private var connections = ConnectionStore()

    var body: some Scene {
        WindowGroup {
            ContentView()
				.environment(connections)
        }
        .modelContainer(sharedModelContainer)
    }
}
