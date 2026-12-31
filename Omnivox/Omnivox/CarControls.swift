//
//  CarControls.swift
//  Omnivox
//
//  CarPlay (an audio app: tabs for channels, stations heard, receiving and
//  settings; Now Playing with Log to QRZ) and the media
//  controls everywhere else (lock screen, Control Center, headsets, the
//  steering wheel). What the buttons do is shared Kotlin: Car in
//  kmp/shared (play/pause transmits or connects, next/previous change
//  channel, refused for 2 s after a car or headset comes or goes).
//  Patterned on MSeven's CarPlaySceneDelegate and DynamicIslandManager.
//

import AVFoundation
import CarPlay
import MediaPlayer
import Shared
import UIKit

/// Now Playing and the remote commands, for the phone and the car.
@MainActor
final class MediaControls {
	static let shared = MediaControls()
	private var watch: CarWatch?
	private var started = false

	/// Once, from the phone's window or the car, whichever comes first.
	func start() {
		guard !started else { return }
		started = true
		MainViewControllerKt.start()
		let center = MPRemoteCommandCenter.shared()
		// One button, whichever command the car or headset sends for it.
		for (command, name) in [(center.playCommand, "play"), (center.pauseCommand, "pause"),
		                        (center.stopCommand, "stop"), (center.togglePlayPauseCommand, "play/pause")] {
			command.isEnabled = true
			command.addTarget { _ in
				Task { @MainActor in
					MediaControls.logCommand(name)
					_ = Car.shared.button(source: "iOS \(name)", mayStart: true)
				}
				return .success
			}
		}
		center.nextTrackCommand.isEnabled = true
		center.nextTrackCommand.addTarget { _ in
			Task { @MainActor in Car.shared.step(by: 1) }
			return .success
		}
		center.previousTrackCommand.isEnabled = true
		center.previousTrackCommand.addTarget { _ in
			Task { @MainActor in Car.shared.step(by: -1) }
			return .success
		}
		for c in [center.skipForwardCommand, center.skipBackwardCommand, center.seekForwardCommand,
		          center.seekBackwardCommand, center.changePlaybackPositionCommand] {
			c.isEnabled = false
		}
		// A car or headset coming or going sends pause/play on its own.
		// So does CarPlay starting or ending, which iOS reports as a
		// configuration change (MSeven's AudioPlatform counts both).
		NotificationCenter.default.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main) { note in
			let raw = note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt
			let reason = raw.flatMap(AVAudioSession.RouteChangeReason.init(rawValue:))
			MainActor.assumeIsolated {
				let carPlay = MediaControls.onCarPlay()
				let carPlayChanged = carPlay != MediaControls.shared.wasCarPlay
				MediaControls.shared.wasCarPlay = carPlay
				if reason == .newDeviceAvailable || reason == .oldDeviceUnavailable || (reason == .routeConfigurationChange && carPlayChanged) {
					print("car: audio device changed (\(reason.map { String(describing: $0.rawValue) } ?? "?")) → \(MediaControls.route())")
					Car.shared.audioRouteChanged()
				}
			}
		}
		watch = Car.shared.watch { [weak self] now in
			self?.show(now)
		}
	}

	fileprivate var wasCarPlay = MediaControls.onCarPlay()

	static func onCarPlay() -> Bool {
		AVAudioSession.sharedInstance().currentRoute.outputs.contains { $0.portType == .carAudio }
	}

	static func route() -> String {
		let r = AVAudioSession.sharedInstance().currentRoute
		return "out=[\(r.outputs.map { $0.portType.rawValue }.joined(separator: ","))] in=[\(r.inputs.map { $0.portType.rawValue }.joined(separator: ","))]"
	}

	/// The whole picture for each press, as MSeven logs it, so the order of
	/// presses, device changes and transmissions can be read back.
	static func logCommand(_ name: String) {
		let app: String
		switch UIApplication.shared.applicationState {
		case .active: app = "active"
		case .inactive: app = "inactive"
		case .background: app = "background"
		@unknown default: app = "unknown"
		}
		print("car: remote \(name): mode=\(Car.shared.buttonMode.label) \(route()) app=\(app) locked=\(!UIApplication.shared.isProtectedDataAvailable)")
	}

	private func show(_ now: Car.NowPlaying?) {
		let info = MPNowPlayingInfoCenter.default()
		guard let now else {
			info.nowPlayingInfo = nil
			info.playbackState = .stopped
			return
		}
		// The car's Now Playing, laid out as MSeven does (Car.NowPlaying
		// line1..3): "CALL - Name", the QTH, the channel. A title is always
		// set: an empty one lets iOS hand the car to another app.
		var fields: [String: Any] = [
			MPMediaItemPropertyTitle: now.line1,
			MPMediaItemPropertyArtist: now.line2,
			MPMediaItemPropertyAlbumTitle: now.line3,
			MPNowPlayingInfoPropertyIsLiveStream: true,
			MPNowPlayingInfoPropertyMediaType: MPNowPlayingInfoMediaType.audio.rawValue,
		]
		if let art = artwork(now) {
			fields[MPMediaItemPropertyArtwork] = art
		}
		info.nowPlayingInfo = fields
		info.playbackState = now.playing ? .playing : (now.connected ? .paused : .stopped)
	}

	private var photoURL: String?
	private var photo: UIImage?
	private var artKey: String?
	private var art: MPMediaItemArtwork?
	private lazy var logo: UIImage? = UIImage(named: "AppIcon")?.fitted(to: 300)

	/// The station's QRZ photo, shrunk to 300 px: all Now Playing shows, and
	/// big photos fail to encode (MSeven).
	private func photo(_ now: Car.NowPlaying) -> UIImage? {
		guard let url = now.photo else { return nil }
		if url == photoURL { return photo }
		guard let data = now.photoBytes()?.toData() else { return nil }
		photoURL = url
		photo = UIImage(data: data)?.fitted(to: 300)
		return photo
	}

	/// Always a picture (CarPlay may not refresh the screen without one), and
	/// it carries the state instead of more words, as MSeven does: the photo
	/// framed green while the station talks, plain after; no photo, the icon,
	/// on green while they talk; the icon on red while we transmit.
	private func artwork(_ now: Car.NowPlaying) -> MPMediaItemArtwork? {
		let p = photo(now)
		let key = "\(now.transmitting)|\(p != nil ? photoURL ?? "" : "")|\(now.onAir)"
		if key == artKey { return art }
		let image: UIImage?
		if now.transmitting {
			image = logo?.on(.systemRed)
		} else if let p {
			image = now.onAir ? p.framed(.systemGreen) : p
		} else {
			image = now.onAir ? logo?.on(.systemGreen) : logo
		}
		artKey = key
		art = image.map { i in MPMediaItemArtwork(boundsSize: i.size) { _ in i } }
		return art
	}
}

private extension UIImage {
	private func render(_ draw: (CGRect) -> Void) -> UIImage {
		let format = UIGraphicsImageRendererFormat()
		format.scale = 1
		return UIGraphicsImageRenderer(size: size, format: format).image { _ in draw(CGRect(origin: .zero, size: size)) }
	}

	func fitted(to side: CGFloat) -> UIImage {
		let scale = min(1, side / max(size.width, size.height))
		let target = CGSize(width: (size.width * scale).rounded(), height: (size.height * scale).rounded())
		let format = UIGraphicsImageRendererFormat()
		format.scale = 1
		return UIGraphicsImageRenderer(size: target, format: format).image { _ in draw(in: CGRect(origin: .zero, size: target)) }
	}

	/// The image over a solid colour.
	func on(_ color: UIColor) -> UIImage {
		render { r in
			color.setFill()
			UIRectFill(r)
			draw(in: r)
		}
	}

	/// A 6 px rounded frame over the image, its corners cut to match (MSeven's).
	func framed(_ color: UIColor) -> UIImage {
		render { r in
			UIBezierPath(roundedRect: r, cornerRadius: 7).addClip()
			draw(in: r)
			let edge = UIBezierPath(roundedRect: r.insetBy(dx: 3, dy: 3), cornerRadius: 7)
			edge.lineWidth = 6
			color.setStroke()
			edge.stroke()
		}
	}
}

private extension KotlinByteArray {
	func toData() -> Data {
		let n = Int(size)
		var bytes = [UInt8](repeating: 0, count: n)
		for i in 0..<n { bytes[i] = UInt8(bitPattern: get(index: Int32(i))) }
		return Data(bytes)
	}
}

/// The CarPlay screen, laid out as MSeven's: four tabs (Channels, Heard,
/// Receiving, Settings) and Now Playing with a (+) that logs the shown
/// station to QRZ and the album/artist button for its details. Every list
/// is refreshed in place (updateSections), never swapped: a swap resets the
/// driver's scroll position (MSeven). What anything does is shared Kotlin
/// (Car), as Android Auto's is.
@objc(CarSceneDelegate)
final class CarSceneDelegate: UIResponder, CPTemplateApplicationSceneDelegate, CPNowPlayingTemplateObserver {
	private var controller: CPInterfaceController?
	private var channels: CPListTemplate?
	private var heard: CPListTemplate?
	private var receiving: CPListTemplate?
	private var settings: CPListTemplate?
	/// The station details pushed, and whose.
	private var details: (template: CPListTemplate, call: String)?
	private var logButton: CPNowPlayingAddToLibraryButton?
	private var watch: CarWatch?

	func templateApplicationScene(_ scene: CPTemplateApplicationScene, didConnect controller: CPInterfaceController) {
		self.controller = controller
		MainActor.assumeIsolated {
			MediaControls.shared.start()
			// Configured before didConnect returns (Apple's CarPlay guide).
			let nowPlaying = CPNowPlayingTemplate.shared
			nowPlaying.isUpNextButtonEnabled = false
			nowPlaying.isAlbumArtistButtonEnabled = true
			let log = CPNowPlayingAddToLibraryButton { [weak self] _ in
				Task { @MainActor in self?.logShown() }
			}
			logButton = log
			nowPlaying.updateNowPlayingButtons([log])
			nowPlaying.add(self)

			let channels = tab("Channels", "antenna.radiowaves.left.and.right")
			let heard = tab("Heard", "clock.arrow.circlepath")
			let receiving = tab("Receiving", "play.circle.fill")
			let settings = tab("Settings", "gear")
			(self.channels, self.heard, self.receiving, self.settings) = (channels, heard, receiving, settings)
			refresh()
			controller.setRootTemplate(CPTabBarTemplate(templates: [channels, heard, receiving, settings]), animated: false, completion: nil)
			watch = Car.shared.watchScreens { [weak self] in self?.refresh() }
		}
	}

	func templateApplicationScene(_ scene: CPTemplateApplicationScene, didDisconnectInterfaceController controller: CPInterfaceController) {
		MainActor.assumeIsolated {
			watch?.cancel()
			CPNowPlayingTemplate.shared.remove(self)
		}
		watch = nil
		channels = nil
		heard = nil
		receiving = nil
		settings = nil
		details = nil
		logButton = nil
		self.controller = nil
	}

	@MainActor
	private func tab(_ title: String, _ symbol: String) -> CPListTemplate {
		let t = CPListTemplate(title: title, sections: [])
		t.tabTitle = title
		t.tabImage = UIImage(systemName: symbol)
		return t
	}

	@MainActor
	private func refresh() {
		channels?.updateSections(channelSections())
		heard?.updateSections(heardSections())
		receiving?.updateSections(receivingSections())
		settings?.updateSections(settingsSections())
		if let d = details { d.template.updateSections(detailSections(d.call)) }
		if let log = logButton {
			let shown = Car.shared.nowPlaying()?.call
			let selected = shown.map { Car.shared.isLogged(call: $0) } ?? false
			if log.isSelected != selected {
				log.isSelected = selected
				CPNowPlayingTemplate.shared.updateNowPlayingButtons([log])
			}
		}
	}

	// MARK: Channels

	/// The connected channel first, then every channel under its mode
	/// (DMR, YSF, ...), as Android Auto's tabs group them.
	@MainActor
	private func channelSections() -> [CPListSection] {
		let all = Car.shared.items()
		var sections: [CPListSection] = []
		if let on = all.first(where: { $0.playing }) {
			sections.append(CPListSection(items: [channelItem(on)], header: "Connected", sectionIndexTitle: nil))
		}
		var modes: [String] = []
		for i in all where !modes.contains(i.`protocol`) { modes.append(i.`protocol`) }
		for mode in modes {
			let items = all.filter { $0.`protocol` == mode }.map(channelItem)
			sections.append(CPListSection(items: items, header: mode.isEmpty ? "Channels" : mode, sectionIndexTitle: nil))
		}
		if all.isEmpty {
			sections.append(CPListSection(items: [note("No channels yet", "Add channels in Omnivox on your phone")]))
		}
		return limit(sections)
	}

	@MainActor
	private func channelItem(_ channel: Car.Item) -> CPListItem {
		let item = CPListItem(text: channel.title, detailText: channel.subtitle)
		item.isPlaying = channel.playing
		item.handler = { [weak self] _, done in
			Task { @MainActor in
				if let why = Car.shared.play(key: channel.key) {
					self?.tell(why)
				} else {
					self?.controller?.pushTemplate(CPNowPlayingTemplate.shared, animated: true, completion: nil)
				}
				done()
			}
		}
		return item
	}

	// MARK: Heard

	@MainActor
	private func heardSections() -> [CPListSection] {
		let all = Car.shared.heard()
		guard !all.isEmpty else {
			let why = Car.shared.connectedChannel() == nil ? "Connect a channel to hear stations" : "Stations appear here as they talk"
			return [CPListSection(items: [note("No stations heard yet", why)])]
		}
		let items = all.map { h -> CPListItem in
			let item = CPListItem(text: h.line1, detailText: h.line2, image: thumbnail(h.photo, h.photoBytes))
			item.isPlaying = h.onAir
			item.accessoryType = .disclosureIndicator
			item.handler = { [weak self] _, done in
				Task { @MainActor in
					self?.showDetails(h.call)
					done()
				}
			}
			return item
		}
		return limit([CPListSection(items: items, header: Car.shared.connectedChannel(), sectionIndexTitle: nil)])
	}

	// MARK: Receiving

	@MainActor
	private func receivingSections() -> [CPListSection] {
		var items: [CPListItem] = []
		let now = Car.shared.nowPlaying()
		let channel = Car.shared.connectedChannel()
		let open = CPListItem(text: channel.map { "Now Playing: \($0)" } ?? "Now Playing", detailText: channel == nil ? "Pick a channel to connect" : now?.line2)
		open.handler = { [weak self] _, done in
			Task { @MainActor in
				self?.controller?.pushTemplate(CPNowPlayingTemplate.shared, animated: true, completion: nil)
				done()
			}
		}
		items.append(open)
		if let now, let call = now.call {
			let station = CPListItem(text: (now.onAir ? "Talking: " : "Last heard: ") + now.line1, detailText: now.qth,
			                         image: thumbnail(now.photo, now.photoBytes))
			station.accessoryType = .disclosureIndicator
			station.handler = { [weak self] _, done in
				Task { @MainActor in
					self?.showDetails(call)
					done()
				}
			}
			items.append(station)
		}
		if channel != nil {
			items.append(disconnectItem())
		}
		return [CPListSection(items: items)]
	}

	// MARK: Settings

	@MainActor
	private func settingsSections() -> [CPListSection] {
		let muted = Car.shared.muted
		let mute = CPListItem(text: muted ? "Unmute Audio" : "Mute Audio", detailText: muted ? "Received audio is muted" : "Tap to mute received audio")
		mute.handler = { _, done in
			Task { @MainActor in
				Car.shared.muted = !Car.shared.muted
				done()
			}
		}
		let current = Car.shared.buttonMode
		let mode = CPListItem(text: "Play Button: \(current.label)", detailText: current.detail)
		mode.handler = { _, done in
			Task { @MainActor in
				_ = Car.shared.cycleButtonMode()
				done()
			}
		}
		var items = [mute, mode]
		if Car.shared.connectedChannel() != nil {
			items.append(disconnectItem())
		}
		return [CPListSection(items: items)]
	}

	@MainActor
	private func disconnectItem() -> CPListItem {
		let item = CPListItem(text: "Disconnect", detailText: Car.shared.connectedChannel())
		item.handler = { _, done in
			Task { @MainActor in
				_ = Car.shared.disconnect()
				done()
			}
		}
		return item
	}

	// MARK: Station details

	/// A station's details, with Log to QRZ; kept up to date while shown.
	@MainActor
	private func showDetails(_ call: String) {
		let template = CPListTemplate(title: call, sections: detailSections(call))
		details = (template, call)
		controller?.pushTemplate(template, animated: true, completion: nil)
	}

	@MainActor
	private func detailSections(_ call: String) -> [CPListSection] {
		guard let h = Car.shared.heard().first(where: { $0.call == call }) else {
			return [CPListSection(items: [note(call, "No longer in this channel's heard list")])]
		}
		var items: [CPListItem] = []
		let top = CPListItem(text: h.line1, detailText: h.onAir ? "Talking now" : "Heard \(h.at)", image: thumbnail(h.photo, h.photoBytes, side: 160))
		top.isEnabled = false
		items.append(top)
		if let qth = h.qth { items.append(note("QTH", qth)) }
		if let grid = h.grid { items.append(note("Grid", grid)) }
		items.append(note("Channel", h.channel))
		items.append(logItem(call))
		return [CPListSection(items: items)]
	}

	@MainActor
	private func logItem(_ call: String) -> CPListItem {
		if Car.shared.isLogged(call: call) { return note("Logged to QRZ", "\(call) is in your QRZ logbook") }
		if Car.shared.isLogging(call: call) { return note("Logging to QRZ…", call) }
		if !Car.shared.canLog { return note("Log to QRZ", "Add your QRZ Logbook API key in Omnivox Settings on your phone") }
		let item = CPListItem(text: "Log to QRZ", detailText: "Add \(call) to your QRZ logbook")
		item.handler = { [weak self] _, done in
			Task { @MainActor in
				self?.log(call)
				done()
			}
		}
		return item
	}

	// MARK: Logging

	/// Now Playing's (+): logs the station shown.
	@MainActor
	private func logShown() {
		guard let call = Car.shared.nowPlaying()?.call else {
			tell("No station heard yet to log.")
			return
		}
		log(call)
	}

	@MainActor
	private func log(_ call: String) {
		Car.shared.log(call: call) { [weak self] err in
			MainActor.assumeIsolated {
				if let err { self?.tell(err) }
				self?.refresh()
			}
		}
		refresh()
	}

	// MARK: Now Playing's buttons

	nonisolated func nowPlayingTemplateAlbumArtistButtonTapped(_ nowPlayingTemplate: CPNowPlayingTemplate) {
		Task { @MainActor in
			if let call = Car.shared.nowPlaying()?.call {
				self.showDetails(call)
			}
		}
	}

	nonisolated func nowPlayingTemplateUpNextButtonTapped(_ nowPlayingTemplate: CPNowPlayingTemplate) {}

	// MARK: Helpers

	/// A row to read, not tap.
	@MainActor
	private func note(_ text: String, _ detail: String?) -> CPListItem {
		let item = CPListItem(text: text, detailText: detail)
		item.isEnabled = false
		return item
	}

	/// Within what this car allows: it may show fewer rows than the phone has.
	@MainActor
	private func limit(_ sections: [CPListSection]) -> [CPListSection] {
		var left = Int(CPListTemplate.maximumItemCount)
		var out: [CPListSection] = []
		for s in sections.prefix(Int(CPListTemplate.maximumSectionCount)) where left > 0 {
			let items = Array(s.items.prefix(left))
			left -= items.count
			out.append(items.count == s.items.count ? s : CPListSection(items: items, header: s.header, sectionIndexTitle: nil))
		}
		return out
	}

	private var thumbs: [String: UIImage] = [:]

	/// The station's QRZ photo, small, once it has downloaded.
	@MainActor
	private func thumbnail(_ url: String?, _ bytes: () -> KotlinByteArray?, side: CGFloat = 80) -> UIImage? {
		guard let url else { return nil }
		let key = "\(url)|\(side)"
		if let t = thumbs[key] { return t }
		guard let data = bytes()?.toData(), let image = UIImage(data: data)?.fitted(to: side) else { return nil }
		if thumbs.count > 60 { thumbs.removeAll() }
		thumbs[key] = image
		return image
	}

	/// Something to fix on the phone, or a logging failure.
	@MainActor
	private func tell(_ why: String) {
		let alert = CPAlertTemplate(titleVariants: [why], actions: [
			CPAlertAction(title: "OK", style: .cancel) { [weak self] _ in
				self?.controller?.dismissTemplate(animated: true, completion: nil)
			},
		])
		controller?.presentTemplate(alert, animated: true, completion: nil)
	}
}
