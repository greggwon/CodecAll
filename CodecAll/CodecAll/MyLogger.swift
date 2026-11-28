//
//  M17Logger.swift
//  MSeven
//
//  Created by gregg on 8/24/25.
//

import Foundation
import SwiftUI
import AVFoundation

enum LogLevel : Comparable {
	case finest, finer, fine, info, warning, error
}
struct LevelHolder {
	@State var level: LogLevel
	func setLevel(_ level: LogLevel ) {
		self.level = level
	}
}
final class MyLogger : Identifiable, Equatable, Hashable, Sendable {
	static func == (lhs: MyLogger, rhs: MyLogger) -> Bool {
		lhs.id == rhs.id
	}
	func hash(into hasher: inout Hasher) {
		hasher.combine(id)
	}
	var id: String { logger }
	static var areLogging: Bool = {
		// Auto-enable file logging when running under the debugger
		return isDebuggerAttached
	}()

	/// Detect if a debugger (Xcode) is attached via sysctl
	static let isDebuggerAttached: Bool = {
		var info = kinfo_proc()
		var size = MemoryLayout<kinfo_proc>.stride
		var mib: [Int32] = [CTL_KERN, KERN_PROC, KERN_PROC_PID, getpid()]
		let result = sysctl(&mib, UInt32(mib.count), &info, &size, nil, 0)
		return result == 0 && (info.kp_proc.p_flag & P_TRACED) != 0
	}()
	private static let loggersLock = NSLock()
	private static var _loggers: [String: MyLogger] = [:]
	static var loggers: [String: MyLogger] {
		get { loggersLock.withLock { _loggers } }
		set { loggersLock.withLock { _loggers = newValue } }
	}
	private let logger: String
	let level: LevelHolder = LevelHolder(level:.info)
	init( logger: String) {
		self.logger = logger
		level.level = .info
		Self.loggersLock.withLock { Self._loggers[logger] = self }
	}
	init( logger: String, level: LogLevel = .info ) {
		self.logger = logger
		self.level.level = level
		Self.loggersLock.withLock { Self._loggers[logger] = self }
	}
	func isLoggable(_ level: LogLevel ) -> Bool {
		self.level.level >= level
	}
	static func setLogging( _ how: Bool ) {
		areLogging = how
	}
	
	static func resetAllLogging() {
		Self.loggers.values.forEach() { $0.resetLogging() }
	}
	func setLevel(_ level: LogLevel ) {
		self.level.setLevel(level)
	}
	func resetLogging() {
		fileLock.lock(); defer { fileLock.unlock() }
		fileBytes = 0
		try? FileManager.default.removeItem(at: rotatedFileURL())
		do {
			try FileManager.default.removeItem(at: getFileURL())
		} catch {
			print("\(logger): Error resetting log file: \(error)")
		}
	}
	// SwiftUI binding helper for the static areLogging property
	static var areLoggingBinding: Binding<Bool> {
		Binding(
			get: { areLogging },
			set: { areLogging = $0 }
		)
	}

	// MARK: - Logging
	func getFileURL() -> URL {
		// Use the app's Documents directory in the sandbox
		Self.logDirectory.appendingPathComponent("\(logger).log")
	}

	/// The previous generation, kept for one rotation so a problem that
	/// straddles the cut isn't lost.
	func rotatedFileURL() -> URL {
		Self.logDirectory.appendingPathComponent("\(logger).1.log")
	}

	private static let logDirectory: URL =
		FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first!

	// MARK: - File limits
	//
	// Log files used to grow forever — four months and 11 MB for the audio
	// handler alone. Every limit below is enforced by discarding the oldest
	// lines; nothing is ever allowed to accumulate.

	/// One logger's file. Past this it becomes <name>.1.log (replacing the
	/// previous one) and a fresh file starts, so a logger holds at most two
	/// files on disk.
	static let maxFileBytes: UInt64 = 2 * 1024 * 1024
	/// Every log file together. Checked at launch and after each rotation;
	/// the least recently written go first.
	static let maxTotalBytes: UInt64 = 20 * 1024 * 1024
	/// Nothing older than this survives a launch.
	static let maxAge: TimeInterval = 7 * 24 * 60 * 60

	/// Serializes this logger's file writes — loggers are called from the
	/// audio, network and main threads at once.
	private let fileLock = NSLock()
	/// Bytes in the current file, so the cap costs an addition per line
	/// rather than a stat. nil until the first write reads the real size.
	nonisolated(unsafe) private var fileBytes: UInt64?
	private static let pruneLock = NSLock()

	/// File I/O runs here, off the caller's thread (main, audio, network)
	/// so no logging call waits on the disk. Serial: lines stay in order,
	/// and each append opens, writes and closes its handle in one step.
	private static let writeQueue = DispatchQueue(label: "org.wonderly.MSeven.M17Logger.write", qos: .utility)

	private func writeToFile(_ entry: String) {
		Self.writeQueue.async { [self] in
			guard let data = entry.data(using: .utf8) else { return }
			if appendCapped(entry, bytes: UInt64(data.count)) {
				// Outside fileLock: pruning takes every logger's lock, this
				// one included.
				Self.pruneLogFiles()
			}
		}
	}

	/// Append under fileLock, rotating first if the line would pass the
	/// cap. Returns whether it rotated.
	private func appendCapped(_ entry: String, bytes: UInt64) -> Bool {
		fileLock.lock(); defer { fileLock.unlock() }
		let url = getFileURL()
		let fm = FileManager.default
		var size = fileBytes ?? ((try? fm.attributesOfItem(atPath: url.path)[.size] as? UInt64) ?? 0)
		var rotated = false
		if size + bytes > Self.maxFileBytes {
			try? fm.removeItem(at: rotatedFileURL())
			do {
				try fm.moveItem(at: url, to: rotatedFileURL())
			} catch {
				// Can't keep the old generation — still never exceed the cap.
				print("\(logger): log rotation failed, discarding: \(error)")
				try? fm.removeItem(at: url)
			}
			size = 0
			rotated = true
		}
		do {
			try entry.appendToFile(url: url)
			size += bytes
		} catch {
			print("Failed to write to log file: \(error)")
		}
		fileBytes = size
		return rotated
	}

	/// Enforce the age and total-size limits across every log file.
	/// Called at launch and after each rotation.
	static func pruneLogFiles() {
		pruneLock.lock(); defer { pruneLock.unlock() }
		let fm = FileManager.default
		let keys: [URLResourceKey] = [.contentModificationDateKey, .fileSizeKey]
		guard let urls = try? fm.contentsOfDirectory(at: logDirectory, includingPropertiesForKeys: keys) else { return }
		var files: [(url: URL, date: Date, size: UInt64)] = urls
			.filter { $0.pathExtension == "log" }
			.compactMap { url in
				guard let v = try? url.resourceValues(forKeys: Set(keys)) else { return nil }
				return (url, v.contentModificationDate ?? .distantPast, UInt64(v.fileSize ?? 0))
			}
			.sorted { $0.date < $1.date }
		let cutoff = Date().addingTimeInterval(-maxAge)
		var total = files.reduce(0) { $0 + $1.size }
		var removed = 0
		while let oldest = files.first, oldest.date < cutoff || total > maxTotalBytes {
			try? fm.removeItem(at: oldest.url)
			total -= oldest.size
			files.removeFirst()
			removed += 1
		}
		if removed > 0 {
			// A logger whose current file was just deleted re-reads its
			// size on its next write.
			loggers.values.forEach { $0.forgetFileSize() }
			print("M17Logger: pruned \(removed) log file(s), \(total / 1024) KB remain")
		}
	}

	private func forgetFileSize() {
		fileLock.lock(); defer { fileLock.unlock() }
		fileBytes = nil
	}
	
	func warning( _ error: Error, message: @autoclosure () -> String ) {
		if level.level <= .warning {
			logWithLevel( .warning, message: "\(message()): \(error)" )
		}
	}
	
	func error( _ error: Error, message: @autoclosure () -> String ) {
		if level.level <= .error {
			logWithLevel( .error, message: "\(message()): \(error)" )
		}
	}

	// MARK: - Closure-based logging (lazy evaluation to avoid string construction overhead)
	func log(_ level: LogLevel, _ messageBuilder: @autoclosure () -> String) {
		if self.level.level <= level {
			logWithLevel(level, message: messageBuilder())
		}
	}

	// MARK: - Closure-based logging (lazy evaluation to avoid string construction overhead)
	func log(_ messageBuilder: @autoclosure () -> String) {
		if level.level <= .info {
			logWithLevel(.info, message: messageBuilder())
		}
	}

	func fine(_ messageBuilder: @autoclosure () -> String) {
		if level.level <= .fine {
			logWithLevel(.fine, message: messageBuilder())
		}
	}
	
	func finer(_ messageBuilder: @autoclosure () -> String) {
		if level.level <= .finer {
			logWithLevel(.finer, message: messageBuilder())
		}
	}
	
	func finest(_ messageBuilder: @autoclosure () -> String) {
		if level.level <= .finest {
			logWithLevel(.finest, message: messageBuilder())
		}
	}
	
	func info(_ messageBuilder: @autoclosure () -> String) {
		if level.level <= .info {
			logWithLevel(.info, message: messageBuilder())
		}
	}
	
	func warning(_ messageBuilder: @autoclosure () -> String) {
		if level.level <= .warning {
			logWithLevel(.warning, message: messageBuilder())
		}
	}
	
	func error(_ messageBuilder: @autoclosure () -> String) {
		if level.level <= .error {
			logWithLevel(.error, message: messageBuilder())
		}
	}

	/// One formatter for every line — creating a DateFormatter per log
	/// call is expensive, and DateFormatter is thread-safe for formatting.
	private static let timestampFormatter: DateFormatter = {
		let f = DateFormatter()
		f.dateFormat = "yyyy-MM-dd HH:mm:ss.SSS"
		return f
	}()

	func logWithLevel(_ logLevel: LogLevel, message: String) {
		// Check if logging this level
		if( logLevel < self.level.level) {
			return
		}
		// Everything past the level check runs for every line, so each
		// piece is only paid for when something will read it.
		LogViewModel.record(level: logLevel, name: logger, message: message)
		// stdout goes nowhere outside a debugging session.
		if Self.isDebuggerAttached {
			print("\(logger) [\("\(logLevel)".uppercased())]: \(message)")
		}
		if Self.areLogging {
			let timestamp = Self.timestampFormatter.string(from: Date())
			writeToFile("\(timestamp) \(logger) [\(logLevel)]: \(message)\n")
		}
	}
}
