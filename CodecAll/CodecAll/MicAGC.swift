//
//  MicAGC.swift
//  CodecAll
//
//  Automatic gain control for the microphone before the voice encoder.
//
//  - The samples are never scaled. The AGC turns the microphone's own
//    input level (MicVolume, System Settings › Sound › Input) down or up,
//    so an over-driven microphone is fixed where it over-drives and room
//    noise is never multiplied in software. Earlier versions scaled the
//    samples: a 0 dB limiter with a 260 ms look-ahead and an 18 dB gate
//    in pauses, and before that a leveller that lifted quiet input up to
//    19 dB, room noise with it.
//  - Level: the RMS of each 20 ms frame in dBFS. Speech frames (within
//    gateDB of the running level) update a slow average (about 0.4 s
//    either way), for display.
//  - Gain staging, as an engineer sets a performer's preamp at the sound
//    check: listen to checkFrames voiced frames (1.5 s of speech), take
//    the typical level (median frame) and the loud level (95th
//    percentile), and set the input once so the typical level sits at
//    targetDBFS (-30, the middle of -35 to -25) without the loud level
//    going over peakDBFS (-20). Then leave it: speech moving about is
//    the performance, not a fault. After that a slow PID loop holds it:
//    once per pidFrames voiced frames (1 s of speech) it judges the last
//    pidWindow voiced frames (5 s, kept relative to the input setting so
//    a change does not empty it) the same way, and moves the input by
//    kp, ki, kd on that error, at most pidStepDB (a level that keeps
//    moving by several dB is worse than one a little off), nothing
//    within pidDeadbandDB. An error of recheckDB or more (the speaker
//    moved), in the last recheckFrames (2 s) and the same way in the
//    window, is put right in one move, as the check does, and the window
//    restarts from those 2 s; ramped, it took five 3 dB moves in five
//    seconds. It corrects recheckGain (0.7) of the error, since 2 s of
//    speech is a noisy measure, and leaves the rest to the loop.
//    Simulated, these settings make 2.2 input changes per over (the
//    check included; most make 1 to 3, the worst 7) where the 1.5 dB
//    trims made 6. Gains tuned by simulation on W5GGW's P25 over
//    of 2026-11-28 (speech -56 dBFS at -12 dB), the 11-27 DMR and YSF
//    overs and VCTK speech from -60 to -15 dBFS with 10 dB jumps
//    mid-over. Neither the check nor the loop turns the input down while
//    typical speech is under the target, nor further than puts it at
//    the target: loud syllables over soft speech are the compressor's
//    job. The room's noise floor is held at or under noisyDBFS
//    (-55) as long as typical speech stays over softDBFS (-40): loud
//    room noise means the input is too high, and the fix for the rest
//    is a closer microphone. The setting stays on the device, so the next
//    transmission starts staged and the check usually changes nothing.
//    Unvoiced frames (pauses, room noise) are never counted, so silence
//    never turns the input up. Riding raw frame levels every 200 ms
//    fought itself: syllables peak 15-18 dB over the mean, and it made
//    36 changes in 16 s (W5GGW, REF069 2026-11-13).
//    Other stations, decoded from YSF net captures (55 talkers), have
//    their median speech at -41 dBFS (half of them -45 to -36); at
//    -30 dBFS the YSF22022 parrot reported "The level is a bit loud".
//  - Over-drive: a sample peak at clipDBFS, or a frame over hotDBFS,
//    drops the input clipStepDB at once: the preamp is distorting. Once
//    per overDriveFrames (3 s): frames already in flight and the next
//    syllables are still loud, and dropping again on each of them took
//    the input down 18 dB in half a second. hotDBFS is -9: at -12,
//    ordinary syllable peaks of speech at the target set it off.
//  - Settle: frames in flight were captured at the old level, so nothing
//    is counted for settleFrames after a change.
//  - Noise: the room's noise floor is the quietest frame of the last
//    noiseWindow frames (2 s), ignoring digital silence. The microphone's
//    floor from earlier transmissions (priorNoiseDBFS, kept by
//    AudioInput) caps the estimate at prior + 6 dB for the first second,
//    in case speech starts at once. Frames within openDB of the floor are
//    not speech.
//  - Advice: after a transmission, the speaker is told when the AGC
//    turned the input down (while transmitting, isLimiting shows it too)
//    or up, when the speech was soft (under softDBFS) and the input could
//    go no higher, and when the background noise was strong (floor within
//    noisySNRDB of the speech, or above noisyDBFS).
//

import Foundation

struct MicAGC {
	/// Where the typical (median) speech frame is put, and the most the
	/// loud (95th percentile) frames may reach.
	var targetDBFS: Double = -30
	var peakDBFS: Double = -20
	/// Voiced frames heard before the first setting (1.5 s of speech).
	var checkFrames = 75
	/// Afterwards, the PID loop: voiced frames per update (1 s of speech)
	/// and judged (3 s), gains (per update, dB of input per dB of error),
	/// the error it leaves alone and the largest move.
	var pidFrames = 50
	var pidWindow = 250
	var kp: Double = 0.3
	var ki: Double = 0.1
	var kd: Double = 0.2
	var pidDeadbandDB: Double = 3
	var pidStepDB: Double = 3
	/// An error this large (the speaker moved) is corrected in one move,
	/// like the check, instead of ramped.
	var recheckDB: Double = 8
	/// Voiced frames the recheck judges (2 s): the 5 s window takes too
	/// long to cross over.
	var recheckFrames = 100
	/// Share of the recheck's error it corrects (2 s of speech is noisy).
	var recheckGain: Double = 0.7
	/// The first setting is skipped when this close.
	var checkDeadbandDB: Double = 2
	/// A sample peak this high is clipping (or about to), and a frame
	/// this loud is over-driven.
	var clipDBFS: Double = -1
	var hotDBFS: Double = -9
	var clipStepDB: Double = 6
	/// Least time between over-drive turn-downs (3 s).
	var overDriveFrames = 150
	/// Frames ignored after a change (100 ms).
	var settleFrames = 5
	/// isLimiting stays on this long after a turn-down (1 s).
	var limitingFrames = 50
	/// Per-frame fraction by which the average follows speech frames.
	var smoothing: Double = 0.05
	/// Frames more than this far below the average count as pauses.
	var gateDB: Double = 20
	/// Frames this far above the noise floor count as speech.
	var openDB: Double = 9
	/// Speech below this is reported as soft (most stations: -45 to -36).
	var softDBFS: Double = -40
	/// Noise floor within this of the speech, or above noisyDBFS, is
	/// reported as strong background noise.
	var noisySNRDB: Double = 20
	var noisyDBFS: Double = -55
	/// Voiced frames needed to judge (0.5 s).
	var adviceFrames = 25
	/// This microphone's noise floor from earlier transmissions, if known.
	var priorNoiseDBFS: Double?
	/// Frames (20 ms each) over which the noise floor is the minimum.
	var noiseWindow = 100
	/// Frames quieter than this are digital silence, not room noise.
	var silenceDBFS: Double = -85

	/// The input level control, its setting (dB) at the start and now;
	/// nil when the device has none (the AGC then only reports).
	var range: ClosedRange<Double>?
	private(set) var startDB: Double = 0
	private(set) var inputDB: Double = 0

	/// Average speech level, for display.
	private(set) var levelDBFS: Double = -90
	/// Noise floor estimate, dBFS.
	private(set) var noiseDBFS: Double = -60
	private var started = false
	private var recent: [Double] = []
	private var settle = 0
	private var sinceDown = Int.max / 2
	private var sinceOverDrive = Int.max / 2
	/// Voiced frame levels since the last change, and whether the sound
	/// check is done.
	private var heard: [Double] = []
	private var checked = false
	private var sincePID = 0
	private var integral: Double = 0
	private var lastError: Double?
	/// Loud level of normal speech (95th percentile frame) at the input
	/// setting now, from the last check; sets MicCompressor's threshold.
	private(set) var loudDBFS: Double?
	/// Counts for this transmission (logged by AudioInput).
	private(set) var stats = Stats()
	struct Stats {
		var frames = 0, voiced = 0, clipped = 0
		var downs = 0, ups = 0
	}

	/// The AGC turned the input down within the last second.
	var isLimiting: Bool { sinceDown < limitingFrames }

	/// The input control and its setting when capture starts.
	mutating func begin(range: ClosedRange<Double>?, db: Double) {
		self.range = range
		startDB = db
		inputDB = db
		heard = []
		checked = false
		sincePID = 0
		integral = 0
		lastError = nil
	}

	/// The device took a new setting (it may round).
	mutating func inputChanged(to db: Double) {
		inputDB = db
		settle = settleFrames
	}

	/// Measures one frame; returns the input setting (dB) wanted now, if
	/// it should change.
	mutating func process(_ frame: [Int16]) -> Double? {
		guard !frame.isEmpty else { return nil }
		var sum = 0.0, peak = 0
		for s in frame {
			let v = Double(s)
			sum += v * v
			peak = max(peak, abs(Int(s)))
		}
		let level = 20 * log10(max((sum / Double(frame.count)).squareRoot(), 1e-3) / 32768)
		let framePeakDBFS = 20 * log10(max(Double(peak), 1) / 32768)

		// Noise floor: the quietest real frame of the last noiseWindow.
		if level > silenceDBFS {
			recent.append(level)
			if recent.count > noiseWindow {
				recent.removeFirst()
			}
			noiseDBFS = recent.min() ?? level
			if let prior = priorNoiseDBFS, recent.count < 50 {
				noiseDBFS = min(noiseDBFS, prior + 6)
			}
		}
		let voiced = level > silenceDBFS && level > noiseDBFS + openDB
		if !started {
			if voiced && level > -70 {
				levelDBFS = level
				started = true
			}
		} else if level > levelDBFS - gateDB && voiced {
			levelDBFS += smoothing * (level - levelDBFS)
		}
		let clipping = framePeakDBFS >= clipDBFS
		stats.frames += 1
		stats.voiced += voiced ? 1 : 0
		stats.clipped += clipping ? 1 : 0
		sinceDown += 1
		sinceOverDrive += 1

		guard let range else { return nil }
		if settle > 0 {
			settle -= 1
			return nil
		}
		if clipping || (voiced && level > hotDBFS) {
			guard inputDB > range.lowerBound, sinceOverDrive >= overDriveFrames else { return nil }
			stats.downs += 1
			sinceDown = 0
			sinceOverDrive = 0
			let want = max(inputDB - clipStepDB, range.lowerBound)
			loudDBFS = loudDBFS.map { $0 + want - inputDB }
			return want
		}
		guard voiced else { return nil }
		heard.append(level - inputDB)
		if heard.count > pidWindow {
			heard.removeFirst()
		}
		if !checked {
			guard heard.count >= checkFrames else { return nil }
			checked = true
			guard let change = wanted(), abs(change) >= checkDeadbandDB else { return nil }
			return move(change)
		}
		sincePID += 1
		guard sincePID >= pidFrames, heard.count >= pidWindow / 2 else { return nil }
		sincePID = 0
		guard let error = wanted() else { return nil }
		let derivative = lastError.map { error - $0 } ?? 0
		lastError = error
		guard abs(error) >= pidDeadbandDB else { return nil }
		if let recent = wanted(last: recheckFrames), abs(recent) >= recheckDB, recent * error > 0 {
			heard = Array(heard.suffix(recheckFrames))
			integral = 0
			lastError = nil
			return move(recheckGain * recent)
		}
		var change = kp * error + ki * (integral + error) + kd * derivative
		change = max(min(change, pidStepDB), -pidStepDB)
		// The integral grows only while the input can still move that way.
		let atLimit = change > 0 ? inputDB >= range.upperBound : inputDB <= range.lowerBound
		if !atLimit {
			integral = max(min(integral + error, 24), -24)
		}
		guard abs(change) >= 0.5 else { return nil }
		return move(change)
	}

	/// The input change that puts the voiced frames heard (relative to the
	/// setting) where they belong at the setting now.
	private mutating func wanted(last n: Int? = nil) -> Double? {
		guard !heard.isEmpty, range != nil else { return nil }
		let sorted = (n.map { Array(heard.suffix($0)) } ?? heard).sorted()
		let typical = sorted[sorted.count / 2] + inputDB
		let loud = sorted[sorted.count * 95 / 100] + inputDB
		loudDBFS = loud
		// Typical speech to the target, loud speech no higher than peakDBFS,
		// and the room no louder than noisyDBFS unless that would put the
		// speech under softDBFS: room noise loud in the input means the
		// input is too high (W5GGW 2026-11-13: fans at -50.5 dBFS with the
		// input at +11.8 dB, left there by earlier versions). (peakDBFS is
		// the setting; the frame's own peak was once named the same in
		// process and shadowed it, so this used whatever the last frame
		// peaked at: no rise at -56 dBFS, turn-downs at -41.)
		let forSpeech = min(targetDBFS - typical, peakDBFS - loud)
		var change = max(min(forSpeech, noisyDBFS - noiseDBFS), min(forSpeech, softDBFS - typical))
		if change < 0 {
			change = min(0, max(change, targetDBFS - typical))
		}
		return change
	}

	/// The new setting for a change, within range; nil if too small.
	private mutating func move(_ change: Double) -> Double? {
		guard let range else { return nil }
		let want = min(max(inputDB + change, range.lowerBound), range.upperBound)
		guard abs(want - inputDB) >= 0.5 else { return nil }
		loudDBFS = loudDBFS.map { $0 + want - inputDB }
		if want < inputDB {
			stats.downs += 1
			sinceDown = 0
		} else {
			stats.ups += 1
		}
		return want
	}

	/// The floor measured in this transmission, once there is a second
	/// of it to go on (for AudioInput to keep).
	var measuredNoiseDBFS: Double? {
		recent.count >= 50 ? recent.min() : nil
	}

	/// What to tell the speaker about this transmission, if anything.
	var advice: String? {
		var notes: [String] = []
		if inputDB < startDB - 0.5 {
			notes.append(String(format: "AGC turned the microphone input level down from %.0f to %.0f dB to fit your speech%@.",
								startDB, inputDB, stats.clipped > 0 ? " (it was clipping)" : ""))
		} else if inputDB > startDB + 0.5 {
			notes.append(String(format: "AGC turned the microphone input level up from %.0f to %.0f dB to fit your speech.", startDB, inputDB))
		}
		guard stats.voiced >= adviceFrames else { return notes.isEmpty ? nil : notes.joined(separator: "\n") }
		if levelDBFS < softDBFS {
			let how = range == nil ? "raise the microphone input level or move closer"
				: inputDB >= range!.upperBound - 0.5 ? "the input level is at its maximum: move closer"
				: "the AGC sets the input level from your first words, or move closer"
			notes.append(String(format: "Audio below %.0f dBFS (%.0f): %@ (aim for -35 to -25).", softDBFS, levelDBFS, how))
		}
		if noiseDBFS > levelDBFS - noisySNRDB || noiseDBFS > noisyDBFS {
			notes.append(String(format: "A lot of background noise (%.0f dB under the speech): move closer to the microphone%@.",
								levelDBFS - noiseDBFS, levelDBFS < softDBFS ? "" : " and lower its input level"))
		}
		return notes.isEmpty ? nil : notes.joined(separator: "\n")
	}
}
