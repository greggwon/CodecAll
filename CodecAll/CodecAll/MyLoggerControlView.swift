//
//  M17LoggerControlView.swift
//  MSeven
//
//  Created by gregg on 1/2/26.
//

import SwiftUI
import Combine

class LogViewModel : ObservableObject {
	@Published var logEntryCount: Int = 0
	@Published var logText: String = ""

	// MARK: - Recording (every log line, any thread)
	//
	// A fixed ring, written under a lock: one slot assignment per line.
	// It used to hop to main for every line, re-split the whole 1000-line
	// text there and publish two @Published changes — from launch, in the
	// background, whether or not anyone had the viewer open. Nothing is
	// formatted and nothing is published here; the viewer builds text
	// from the ring only while it is on screen.

	private static let capacity = 1000
	private static let ringLock = NSLock()
	nonisolated(unsafe) private static var ring = [(level: LogLevel, name: String, message: String)?](repeating: nil, count: capacity)
	nonisolated(unsafe) private static var next = 0
	nonisolated(unsafe) private static var stored = 0
	/// Bumped on every write and clear, so the viewer can tell when a
	/// refresh has nothing new.
	nonisolated(unsafe) private static var generation = 0

	static func record(level: LogLevel, name: String, message: String) {
		ringLock.lock()
		ring[next] = (level, name, message)
		next = (next + 1) % capacity
		stored = min(stored + 1, capacity)
		generation &+= 1
		ringLock.unlock()
	}

	/// The retained lines, oldest first.
	private static func snapshot() -> (lines: [(level: LogLevel, name: String, message: String)], generation: Int) {
		ringLock.lock(); defer { ringLock.unlock() }
		let start = (next - stored + capacity) % capacity
		let lines = (0..<stored).compactMap { ring[(start + $0) % capacity] }
		return (lines, generation)
	}

	// MARK: - Viewer (main thread, only while visible)

	private var shownGeneration = -1
	private var refreshTimer: Timer?

	/// Start pulling from the ring. Twice a second is plenty for reading.
	func startRefreshing() {
		refresh()
		guard refreshTimer == nil else { return }
		refreshTimer = Timer.scheduledTimer(withTimeInterval: 0.5, repeats: true) { [weak self] _ in
			self?.refresh()
		}
	}

	func stopRefreshing() {
		refreshTimer?.invalidate()
		refreshTimer = nil
	}

	private func refresh() {
		let snap = Self.snapshot()
		guard snap.generation != shownGeneration else { return }
		shownGeneration = snap.generation
		logEntryCount = snap.lines.count
		logText = snap.lines
			.map { "\($0.name) [\("\($0.level)".uppercased())]: \($0.message)" }
			.joined(separator: "\n")
	}

	func clearLogs() {
		Self.ringLock.lock()
		Self.ring = Array(repeating: nil, count: Self.capacity)
		Self.next = 0
		Self.stored = 0
		Self.generation &+= 1
		Self.ringLock.unlock()
		refresh()
	}

	/// Save current logs to Documents folder with timestamp
	func saveLogsToFile() -> URL? {
		let formatter = DateFormatter()
		formatter.dateFormat = "yyyy-MM-dd_HH-mm-ss"
		let timestamp = formatter.string(from: Date())
		let filename = "MSeven_log_\(timestamp).txt"

		let documentsURL = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first!
		let fileURL = documentsURL.appendingPathComponent(filename)

		do {
			try logText.write(to: fileURL, atomically: true, encoding: .utf8)
			print("📝 Saved \(logEntryCount) log entries to \(fileURL.lastPathComponent)")
			// Clean up old log files, keep only the 5 most recent
			cleanupOldLogFiles(in: documentsURL, keepCount: 5)
			return fileURL
		} catch {
			print("❌ Failed to save logs: \(error)")
			return nil
		}
	}

	/// Remove old log files, keeping only the most recent ones
	private func cleanupOldLogFiles(in directory: URL, keepCount: Int) {
		let fileManager = FileManager.default
		do {
			let files = try fileManager.contentsOfDirectory(at: directory, includingPropertiesForKeys: [.creationDateKey])
			let logFiles = files.filter { $0.lastPathComponent.hasPrefix("MSeven_log_") && $0.pathExtension == "txt" }

			if logFiles.count > keepCount {
				// Sort by creation date, oldest first
				let sorted = logFiles.sorted { url1, url2 in
					let date1 = (try? url1.resourceValues(forKeys: [.creationDateKey]).creationDate) ?? Date.distantPast
					let date2 = (try? url2.resourceValues(forKeys: [.creationDateKey]).creationDate) ?? Date.distantPast
					return date1 < date2
				}
				// Delete oldest files
				let toDelete = sorted.prefix(logFiles.count - keepCount)
				for file in toDelete {
					try fileManager.removeItem(at: file)
					print("🗑️ Deleted old log: \(file.lastPathComponent)")
				}
			}
		} catch {
			print("⚠️ Cleanup error: \(error)")
		}
	}
}

struct MyLoggerControlView: View {
	@StateObject private var logViewModel = LogViewModel()
	@Binding var showView : Bool
	@Environment(\.dismiss) private var dismiss
	@State private var copied: Bool = false
	var body: some View {
		VStack {
			Text("Logger Control").font(.title).underline()
			VStack {
				// Logger level controls
				Text("Logger Levels").font(.headline).underline()
				ScrollView {
					LazyVStack(alignment: .leading, spacing: 4) {
						ForEach(MyLogger.loggers.keys.sorted(), id: \.self) { loggerName in
							if let logger = MyLogger.loggers[loggerName] {
								LevelPicker(logger: logger)
							}
						}
					}
				}
				.frame(maxHeight: 200)
				.border(.secondary, width: 2)
				.padding(.horizontal, 4)
			}.padding(4)
				.overlay {
					RoundedRectangle(cornerRadius: 6)
						.stroke(.primary, lineWidth:1)
				}
				.padding(4)
			
			// Log output section
			HStack {
				Text("Live Log Output").font(.headline).underline()
				Text("(\(logViewModel.logEntryCount) entries)")
					.font(.caption)
					.foregroundColor(.secondary)
				if copied {
					Label("Copied", systemImage: "checkmark.circle.fill")
						.foregroundColor(.green)
				}
				Spacer()
//				Button("Copy All") {
//					let textToCopy = logViewModel.logText
//					Pasteboard.setString(textToCopy)
//					print("Copied \(textToCopy.count) characters, \(textToCopy.components(separatedBy: "\n").count) lines")
//					copied = true
//					Task {
//						try? await Task.sleep(for: .seconds(2))
//						copied = false
//					}
//				}
//				.buttonStyle(.bordered)
				Button("Save") {
					if let url = logViewModel.saveLogsToFile() {
						// Could show a confirmation or share sheet here
						print("Saved to: \(url.path)")
					}
				}
				.buttonStyle(.bordered)
				Button("Clear") {
					logViewModel.clearLogs()
				}
				.buttonStyle(.bordered)
			}
			.padding(.horizontal, 4)
			
			// Live log display
			ScrollViewReader { proxy in
				ScrollView {
					LazyVStack(alignment: .leading, spacing: 0) {
						Text(logViewModel.logText)
							.font(.system(.caption, design: .monospaced))
							.textSelection(.enabled)
							.frame(maxWidth: .infinity, alignment: .leading)
							.padding(4)
						
						// Invisible anchor for auto-scrolling
						Color.clear
							.frame(height: 1)
							.id("bottom")
					}
				}.onTapGesture {
					let textToCopy = logViewModel.logText
					Pasteboard.setString(textToCopy)
					print("Tap copied \(textToCopy.count) characters, \(textToCopy.components(separatedBy: "\n").count) lines")
					copied = true
					Task {
						try? await Task.sleep(for: .seconds(2))
						copied = false
					}
				}
				.border(.secondary, width: 2)
				.padding(.horizontal, 4)
				.onChange(of: logViewModel.logText) { _, _ in
					// Auto-scroll to bottom when new logs arrive
					DispatchQueue.main.async {
						withAnimation(.easeOut(duration: 0.2)) {
							proxy.scrollTo("bottom", anchor: .bottom)
						}
					}
				}
			}
		}.padding(.bottom, 10)
		.toolbar {
			#if os(macOS)
			ToolbarItem(placement: .automatic) {
				Button {
					dismiss()
					showView = false
				} label: {
					Text("Close")
				}
			}
			#else
			ToolbarItem(placement: .platformBottomBar) {
				Button {
					dismiss()
					showView = false
				} label: {
					Text("Close")
				}
			}
			#endif
		}
		.onAppear { logViewModel.startRefreshing() }
		.onDisappear { logViewModel.stopRefreshing() }
	}
}

enum Pasteboard {
	static func setString(_ s: String) {
		#if os(iOS)
		UIPasteboard.general.string = s
		#elseif os(macOS)
		NSPasteboard.general.clearContents()
		NSPasteboard.general.setString(s, forType: .string)
		#endif
	}
}

struct LevelPicker : View {
	@State var logger: MyLogger
	@State var level : LogLevel = .info
	
	var body: some View {
		VStack(alignment: .leading, spacing: 2) {
			Text(logger.id)
				.bold()
				.underline()
				.font(.subheadline)
			
			Picker("Level:", selection: $level) {
				Text("Finest").tag(LogLevel.finest)
				Text("Finer").tag(LogLevel.finer)
				Text("Fine").tag(LogLevel.fine)
				Text("Info").tag(LogLevel.info)
				Text("Warning").tag(LogLevel.warning)
				Text("Error").tag(LogLevel.error)
			}
			.pickerStyle(.segmented)
			.labelsHidden()
		}
		.padding(4)
		.overlay {
			RoundedRectangle(cornerRadius: 4).stroke(.primary, lineWidth: 1)
		}
		.padding(.horizontal, 2)
		.onAppear {
			level = logger.level.level
		}
		.onChange(of: level) { oldValue, newValue in
			// Update the actual logger level when picker changes
			logger.setLevel(newValue)
		}
	}
}

// Helper extension for file logging
extension String {
	func appendToFile(url: URL) throws {
		if FileManager.default.fileExists(atPath: url.path) {
			let fileHandle = try FileHandle(forWritingTo: url)
			defer {
				do {
					try fileHandle.close()
				} catch {
					// Ignore close errors
				}
			}
			// Synchronous, under the caller's lock: the defer closes the
			// handle on return, and the throwing calls report errors
			// instead of raising an uncatchable ObjC exception.
			try fileHandle.seekToEnd()
			if let data = self.data(using: .utf8) {
				try fileHandle.write(contentsOf: data)
			}
		} else {
			try self.write(to: url, atomically: true, encoding: .utf8)
		}
	}
}

// Preview helper class to generate mock log messages
class MockLoggerPreview {
    private let logger = MyLogger(logger: "PreviewLogger", level: .fine)
    private var timer: Timer?
    private var messageCount = 0
    
    func startMockLogging() {
		timer = Timer.scheduledTimer(withTimeInterval: 0.22, repeats: true) { [weak self] _ in
            self?.generateMockLogMessage()
        }
    }
    
    func stopMockLogging() {
        timer?.invalidate()
        timer = nil
    }
    
    private func generateMockLogMessage() {
        messageCount += 1
        
        let messages = [
            (LogLevel.finest, "Finest level debug: Processing packet #\(messageCount)"),
            (LogLevel.finer, "Finer level trace: Connection state check \(messageCount)"),
            (LogLevel.fine, "Fine level debug: Audio frame received from operator"),
            (LogLevel.info, "Info: Successfully connected to reflector"),
            (LogLevel.warning, "Warning: High latency detected (\(messageCount * 10)ms)"),
            (LogLevel.error, "Error: Failed to decode audio packet \(messageCount)")
        ]
        
        let randomMessage = messages.randomElement()!
        
        switch randomMessage.0 {
        case .finest:
            logger.finest(randomMessage.1)
        case .finer:
            logger.finer(randomMessage.1)
        case .fine:
            logger.fine(randomMessage.1)
        case .info:
            logger.info(randomMessage.1)
        case .warning:
            logger.warning(randomMessage.1)
        case .error:
            logger.error(randomMessage.1)
        }
    }
}

struct PreviewWrapper: View {
    @State private var mockLogger = MockLoggerPreview()
    @State private var showing: Bool = false
    var body: some View {
		MyLoggerControlView(showView: $showing)
            .onAppear {
                mockLogger.startMockLogging()
            }
            .onDisappear {
                mockLogger.stopMockLogging()
            }
    }
}

#Preview {
    PreviewWrapper()
}
