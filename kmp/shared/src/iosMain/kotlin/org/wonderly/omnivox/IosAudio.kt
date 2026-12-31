@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package org.wonderly.omnivox

import kotlin.concurrent.Volatile
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.set
import kotlinx.cinterop.value
import org.wonderly.omnivox.audio.Biquad
import platform.AVFAudio.AVAudioApplication
import platform.AVFAudio.AVAudioApplicationRecordPermissionGranted
import platform.AVFAudio.AVAudioEngine
import platform.AVFAudio.AVAudioEngineConfigurationChangeNotification
import platform.AVFAudio.AVAudioFormat
import platform.AVFAudio.AVAudioPCMBuffer
import platform.AVFAudio.AVAudioPCMFormatFloat32
import platform.AVFAudio.AVAudioPlayerNode
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryOptionAllowBluetoothA2DP
import platform.AVFAudio.AVAudioSessionCategoryOptionDefaultToSpeaker
import platform.AVFAudio.AVAudioSessionCategoryPlayAndRecord
import platform.AVFAudio.setActive
import platform.AVFoundation.AVAuthorizationStatusAuthorized
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.authorizationStatusForMediaType
import platform.AVFoundation.requestAccessForMediaType
import platform.Foundation.NSCondition
import platform.Foundation.NSDate
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.NSError
import platform.Foundation.NSNotificationCenter
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.dispatch_time
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait

/** The app's audio session: play and record, to the speaker unless headphones are in. */
internal object IosAudioSession {
    private var active = false

    fun activate(): String? {
        if (active) return null
        val s = AVAudioSession.sharedInstance()
        memScoped {
            val err = alloc<ObjCObjectVar<NSError?>>()
            if (!s.setCategory(
                    AVAudioSessionCategoryPlayAndRecord,
                    AVAudioSessionCategoryOptionDefaultToSpeaker or AVAudioSessionCategoryOptionAllowBluetoothA2DP,
                    err.ptr,
                )
            ) return "Audio session: ${err.value?.localizedDescription}"
            if (!s.setActive(true, err.ptr)) return "Audio session: ${err.value?.localizedDescription}"
        }
        active = true
        return null
    }

    /** Active again after the output changed (iOS may have deactivated it); errors only logged. */
    fun reactivate() {
        memScoped {
            val err = alloc<ObjCObjectVar<NSError?>>()
            if (!AVAudioSession.sharedInstance().setActive(true, err.ptr)) println("audio: session: ${err.value?.localizedDescription}")
        }
    }

    // Running as an iPad app on a Mac, AVAudioSession's permission request
    // answered "not determined" (log: "Got Permission value 0") without ever
    // asking macOS, so no prompt appeared and Omnivox never showed up under
    // Privacy & Security > Microphone. Ask through AVAudioApplication (its
    // replacement) and AVCaptureDevice (the camera/microphone privacy check
    // macOS itself uses) as well; either one granting is enough.
    fun micGranted() =
        AVAudioApplication.sharedInstance.recordPermission == AVAudioApplicationRecordPermissionGranted ||
            AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeAudio) == AVAuthorizationStatusAuthorized

    fun requestMic() {
        AVAudioApplication.requestRecordPermissionWithCompletionHandler { }
        AVCaptureDevice.requestAccessForMediaType(AVMediaTypeAudio) { }
    }
}

private val PCM8K = AVAudioFormat(AVAudioPCMFormatFloat32, 8000.0, 1u, false)

/**
 * 8 kHz PCM to a player node; the mixer resamples. write blocks while 10
 * buffers are queued.
 *
 * The output changing (the car's Bluetooth going away as the driver walks
 * off, headphones in or out) stops the engine by itself and leaves the
 * player node stopped with its buffers queued: write then waited forever
 * and the channel went silent instead of moving to the speaker (Tesla,
 * 2026-12-28). The engine says so (its configuration-change notice); the
 * writer restarts it before the next buffer, and also when the queue stops
 * draining or the engine is found stopped, in case the notice is missed.
 */
actual class AudioSink actual constructor() {
    private var engine: AVAudioEngine? = null
    private var node: AVAudioPlayerNode? = null
    private var observer: Any? = null
    private val free = dispatch_semaphore_create(10)
    @Volatile private var changed = false

    actual fun open(): String? {
        IosAudioSession.activate()?.let { return it }
        val e = AVAudioEngine()
        val n = AVAudioPlayerNode()
        e.attachNode(n)
        e.connect(n, e.mainMixerNode, PCM8K)
        memScoped {
            val err = alloc<ObjCObjectVar<NSError?>>()
            if (!e.startAndReturnError(err.ptr)) return "No audio output: ${err.value?.localizedDescription}"
        }
        n.play()
        engine = e
        node = n
        changed = false
        observer = NSNotificationCenter.defaultCenter.addObserverForName(AVAudioEngineConfigurationChangeNotification, e, null) { _ ->
            println("${clockTime()} audio: the output changed; restarting the player")
            changed = true
        }
        return null
    }

    actual fun write(pcm: ShortArray) {
        val n = node ?: return
        var waited = 0
        while (dispatch_semaphore_wait(free, dispatch_time(DISPATCH_TIME_NOW, WAIT_NS)) != 0L) {
            waited++
            // A second and a half with nothing played: the engine stopped
            // under us (the output changed). Restarting frees the queue.
            if (changed || engine?.running != true || waited * WAIT_NS >= STALL_NS) restart("stalled")
            if (node == null) return
        }
        if (changed || engine?.running != true) restart(if (changed) "output changed" else "found stopped")
        val buf = AVAudioPCMBuffer(PCM8K, pcm.size.toUInt()) ?: return
        buf.frameLength = pcm.size.toUInt()
        val ch = buf.floatChannelData!![0]!!
        for (i in pcm.indices) ch[i] = pcm[i] / 32768f
        (node ?: n).scheduleBuffer(buf) { dispatch_semaphore_signal(free) }
    }

    /** Stops the node (running its queued buffers' handlers), starts the engine on the new output, plays. */
    private fun restart(why: String) {
        val e = engine ?: return
        val n = node ?: return
        changed = false
        n.stop()
        memScoped {
            val err = alloc<ObjCObjectVar<NSError?>>()
            IosAudioSession.reactivate()
            if (!e.running && !e.startAndReturnError(err.ptr)) {
                println("${clockTime()} audio: could not restart the player ($why): ${err.value?.localizedDescription}")
                return
            }
        }
        n.play()
        println("${clockTime()} audio: player restarted ($why)")
    }

    actual fun close() {
        observer?.let { NSNotificationCenter.defaultCenter.removeObserver(it) }
        observer = null
        node?.stop() // runs the pending completion handlers
        engine?.stop()
        node = null
        engine = null
    }

    private companion object {
        const val WAIT_NS = 250_000_000L
        const val STALL_NS = 1_500_000_000L
    }
}

/**
 * The microphone at the hardware rate, low-passed and resampled to 8 kHz
 * in the tap; read waits for a whole frame.
 *
 * The audio device changing mid-transmission (the car's Bluetooth going
 * away) stops the engine by itself, and the new microphone may run at
 * another rate: read would have waited forever with the transmitter keyed.
 * The engine's configuration-change notice, or no audio for a second,
 * restarts it with a fresh tap at the new rate.
 */
actual class AudioSource actual constructor() {
    private var engine: AVAudioEngine? = null
    private var observer: Any? = null
    private val lock = NSCondition()
    private val pending = ArrayDeque<Short>()
    @Volatile private var closed = false
    @Volatile private var changed = false

    actual fun open(frameSamples: Int): String? {
        IosAudioSession.activate()?.let { return it }
        val e = AVAudioEngine()
        start(e)?.let { return it }
        engine = e
        observer = NSNotificationCenter.defaultCenter.addObserverForName(AVAudioEngineConfigurationChangeNotification, e, null) { _ ->
            println("${clockTime()} audio: the microphone changed; restarting it")
            changed = true
            lock.lock()
            lock.signal()
            lock.unlock()
        }
        return null
    }

    /** Taps the input at its current rate and starts the engine; why not, if it can't. */
    private fun start(e: AVAudioEngine): String? {
        val input = e.inputNode
        val hw = input.outputFormatForBus(0u)
        if (hw.sampleRate <= 0.0) return "No microphone"
        val rs = Resampler(hw.sampleRate)
        input.installTapOnBus(0u, 1024u, hw) { buf, _ ->
            val b = buf ?: return@installTapOnBus
            val ch = b.floatChannelData?.get(0) ?: return@installTapOnBus
            val out = rs.process(FloatArray(b.frameLength.toInt()) { ch[it] })
            lock.lock()
            for (s in out) pending.addLast(s)
            while (pending.size > 8000) pending.removeFirst() // a second behind: drop the oldest
            lock.signal()
            lock.unlock()
        }
        memScoped {
            val err = alloc<ObjCObjectVar<NSError?>>()
            if (!e.startAndReturnError(err.ptr)) {
                input.removeTapOnBus(0u)
                return "Could not start the microphone: ${err.value?.localizedDescription}"
            }
        }
        return null
    }

    /** The device changed or went quiet: a fresh tap at the new rate. Called with the lock not held. */
    private fun restart(why: String) {
        val e = engine ?: return
        changed = false
        e.inputNode.removeTapOnBus(0u)
        e.stop()
        IosAudioSession.reactivate()
        val err = start(e)
        println("${clockTime()} audio: microphone " + (err?.let { "could not restart ($why): $it" } ?: "restarted ($why)"))
    }

    actual fun read(pcm: ShortArray): Boolean {
        var quiet = 0
        while (true) {
            var why: String? = null
            lock.lock()
            try {
                while (pending.size < pcm.size && !closed && !changed) {
                    if (!lock.waitUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.25))) {
                        quiet++
                        if (quiet >= 4 || engine?.running != true) break
                    }
                }
                if (closed) return false
                if (pending.size >= pcm.size) {
                    for (i in pcm.indices) pcm[i] = pending.removeFirst()
                    return true
                }
                why = if (changed) "device changed" else "no audio for a second"
            } finally {
                lock.unlock()
            }
            restart(why ?: "stalled")
            quiet = 0
        }
    }

    actual fun close() {
        observer?.let { NSNotificationCenter.defaultCenter.removeObserver(it) }
        observer = null
        lock.lock()
        closed = true
        lock.signal()
        lock.unlock()
        engine?.inputNode?.removeTapOnBus(0u)
        engine?.stop()
        engine = null
    }
}

/** Hardware rate to 8 kHz: 4th-order low-pass at 3.6 kHz, then linear interpolation. */
private class Resampler(private val rate: Double) {
    private val lpf = arrayOf(Biquad.lowPass(3600.0, 0.5412, rate), Biquad.lowPass(3600.0, 1.3066, rate))
    private val step = rate / 8000.0
    private var pos = 0.0
    private var prev = 0f

    fun process(x: FloatArray): ShortArray {
        val out = ArrayList<Short>(x.size / step.toInt() + 2)
        for (s in x) {
            val y = lpf[1].process(lpf[0].process(s))
            // Output samples between prev (at -1) and y (at 0).
            while (pos <= 0.0) {
                val v = y + (prev - y) * (-pos).toFloat()
                out.add((v * 32767f).coerceIn(-32768f, 32767f).toInt().toShort())
                pos += step
            }
            pos -= 1.0
            prev = y
        }
        return out.toShortArray()
    }
}
