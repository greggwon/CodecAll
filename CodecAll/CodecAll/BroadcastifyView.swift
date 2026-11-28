//
//  BroadcastifyView.swift
//  CodecAll
//
//  Broadcastify is listen-only and is used through its own web pages:
//  the user drives the page's player, and manages any overlap with radio
//  audio themselves. Nothing here touches the stream.
//

import SwiftUI
import WebKit

/// Where a Broadcastify source starts: the listen page, or one feed's page
/// when the source names a feed number.
enum Broadcastify {
	static let listenURL = URL(string: "https://www.broadcastify.com/listen/")!

	static func startURL(_ feed: String) -> URL {
		guard Int(feed) != nil else { return listenURL }
		return URL(string: "https://www.broadcastify.com/listen/feed/\(feed)") ?? listenURL
	}
}

/// A Broadcastify page the user saved to come back to.
struct BroadcastifyShortcut: Codable, Hashable {
	var title: String
	var url: URL
}

/// The saved shortcuts, kept in the user defaults across sessions. The
/// listen page is always first and is not stored.
enum BroadcastifyShortcuts {
	static let key = "broadcastifyShortcuts"
	static let listen = BroadcastifyShortcut(title: "Broadcastify: Listen", url: Broadcastify.listenURL)

	static func decode(_ data: Data) -> [BroadcastifyShortcut] {
		(try? JSONDecoder().decode([BroadcastifyShortcut].self, from: data)) ?? []
	}

	static func encode(_ list: [BroadcastifyShortcut]) -> Data {
		(try? JSONEncoder().encode(list)) ?? Data()
	}
}

struct BroadcastifyView: View {
	let item: CodecSource
	@State private var web = BroadcastifyWeb()
	@AppStorage(BroadcastifyShortcuts.key) private var savedData = Data()

	private var saved: [BroadcastifyShortcut] { BroadcastifyShortcuts.decode(savedData) }
	private var shortcuts: [BroadcastifyShortcut] { [BroadcastifyShortcuts.listen] + saved }

	/// The shortcut for the page being shown, if it is one.
	private var current: BroadcastifyShortcut? {
		shortcuts.first { $0.url == web.url }
	}

	private var shortcutChoice: Binding<URL?> {
		Binding(
			get: { current?.url },
			set: { url in
				if let url { web.view.load(URLRequest(url: url)) }
			})
	}

	private var startURL: URL {
		Broadcastify.startURL(item.src?.codecId.sourceId ?? "")
	}

	var body: some View {
		VStack(spacing: 0) {
			HStack {
				Button { web.view.goBack() } label: { Image(systemName: "chevron.left") }
					.disabled(!web.canGoBack)
				Button { web.view.goForward() } label: { Image(systemName: "chevron.right") }
					.disabled(!web.canGoForward)
				Button { web.view.reload() } label: { Image(systemName: "arrow.clockwise") }
				Button { web.view.load(URLRequest(url: startURL)) } label: { Image(systemName: "house") }
					.help("Back to the starting page")
				Text(web.title.isEmpty ? startURL.absoluteString : web.title)
					.lineLimit(1)
					.truncationMode(.tail)
					.foregroundStyle(.secondary)
				Spacer()
				if web.isLoading {
					ProgressView().controlSize(.small)
				}
			}
			.buttonStyle(.borderless)
			.padding([.horizontal, .top], 8)
			HStack {
				Picker("Shortcut", selection: shortcutChoice) {
					if current == nil {
						Text("Current page").tag(URL?.none)
					}
					ForEach(shortcuts, id: \.url) { s in
						Text(s.title).tag(Optional(s.url))
					}
				}
				.frame(maxWidth: 400)
				Button("Add Shortcut", systemImage: "plus") { addShortcut() }
					.disabled(current != nil || !canSave)
					.help("Save the page being shown as a shortcut")
				Button("Remove Shortcut", systemImage: "minus") { removeShortcut() }
					.disabled(current == nil || current == BroadcastifyShortcuts.listen)
					.help("Remove the shortcut for the page being shown")
				Spacer()
			}
			.padding(8)
			Divider()
			BroadcastifyWebView(web: web)
		}
		.onAppear {
			web.view.load(URLRequest(url: startURL))
		}
		.onDisappear {
			// Leaving the source stops its player.
			web.view.loadHTMLString("", baseURL: nil)
		}
	}

	/// Only Broadcastify's own pages are offered as shortcuts.
	private var canSave: Bool {
		guard let url = web.url, url.scheme == "https", let host = url.host() else { return false }
		return host == "broadcastify.com" || host.hasSuffix(".broadcastify.com")
	}

	private func addShortcut() {
		guard canSave, let url = web.url, current == nil else { return }
		let title = web.title.isEmpty ? url.absoluteString : web.title
		savedData = BroadcastifyShortcuts.encode(saved + [BroadcastifyShortcut(title: title, url: url)])
	}

	private func removeShortcut() {
		guard let current else { return }
		savedData = BroadcastifyShortcuts.encode(saved.filter { $0 != current })
	}
}

/// The page's WKWebView, with the navigation state the toolbar shows.
@Observable
final class BroadcastifyWeb {
	let view: WKWebView
	private(set) var canGoBack = false
	private(set) var canGoForward = false
	private(set) var isLoading = false
	private(set) var title = ""
	private(set) var url: URL?
	@ObservationIgnored private var observers: [NSKeyValueObservation] = []

	init() {
		let config = WKWebViewConfiguration()
		// The user presses play on the page.
		config.mediaTypesRequiringUserActionForPlayback = .all
		view = WKWebView(frame: .zero, configuration: config)
		view.allowsBackForwardNavigationGestures = true
		observers = [
			view.observe(\.canGoBack) { [weak self] v, _ in self?.canGoBack = v.canGoBack },
			view.observe(\.canGoForward) { [weak self] v, _ in self?.canGoForward = v.canGoForward },
			view.observe(\.isLoading) { [weak self] v, _ in self?.isLoading = v.isLoading },
			view.observe(\.title) { [weak self] v, _ in self?.title = v.title ?? "" },
			view.observe(\.url) { [weak self] v, _ in self?.url = v.url },
		]
	}
}

private struct BroadcastifyWebView: NSViewRepresentable {
	let web: BroadcastifyWeb

	func makeNSView(context: Context) -> WKWebView { web.view }
	func updateNSView(_ nsView: WKWebView, context: Context) {}
}
