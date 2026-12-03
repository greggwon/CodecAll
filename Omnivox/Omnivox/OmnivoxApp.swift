//
//  OmnivoxApp.swift
//  Omnivox
//
//  The iOS app: a SwiftUI shell around the shared Omnivox screens and
//  networking (kmp/shared, built into Shared.framework by Gradle in the
//  "Build shared Kotlin" phase), the same code the Android, Windows,
//  Linux and desktop macOS apps run.
//

import Shared
import SwiftUI

@main
struct OmnivoxApp: App {
	var body: some Scene {
		WindowGroup {
			SharedScreens()
				.ignoresSafeArea()
		}
	}
}

/// MainViewController() (kmp/shared/src/iosMain) hosts the Compose UI.
struct SharedScreens: UIViewControllerRepresentable {
	func makeUIViewController(context: Context) -> UIViewController {
		MainViewControllerKt.MainViewController()
	}

	func updateUIViewController(_ controller: UIViewController, context: Context) {}
}
