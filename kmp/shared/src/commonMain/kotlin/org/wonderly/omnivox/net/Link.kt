package org.wonderly.omnivox.net

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.wonderly.omnivox.UdpSocket

/**
 * A network transport: logs in, keeps the session alive, hands over raw
 * radio frames and sends the frames a FrameEngine builds for
 * transmission. This base class is the UDP plumbing: a socket to the
 * host, a receive loop, a send queue and a 5 s tick. Every event, and
 * every call into the subclass, happens on the main thread; the socket
 * is used only off it (Android forbids network I/O on the main thread).
 */
abstract class Link(val host: String, val port: Int) {
    interface Listener {
        fun linked(what: String)
        fun failed(why: String)
        /** A step of a login that takes several. */
        fun progress(what: String) {}
        fun packet()
        /** Someone started talking (who != null) or stopped (who == null); id is 0 if none. */
        fun talker(who: String?, id: Int)
        fun frame(frame: ByteArray, info: Int)
    }

    lateinit var listener: Listener
    /** Main-thread scope for the link's timers and steps; cancelled a second after stop(). */
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val outgoing = Channel<ByteArray>(Channel.UNLIMITED)
    private var socket: UdpSocket? = null
    protected var stopped = false
        private set

    /**
     * Looks the host up and starts the receive loop and the tick. Links
     * that log in elsewhere first (EchoLink's directory) override it and
     * call super.start() once they know the host, or run their own sockets.
     */
    open fun start() {
        scope.launch {
            val s = UdpSocket()
            try {
                withContext(Dispatchers.IO) { s.connect(host, port, localPort) }
            } catch (e: Exception) {
                fail(e.message ?: "Cannot reach $host")
                return@launch
            }
            if (stopped) {
                s.close()
                return@launch
            }
            socket = s
            // The send queue closes the socket once stop() has queued the goodbye.
            launch(Dispatchers.IO) {
                for (b in outgoing) {
                    try {
                        s.send(b)
                    } catch (e: Exception) {
                        println("$host: send failed: ${e.message}")
                    }
                }
                s.close()
            }
            launch(Dispatchers.IO) {
                val buf = ByteArray(2048)
                while (isActive) {
                    val n = try {
                        s.receive(buf)
                    } catch (e: Exception) {
                        withContext(Dispatchers.Main) { fail("Receive stopped: ${e.message}") }
                        break
                    }
                    if (n <= 0) continue
                    val b = buf.copyOf(n)
                    withContext(Dispatchers.Main) {
                        if (!stopped) {
                            listener.packet()
                            received(b)
                        }
                    }
                }
            }
            didStart()
            launch {
                while (isActive) {
                    delay(5000)
                    tick()
                }
            }
        }
    }

    /** Says goodbye (willStop) and closes. */
    open fun stop() {
        if (stopped) return
        if (socket != null) willStop()
        stopped = true
        outgoing.close()
        if (socket == null) scope.cancel()
        else scope.launch { delay(1000); scope.cancel() } // let the goodbye go out
    }

    open fun send(b: ByteArray) {
        if (!stopped) outgoing.trySend(b)
    }

    /** TX: one radio frame from the engine. Receive-only links ignore it. */
    open fun send(frame: ByteArray, info: Int) {}

    /** Bound local port for the main socket (0: any). */
    protected open val localPort: Int get() = 0

    protected fun fail(why: String) {
        if (stopped) return
        stop()
        listener.failed(why)
    }

    // Overridden by the protocols; called on the main thread.
    protected open fun didStart() {}
    protected open fun tick() {}
    protected open fun willStop() {}
    protected abstract fun received(b: ByteArray)

    companion object {
        /** info bit for the last frame of a transmission. */
        const val END_OF_TRANSMISSION = 0x100
    }
}
