//
//  MicVolume.swift
//  CodecAll
//
//  The input level of the default input device (System Settings › Sound ›
//  Input), which MicAGC turns down or up. Changes stay after transmitting:
//  it is the user's own setting.
//

import CoreAudio
import Foundation

struct MicVolume {
	let device: AudioObjectID
	/// Channels the level is set on: the main element, or each channel
	/// when the device only has per-channel controls.
	private let elements: [AudioObjectPropertyElement]
	/// The device takes decibels; otherwise a 0...1 scalar, taken as
	/// amplitude.
	private let decibels: Bool
	/// Range of the setting, dB.
	let minDB: Double
	let maxDB: Double

	/// The default input device's level control, if it has one that can
	/// be set.
	static func defaultInput() -> MicVolume? {
		var device = AudioObjectID(kAudioObjectUnknown)
		var size = UInt32(MemoryLayout<AudioObjectID>.size)
		var addr = AudioObjectPropertyAddress(mSelector: kAudioHardwarePropertyDefaultInputDevice,
											  mScope: kAudioObjectPropertyScopeGlobal,
											  mElement: kAudioObjectPropertyElementMain)
		guard AudioObjectGetPropertyData(AudioObjectID(kAudioObjectSystemObject), &addr, 0, nil, &size, &device) == noErr,
			  device != kAudioObjectUnknown else { return nil }
		for decibels in [true, false] {
			let selector = decibels ? kAudioDevicePropertyVolumeDecibels : kAudioDevicePropertyVolumeScalar
			for elements in [[kAudioObjectPropertyElementMain], [1, 2], [1]] as [[AudioObjectPropertyElement]] {
				guard elements.allSatisfy({ settable(device, selector, $0) }) else { continue }
				var lo = -40.0, hi = 0.0
				if decibels {
					var range = AudioValueRange()
					var size = UInt32(MemoryLayout<AudioValueRange>.size)
					var addr = address(kAudioDevicePropertyVolumeRangeDecibels, elements[0])
					guard AudioObjectGetPropertyData(device, &addr, 0, nil, &size, &range) == noErr else { continue }
					lo = range.mMinimum
					hi = range.mMaximum
				}
				return MicVolume(device: device, elements: elements, decibels: decibels, minDB: lo, maxDB: hi)
			}
		}
		return nil
	}

	/// The level now, dB.
	var db: Double {
		var v = Float32(0)
		var size = UInt32(MemoryLayout<Float32>.size)
		var addr = Self.address(selector, elements[0])
		guard AudioObjectGetPropertyData(device, &addr, 0, nil, &size, &v) == noErr else { return maxDB }
		return decibels ? Double(v) : 20 * log10(max(Double(v), 0.01))
	}

	/// Sets the level (within range); returns the level the device took.
	@discardableResult
	func set(db: Double) -> Double {
		let want = min(max(db, minDB), maxDB)
		var v = Float32(decibels ? want : pow(10, want / 20))
		for e in elements {
			var addr = Self.address(selector, e)
			AudioObjectSetPropertyData(device, &addr, 0, nil, UInt32(MemoryLayout<Float32>.size), &v)
		}
		return self.db
	}

	private var selector: AudioObjectPropertySelector {
		decibels ? kAudioDevicePropertyVolumeDecibels : kAudioDevicePropertyVolumeScalar
	}

	private static func address(_ selector: AudioObjectPropertySelector,
								_ element: AudioObjectPropertyElement) -> AudioObjectPropertyAddress {
		AudioObjectPropertyAddress(mSelector: selector, mScope: kAudioDevicePropertyScopeInput, mElement: element)
	}

	private static func settable(_ device: AudioObjectID, _ selector: AudioObjectPropertySelector,
								 _ element: AudioObjectPropertyElement) -> Bool {
		var addr = address(selector, element)
		guard AudioObjectHasProperty(device, &addr) else { return false }
		var ok: DarwinBoolean = false
		return AudioObjectIsPropertySettable(device, &addr, &ok) == noErr && ok.boolValue
	}
}
