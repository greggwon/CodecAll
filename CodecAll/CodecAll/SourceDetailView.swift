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
	/// Playback gain in dB, app-wide.
	@AppStorage("outputGainDB") private var outputGainDB = 12.0
	@AppStorage("outputHighPass") private var outputHighPass = true
	@AppStorage("outputLowPass") private var outputLowPass = false
	@AppStorage("outputLowMidCut") private var outputLowMidCut = false
	@AppStorage("recordTransmissions") private var recordTransmissions = false
	@AppStorage("txHighPass") private var txHighPass = true
	@AppStorage("txLowMidCut") private var txLowMidCut = true
	@AppStorage("txVoiceProcessing") private var txVoiceProcessing = false
	@AppStorage("txCompressor") private var txCompressor = false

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
							connections.connect(item)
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
					PushToTalk(active: conn.echoTesting, enabled: !conn.transmitting && !conn.echoPlaying,
							   title: "Hold for Echo Test", activeTitle: conn.echoPlaying ? "Playing" : "Recording",
							   icon: "arrow.uturn.backward") { down in
						if down {
							conn.startEchoTest(item)
						} else {
							conn.stopEchoTest()
						}
					}
					.help("Records the microphone through this mode's vocoder and plays it back on release; nothing is sent")
					Spacer()
					LabeledContent("Sent frames", value: "\(conn.txFrames)")
				}
				if conn.echoPlaying {
					Text("Playing back the echo test")
						.font(.callout)
						.foregroundStyle(.secondary)
				}
				if conn.transmitting || conn.echoTesting || conn.txFrames > 0 {
					LabeledContent("Mic level", value: String(format: "%.0f dBFS", conn.micLevelDBFS))
					LabeledContent("Mic input level", value: conn.micInputDB.map { String(format: "%.0f dB", $0) } ?? "not adjustable")
					if let gr = conn.micCompDB {
						LabeledContent("Compressor", value: gr >= 0.5 ? String(format: "-%.0f dB", gr) : "—")
					}
					if conn.micLimiting {
						Text("AGC turning the mic input level down: it is high")
							.font(.callout)
							.foregroundStyle(.orange)
					}
				}
				Toggle("Mic HPF 200 Hz", isOn: $txHighPass)
				Toggle("Mic cut 350 Hz (-5 dB)", isOn: $txLowMidCut)
				Toggle("Mic compressor (3:1, above your normal speech)", isOn: $txCompressor)
				Toggle("Mic noise suppression (Apple voice processing)", isOn: $txVoiceProcessing)
				Toggle("Record transmissions", isOn: $recordTransmissions)
				if let err = conn.txError {
					Text(err)
						.font(.callout)
						.foregroundStyle(.red)
				} else if let advice = conn.txAdvice, !conn.transmitting {
					Text(advice)
						.font(.callout)
						.foregroundStyle(.orange)
				} else if conn.isActive && !conn.canTransmit {
					Text("Transmit is not available for this  codec yet.")
						.font(.callout)
						.foregroundStyle(.secondary)
				}
			}
			Section("Audio") {
				Toggle("Mute", isOn: Bindable(conn).muted)
				Toggle("HPF 180 Hz", isOn: $outputHighPass)
				Toggle("Cut 250 Hz (-4 dB)", isOn: $outputLowMidCut)
				Toggle("LPF 3 kHz", isOn: $outputLowPass)
				LabeledContent("Output gain") {
					HStack {
						Slider(value: $outputGainDB, in: 0...24, step: 1)
							.frame(maxWidth: 220)
						Text(String(format: "+%.0f dB", outputGainDB))
							.monospacedDigit()
							.frame(width: 52, alignment: .trailing)
					}
				}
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
		.onAppear {
			conn.outputGainDB = outputGainDB
			conn.outputHighPass = outputHighPass
			conn.outputLowPass = outputLowPass
			conn.outputLowMidCut = outputLowMidCut
			conn.recordTransmissions = recordTransmissions
			conn.txHighPass = txHighPass
			conn.txLowMidCut = txLowMidCut
			conn.txVoiceProcessing = txVoiceProcessing
			conn.txCompressor = txCompressor
		}
		.onChange(of: outputGainDB) { conn.outputGainDB = outputGainDB }
		.onChange(of: outputHighPass) { conn.outputHighPass = outputHighPass }
		.onChange(of: outputLowPass) { conn.outputLowPass = outputLowPass }
		.onChange(of: outputLowMidCut) { conn.outputLowMidCut = outputLowMidCut }
		.onChange(of: recordTransmissions) { conn.recordTransmissions = recordTransmissions }
		.onChange(of: txHighPass) { conn.txHighPass = txHighPass }
		.onChange(of: txLowMidCut) { conn.txLowMidCut = txLowMidCut }
		.onChange(of: txVoiceProcessing) { conn.txVoiceProcessing = txVoiceProcessing }
		.onChange(of: txCompressor) { conn.txCompressor = txCompressor }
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
	var title = "Hold to Talk"
	var activeTitle = "Transmitting"
	var icon = "mic.fill"
	let changed: (Bool) -> Void
	@State private var pressed = false

	var body: some View {
		Label(active ? activeTitle : title, systemImage: icon)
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
		case .dstar: return "Reflector"
		default: return "ID"
		}
	}

	var body: some View {
		Section(src.codecId.codec.rawValue.uppercased()) {
			TextField(idLabel,
					  text: $src.codecId.sourceId)
			TextField("Host", text: $src.host)
			TextField("Port", value: $src.port, format: .number.grouping(.never))
			if let ds = src as? DSTARSource {
				ModuleField(ds: ds)
			}
			if let dmr = src as? DMRSource {
				TalkgroupField(dmr: dmr)
			}
			if let nxdn = src as? NXDNSource {
				NXDNIDField(nxdn: nxdn)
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

private struct NXDNIDField: View {
	@Bindable var nxdn: NXDNSource

	var body: some View {
		TextField("NXDN ID (for TX)", value: $nxdn.radioID, format: .number.grouping(.never))
	}
}

private struct ModuleField: View {
	@Bindable var ds: DSTARSource

	var body: some View {
		TextField("Module", text: $ds.module)
	}
}
