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
			CodecID.self, CodecSource.self, Source.self
        ])
        // Sources without model subclasses (macOS 15): a store of their own,
        // leaving the earlier default.store as it was.
        let modelConfiguration = ModelConfiguration("Sources", schema: schema, isStoredInMemoryOnly: false)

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
