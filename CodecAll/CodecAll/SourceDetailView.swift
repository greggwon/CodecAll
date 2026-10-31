//
//  SourceDetailView.swift
//  CodecAll
//

import SwiftUI
import SwiftData

/// Settings and connection controls for one CodecSource.
struct SourceDetailView: View {
	@Bindable var item: CodecSource
	@Environment(ConnectionStore.self) private var connections

	var body: some View {
		let conn = connections.connection(for: item)
		Form {
			if let src = item.src {
				SourceFields(src: src)
					.disabled(conn.isActive)
			}
			Section("Login") {
				TextField("Callsign", text: $item.user)
				if item.src?.codecId.codec == .dmr {
					SecureField("Hotspot password", text: $item.creds)
				}
			}
			.disabled(conn.isActive)
			Section("Connection") {
				HStack {
					StatusDot(status: conn.status)
					Text(statusText(conn.status))
						.textSelection(.enabled)
					Spacer()
					Button(conn.isActive ? "Disconnect" : "Connect") {
						if conn.isActive {
							conn.disconnect()
						} else {
							UserDefaults.standard.set(item.user, forKey: "lastCallsign")
							conn.connect(item)
						}
					}
					.keyboardShortcut(.defaultAction)
					.disabled(!conn.isActive && !canConnect)
				}
			}
			Section("Transmit") {
				HStack {
					PushToTalk(active: conn.transmitting, enabled: conn.canTransmit) { down in
						if down {
							conn.startTransmit(item)
						} else {
							conn.stopTransmit()
						}
					}
					Spacer()
					LabeledContent("Sent frames", value: "\(conn.txFrames)")
				}
				if conn.transmitting || conn.txFrames > 0 {
					LabeledContent("Mic level", value: String(format: "%.0f dBFS", conn.micLevelDBFS))
					LabeledContent("AGC gain", value: String(format: "%+.0f dB → %.0f dBFS",
																	conn.micGainDB, conn.micLevelDBFS + conn.micGainDB))
				}
				if let err = conn.txError {
					Text(err)
						.font(.callout)
						.foregroundStyle(.red)
				} else if conn.isActive && !conn.canTransmit {
					Text("Transmit is not available for this codec yet.")
						.font(.callout)
						.foregroundStyle(.secondary)
				}
			}
			Section("Audio") {
				Toggle("Mute", isOn: Bindable(conn).muted)
				if conn.ignoredFrames > 0 {
					LabeledContent("Ignored frames (own)", value: "\(conn.ignoredFrames)")
				}
				LabeledContent("Decoded frames", value: "\(conn.decodedFrames)")
				LabeledContent("Concealed frames", value: "\(conn.concealedFrames)")
				if let note = conn.voiceNote {
					Text(note)
						.font(.callout)
						.foregroundStyle(.secondary)
				}
				Button("Play test tone") {
					conn.playTestTone()
				}
			}
			Section("Activity") {
				LabeledContent("Talking now", value: conn.talker.map { conn.talkerIgnored ? "\($0) (ignored)" : $0 } ?? "—")
				LabeledContent("Packets", value: "\(conn.packets)")
				LabeledContent("Radio frames", value: "\(conn.radioFrames)")
				LabeledContent("Rejected frames", value: "\(conn.rejectedFrames)")
			}
			Section("Last Heard") {
				if !conn.lastHeard.isEmpty {
					ForEach(conn.lastHeard) { h in
						LabeledContent(h.who) {
							Text(h.at, style: .time)
						}
					}
				}
			}
		}
		.formStyle(.grouped)
		.navigationTitle(item.name)
	}

	private var canConnect: Bool {
		guard !item.user.isEmpty else { return false }
		return item.src?.codecId.codec != .dmr || !item.creds.isEmpty
	}

	private func statusText(_ s: SourceConnection.Status) -> String {
		switch s {
		case .disconnected: return "Disconnected"
		case .connecting: return "Connecting…"
		case .connected(let what): return what
		case .failed(let why): return why
		}
	}
}

/// Hold to talk: calls changed(true) on press and changed(false) on release.
struct PushToTalk: View {
	let active: Bool
	let enabled: Bool
	let changed: (Bool) -> Void
	@State private var pressed = false

	var body: some View {
		Label(active ? "Transmitting" : "Hold to Talk", systemImage: "mic.fill")
			.padding(.horizontal, 14)
			.padding(.vertical, 8)
			.foregroundStyle(enabled ? .white : .secondary)
			.background(active ? Color.red : (enabled ? Color.accentColor : Color.gray.opacity(0.3)),
						in: Capsule())
			.gesture(
				DragGesture(minimumDistance: 0)
					.onChanged { _ in
						guard enabled, !pressed else { return }
						pressed = true
						changed(true)
					}
					.onEnded { _ in
						guard pressed else { return }
						pressed = false
						changed(false)
					}
			)
			.accessibilityAddTraits(.isButton)
	}
}

struct StatusDot: View {
	let status: SourceConnection.Status

	var body: some View {
		Circle()
			.fill(color)
			.frame(width: 10, height: 10)
	}

	private var color: Color {
		switch status {
		case .disconnected: return .secondary
		case .connecting: return .yellow
		case .connected: return .green
		case .failed: return .red
		}
	}
}

/// Fields of the Source layer, plus the subclass's own.
private struct SourceFields: View {
	@Bindable var src: Source

	private var idLabel: String {
		switch src.codecId.codec {
		case .dmr: return "DMR ID"
		case .ysf: return "Reflector"
		case .nxdn: return "Talkgroup"
		default: return "ID"
		}
	}

	var body: some View {
		Section(src.codecId.codec.rawValue.uppercased()) {
			TextField(idLabel,
					  text: $src.codecId.sourceId)
			TextField("Host", text: $src.host)
			TextField("Port", value: $src.port, format: .number.grouping(.never))
			if let dmr = src as? DMRSource {
				TalkgroupField(dmr: dmr)
			}
		}
	}
}

private struct TalkgroupField: View {
	@Bindable var dmr: DMRSource

	var body: some View {
		TextField("Talkgroup", value: $dmr.talkgroup, format: .number.grouping(.never))
	}
}
