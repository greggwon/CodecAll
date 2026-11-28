//
//  AudioSpectrumView.swift
//  CodecAll
//
//  The Spectrum tab: the microphone spectrum as the encoder gets it, with
//  the talk and echo test buttons and the levels, so the audio can be
//  watched while speaking.
//

import SwiftUI

struct AudioSpectrumView: View {
	let item: CodecSource
	@Environment(ConnectionStore.self) private var connections

	var body: some View {
		let conn = connections.connection(for: item)
		Form {
			Section {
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
					Spacer()
				}
				if conn.transmitting || conn.echoTesting || conn.txFrames > 0 {
					LabeledContent("Mic level", value: String(format: "%.0f dBFS", conn.micLevelDBFS))
					LabeledContent("Mic input level", value: conn.micInputDB.map { String(format: "%.0f dB", $0) } ?? "not adjustable")
				}
			}
			Section("Microphone spectrum (encoder input)") {
				if let spectrum = conn.micSpectrum {
					SpectrumView(spectrum: spectrum)
				} else {
					Text("Hold to Talk or Hold for Echo Test to see the spectrum.")
						.foregroundStyle(.secondary)
				}
			}
		}
		.formStyle(.grouped)
	}
}
