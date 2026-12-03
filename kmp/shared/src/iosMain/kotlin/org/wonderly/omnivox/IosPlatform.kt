@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package org.wonderly.omnivox

import kotlin.concurrent.Volatile
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocPointerTo
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDefaults
import platform.Foundation.stringWithContentsOfURL
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.reinterpret
import platform.posix.AF_INET
import platform.posix.AF_INET6
import platform.posix.AF_UNSPEC
import platform.posix.SO_REUSEADDR
import platform.posix.bind
import platform.posix.sockaddr_in
import platform.posix.sockaddr_in6
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.toKString
import platform.posix.NI_NUMERICHOST
import platform.posix.SOCK_DGRAM
import platform.posix.SOCK_STREAM
import platform.posix.SO_NOSIGPIPE
import platform.posix.SO_SNDTIMEO
import platform.posix.getnameinfo
import platform.zlib.Z_BUF_ERROR
import platform.zlib.Z_FINISH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.inflateEnd
import platform.zlib.inflateInit_
import platform.zlib.z_stream
import platform.zlib.zlibVersion
import platform.posix.SOL_SOCKET
import platform.posix.SO_RCVTIMEO
import platform.posix.addrinfo
import platform.posix.freeaddrinfo
import platform.posix.getaddrinfo
import platform.posix.recv
import platform.posix.setsockopt
import platform.posix.socket
import platform.posix.timeval

actual class UdpSocket actual constructor() {
    @Volatile private var fd = -1

    actual fun connect(host: String, port: Int, localPort: Int) {
        memScoped {
            val hints = alloc<addrinfo>().apply {
                ai_family = AF_UNSPEC
                ai_socktype = SOCK_DGRAM
            }
            val res = allocPointerTo<addrinfo>()
            if (getaddrinfo(host, port.toString(), hints.ptr, res.ptr) != 0) throw IllegalStateException("Cannot find $host")
            try {
                var ai = res.value
                while (ai != null) {
                    val a = ai.pointed
                    val s = socket(a.ai_family, a.ai_socktype, a.ai_protocol)
                    if (s >= 0 && localPort != 0 && !bindLocal(s, a.ai_family, localPort)) {
                        platform.posix.close(s)
                        throw IllegalStateException("UDP $localPort is in use")
                    }
                    if (s >= 0) {
                        if (platform.posix.connect(s, a.ai_addr, a.ai_addrlen) == 0) {
                            // Wake recv every second, so close() is noticed.
                            val tv = alloc<timeval>().apply { tv_sec = 1; tv_usec = 0 }
                            setsockopt(s, SOL_SOCKET, SO_RCVTIMEO, tv.ptr, sizeOf<timeval>().convert())
                            fd = s
                            return
                        }
                        platform.posix.close(s)
                    }
                    ai = a.ai_next
                }
            } finally {
                freeaddrinfo(res.value)
            }
        }
        throw IllegalStateException("Cannot reach $host")
    }

    private fun bindLocal(s: Int, family: Int, port: Int): Boolean = memScoped {
        val on = alloc<IntVar>().apply { value = 1 }
        setsockopt(s, SOL_SOCKET, SO_REUSEADDR, on.ptr, sizeOf<IntVar>().convert())
        val p = ((port and 0xFF) shl 8 or (port shr 8 and 0xFF)).toUShort() // network order
        if (family == AF_INET6) {
            val a = alloc<sockaddr_in6>().apply {
                sin6_len = sizeOf<sockaddr_in6>().convert()
                sin6_family = AF_INET6.convert()
                sin6_port = p
            }
            bind(s, a.ptr.reinterpret(), sizeOf<sockaddr_in6>().convert()) == 0
        } else {
            val a = alloc<sockaddr_in>().apply {
                sin_len = sizeOf<sockaddr_in>().convert()
                sin_family = AF_INET.convert()
                sin_port = p
            }
            bind(s, a.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0
        }
    }

    actual fun send(b: ByteArray) {
        val f = fd
        if (f < 0 || b.isEmpty()) return
        b.usePinned { platform.posix.send(f, it.addressOf(0), b.size.convert(), 0) }
    }

    actual fun receive(buf: ByteArray): Int {
        while (true) {
            val f = fd
            if (f < 0) throw IllegalStateException("closed")
            val n = buf.usePinned { recv(f, it.addressOf(0), buf.size.convert(), 0) }.toInt()
            if (n > 0) return n
            // n < 0: the timeout (or an error); loop to look at fd again.
        }
    }

    actual fun close() {
        val f = fd
        fd = -1
        if (f >= 0) platform.posix.close(f)
    }
}

actual fun httpGet(url: String): String? {
    val u = NSURL.URLWithString(url) ?: return null
    return NSString.stringWithContentsOfURL(u, NSUTF8StringEncoding, null)
}

actual object Store {
    private val defaults = NSUserDefaults.standardUserDefaults

    actual fun get(key: String): String? = defaults.stringForKey(key)

    actual fun put(key: String, value: String?) {
        if (value == null) defaults.removeObjectForKey(key) else defaults.setObject(value, key)
    }
}

actual fun tcpExchange(host: String, port: Int, request: ByteArray, connectTimeoutMs: Int, readTimeoutMs: Int): TcpReply = memScoped {
    val hints = alloc<addrinfo>().apply {
        ai_family = AF_UNSPEC
        ai_socktype = SOCK_STREAM
    }
    val res = allocPointerTo<addrinfo>()
    if (getaddrinfo(host, port.toString(), hints.ptr, res.ptr) != 0) throw IllegalStateException("Cannot find $host")
    var fd = -1
    var used = host
    try {
        var ai = res.value
        while (ai != null && fd < 0) {
            val a = ai.pointed
            val s = socket(a.ai_family, a.ai_socktype, a.ai_protocol)
            if (s >= 0) {
                // Blocking connect; the send timeout bounds it on Darwin.
                val tv = alloc<timeval>().apply { tv_sec = (connectTimeoutMs / 1000).convert(); tv_usec = 0 }
                setsockopt(s, SOL_SOCKET, SO_SNDTIMEO, tv.ptr, sizeOf<timeval>().convert())
                if (platform.posix.connect(s, a.ai_addr, a.ai_addrlen) == 0) {
                    fd = s
                    val name = allocArray<ByteVar>(64)
                    if (getnameinfo(a.ai_addr, a.ai_addrlen, name, 64u, null, 0u, NI_NUMERICHOST) == 0) used = name.toKString()
                } else {
                    platform.posix.close(s)
                }
            }
            ai = a.ai_next
        }
    } finally {
        freeaddrinfo(res.value)
    }
    if (fd < 0) throw IllegalStateException("Cannot reach $host:$port")
    try {
        val tv = alloc<timeval>().apply { tv_sec = (readTimeoutMs / 1000).convert(); tv_usec = 0 }
        setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, tv.ptr, sizeOf<timeval>().convert())
        val on = alloc<IntVar>().apply { value = 1 }
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, on.ptr, sizeOf<IntVar>().convert())
        request.usePinned { platform.posix.send(fd, it.addressOf(0), request.size.convert(), 0) }
        val out = ArrayList<Byte>()
        val buf = ByteArray(65536)
        while (true) {
            val n = buf.usePinned { recv(fd, it.addressOf(0), buf.size.convert(), 0) }.toInt()
            if (n <= 0) break
            for (i in 0 until n) out.add(buf[i])
        }
        if (out.isEmpty()) throw IllegalStateException("No reply from $host:$port")
        TcpReply(out.toByteArray(), used)
    } finally {
        platform.posix.close(fd)
    }
}

actual fun inflate(data: ByteArray, offset: Int, length: Int, maxOut: Int): ByteArray? = memScoped {
    val z = alloc<z_stream>()
    if (inflateInit_(z.ptr, zlibVersion()?.toKString(), sizeOf<z_stream>().toInt()) != Z_OK) return null
    val out = ByteArray(maxOut)
    try {
        data.usePinned { src ->
            out.usePinned { dst ->
                z.next_in = src.addressOf(offset).reinterpret()
                z.avail_in = length.convert()
                z.next_out = dst.addressOf(0).reinterpret()
                z.avail_out = maxOut.convert()
                val r = platform.zlib.inflate(z.ptr, Z_FINISH)
                if (r != Z_STREAM_END && r != Z_OK && r != Z_BUF_ERROR) return null
            }
        }
        out.copyOf(z.total_out.toInt())
    } finally {
        inflateEnd(z.ptr)
    }
}

actual fun localNow(): LocalNow {
    val c = platform.Foundation.NSCalendar.currentCalendar
    val d = c.components(
        platform.Foundation.NSCalendarUnitYear or platform.Foundation.NSCalendarUnitMonth or platform.Foundation.NSCalendarUnitDay or
            platform.Foundation.NSCalendarUnitHour or platform.Foundation.NSCalendarUnitMinute or platform.Foundation.NSCalendarUnitSecond,
        NSDate(),
    )
    return LocalNow(d.year.toInt(), d.month.toInt(), d.day.toInt(), d.hour.toInt(), d.minute.toInt(), d.second.toInt())
}

private val clock = NSDateFormatter().apply {
    dateFormat = "HH:mm:ss"
    locale = NSLocale("en_US_POSIX")
}

actual fun clockTime(): String = clock.stringFromDate(NSDate())
