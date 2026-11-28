//
//  SpectrumView.swift
//  CodecAll
//
//  The microphone spectrum (SpectrumAnalyzer) from 0 Hz to the 4 kHz
//  Nyquist limit: live, speech average and noise floor, -100 to 0 dBFS
//  per bin. The band from 3.4 kHz up is shaded: the resampler's
//  transition band, where anything left over folds back from above
//  4 kHz and is heard as clicks and hiss.
//

import SwiftUI

struct SpectrumView: View {
	let spectrum: SpectrumSnapshot
	private let topDB: Float = 0
	private let bottomDB: Float = -100
	private let nyquist = 4000.0
	private let nearNyquist = 3400.0

	var body: some View {
		VStack(alignment: .leading, spacing: 4) {
			Canvas { ctx, size in
				let x = { (hz: Double) in CGFloat(hz / nyquist) * size.width }
				let y = { (db: Float) in CGFloat((topDB - max(min(db, topDB), bottomDB)) / (topDB - bottomDB)) * size.height }
				ctx.fill(Path(CGRect(x: x(nearNyquist), y: 0, width: size.width - x(nearNyquist), height: size.height)),
						 with: .color(.red.opacity(0.08)))
				var grid = Path()
				for hz in stride(from: 500.0, to: nyquist, by: 500) {
					grid.move(to: CGPoint(x: x(hz), y: 0))
					grid.addLine(to: CGPoint(x: x(hz), y: size.height))
				}
				for db in stride(from: Float(-20), to: bottomDB, by: -20) {
					grid.move(to: CGPoint(x: 0, y: y(db)))
					grid.addLine(to: CGPoint(x: size.width, y: y(db)))
				}
				ctx.stroke(grid, with: .color(.secondary.opacity(0.25)), lineWidth: 0.5)
				for (curve, color, width) in [(spectrum.noise, Color.gray, 1.0), (spectrum.speech, Color.orange, 1.5),
											  (spectrum.live, Color.accentColor, 1.0)] {
					var path = Path()
					for (k, db) in curve.enumerated() {
						let p = CGPoint(x: x(Double(k) * SpectrumAnalyzer.hzPerBin), y: y(db))
						k == 0 ? path.move(to: p) : path.addLine(to: p)
					}
					ctx.stroke(path, with: .color(color), lineWidth: width)
				}
				for hz in [1000.0, 2000.0, 3000.0] {
					ctx.draw(Text("\(Int(hz / 1000)) kHz").font(.caption2).foregroundStyle(.secondary),
							 at: CGPoint(x: x(hz), y: size.height - 6))
				}
				for db in stride(from: Float(-20), to: bottomDB, by: -20) {
					ctx.draw(Text("\(Int(db))").font(.caption2).foregroundStyle(.secondary),
							 at: CGPoint(x: 12, y: y(db) - 6))
				}
			}
			.frame(height: 180)
			.background(.background.secondary, in: RoundedRectangle(cornerRadius: 4))
			HStack(spacing: 12) {
				legend("Live", .accentColor)
				legend("Speech", .orange)
				legend("Noise floor", .gray)
				Spacer()
				Text(summary)
					.monospacedDigit()
			}
			.font(.caption)
			.foregroundStyle(.secondary)
		}
	}

	/// Speech and noise in the voice band and near Nyquist.
	private var summary: String {
		let n = SpectrumAnalyzer.band(spectrum.noise, 300, 3400)
		let nn = SpectrumAnalyzer.band(spectrum.noise, nearNyquist, nyquist)
		guard spectrum.speechHops > 0 else {
			return String(format: "noise %.0f dBFS, 3.4-4 kHz %.0f", n, nn)
		}
		let s = SpectrumAnalyzer.band(spectrum.speech, 300, 3400)
		let sn = SpectrumAnalyzer.band(spectrum.speech, nearNyquist, nyquist)
		return String(format: "300-3400 Hz: speech %.0f, noise %.0f (SNR %.0f)  3.4-4 kHz: speech %.0f, noise %.0f",
					  s, n, s - n, sn, nn)
	}

	private func legend(_ name: String, _ color: Color) -> some View {
		HStack(spacing: 4) {
			Rectangle().fill(color).frame(width: 12, height: 2)
			Text(name)
		}
	}
}
