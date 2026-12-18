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
import platform.Foundation.NSError
import platform.darwin.DISPATCH_TIME_FOREVER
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

/** 8 kHz PCM to a player node; the mixer resamples. write blocks while 10 buffers are queued. */
actual class AudioSink actual constructor() {
    private var engine: AVAudioEngine? = null
    private var node: AVAudioPlayerNode? = null
    private val free = dispatch_semaphore_create(10)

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
        return null
    }

    actual fun write(pcm: ShortArray) {
        val n = node ?: return
        dispatch_semaphore_wait(free, DISPATCH_TIME_FOREVER)
        val buf = AVAudioPCMBuffer(PCM8K, pcm.size.toUInt()) ?: return
        buf.frameLength = pcm.size.toUInt()
        val ch = buf.floatChannelData!![0]!!
        for (i in pcm.indices) ch[i] = pcm[i] / 32768f
        n.scheduleBuffer(buf) { dispatch_semaphore_signal(free) }
    }

    actual fun close() {
        node?.stop() // runs the pending completion handlers
        engine?.stop()
        node = null
        engine = null
    }
}

/**
 * The microphone at the hardware rate, low-passed and resampled to 8 kHz
 * in the tap; read waits for a whole frame.
 */
actual class AudioSource actual constructor() {
    private var engine: AVAudioEngine? = null
    private val lock = NSCondition()
    private val pending = ArrayDeque<Short>()
    @Volatile private var closed = false

    actual fun open(frameSamples: Int): String? {
        IosAudioSession.activate()?.let { return it }
        val e = AVAudioEngine()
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
        engine = e
        return null
    }

    actual fun read(pcm: ShortArray): Boolean {
        lock.lock()
        try {
            while (pending.size < pcm.size && !closed) lock.wait()
            if (closed) return false
            for (i in pcm.indices) pcm[i] = pending.removeFirst()
            return true
        } finally {
            lock.unlock()
        }
    }

    actual fun close() {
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
