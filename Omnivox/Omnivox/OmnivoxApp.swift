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
import QuartzCore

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
		MediaControls.shared.start()
		let compose = MainViewControllerKt.MainViewController()
		return ProcessInfo.processInfo.isiOSAppOnMac ? MacScaleFix(compose) : compose
	}

	func updateUIViewController(_ controller: UIViewController, context: Context) {}
}

/// Running as an iPad app on a Mac (seen on a 1x 1920x1080 screen), UIKit
/// keeps Compose's Metal view at contentScaleFactor 2 even though the screen
/// reports scale 1 and Compose sets the factor to 1. Compose sizes its drawing
/// surface from the view's factor (2x) but lays out and maps clicks with the
/// screen's scale (1x), so it drew into the top-left quarter of the surface
/// while clicks landed at full size. Compose's density can't be overridden, so
/// this shows only the part of the surface Compose draws, stretched to the view.
final class MacScaleFix: UIViewController {
	private let compose: UIViewController

	init(_ compose: UIViewController) {
		self.compose = compose
		super.init(nibName: nil, bundle: nil)
	}

	required init?(coder: NSCoder) { fatalError("not used") }

	override func viewDidLoad() {
		super.viewDidLoad()
		addChild(compose)
		compose.view.frame = view.bounds
		compose.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
		view.addSubview(compose.view)
		compose.didMove(toParent: self)
	}

	// Moving the window to another screen doesn't reliably send an event once
	// window.screen has caught up (a resize did, but not the move itself), so
	// check four times a second while the window is shown. It only reads a few
	// properties unless the scale has changed.
	private var watch: Timer?

	override func viewWillAppear(_ animated: Bool) {
		super.viewWillAppear(animated)
		watch?.invalidate()
		watch = Timer.scheduledTimer(withTimeInterval: 0.25, repeats: true) { [weak self] _ in
			guard let self else { return }
			self.fixScale(self.compose.view)
		}
	}

	override func viewDidDisappear(_ animated: Bool) {
		super.viewDidDisappear(animated)
		watch?.invalidate()
		watch = nil
	}

	override func viewDidLayoutSubviews() {
		super.viewDidLayoutSubviews()
		fixScale(compose.view)
	}

	override func viewDidAppear(_ animated: Bool) {
		super.viewDidAppear(animated)
		fixScale(compose.view)
	}

	private func fixScale(_ v: UIView) {
		// The scale Compose lays out with (its UIView.density: window.screen.scale).
		let scale = (view.window?.screen ?? UIScreen.main).scale
		if let metal = v.layer as? CAMetalLayer {
			let used = metal.contentsScale > 0 ? min(1, scale / metal.contentsScale) : 1
			let rect = CGRect(x: 0, y: 0, width: used, height: used)
			if metal.contentsRect != rect {
				metal.contentsRect = rect
				v.setNeedsLayout()
			}
		}
		for s in v.subviews { fixScale(s) }
	}
}
