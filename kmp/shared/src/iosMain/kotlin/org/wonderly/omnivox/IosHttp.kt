@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package org.wonderly.omnivox

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarIdentifierGregorian
import platform.Foundation.NSCalendarUnitDay
import platform.Foundation.NSCalendarUnitHour
import platform.Foundation.NSCalendarUnitMinute
import platform.Foundation.NSCalendarUnitMonth
import platform.Foundation.NSCalendarUnitSecond
import platform.Foundation.NSCalendarUnitYear
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSTimeZone
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.setHTTPBody
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.Foundation.timeZoneWithName
import platform.Foundation.writeToFile
import platform.darwin.DISPATCH_TIME_FOREVER
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.posix.memcpy

internal fun NSData.toByteArray(): ByteArray {
    val n = length.toInt()
    val out = ByteArray(n)
    if (n > 0) out.usePinned { memcpy(it.addressOf(0), bytes, length) }
    return out
}

internal fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }

actual fun httpRequest(url: String, form: String?): HttpReply? {
    val u = NSURL.URLWithString(url) ?: return null
    val req = NSMutableURLRequest(uRL = u)
    req.setTimeoutInterval(20.0)
    req.setValue("Omnivox", forHTTPHeaderField = "User-Agent")
    if (form != null) {
        req.setHTTPMethod("POST")
        req.setValue("application/x-www-form-urlencoded; charset=UTF-8", forHTTPHeaderField = "Content-Type")
        req.setHTTPBody(form.encodeToByteArray().toNSData())
    }
    val done = dispatch_semaphore_create(0)
    var reply: HttpReply? = null
    NSURLSession.sharedSession.dataTaskWithRequest(req) { data, response, error ->
        val status = (response as? NSHTTPURLResponse)?.statusCode?.toInt()
        if (error == null && status != null) reply = HttpReply(status, data?.toByteArray() ?: ByteArray(0))
        dispatch_semaphore_signal(done)
    }.resume()
    dispatch_semaphore_wait(done, DISPATCH_TIME_FOREVER)
    return reply
}

actual object CacheFiles {
    private val dir: String by lazy {
        val caches = NSSearchPathForDirectoriesInDomains(NSCachesDirectory, NSUserDomainMask, true).firstOrNull() as? String ?: "."
        "$caches/Omnivox"
    }

    actual fun read(name: String): ByteArray? = NSData.dataWithContentsOfFile("$dir/$name")?.toByteArray()

    actual fun write(name: String, data: ByteArray) {
        val path = "$dir/$name"
        NSFileManager.defaultManager.createDirectoryAtPath(path.substringBeforeLast('/'), true, null, null)
        data.toNSData().writeToFile(path, true)
    }
}

actual fun utcNow(): LocalNow {
    val c = NSCalendar(calendarIdentifier = NSCalendarIdentifierGregorian)
    NSTimeZone.timeZoneWithName("UTC")?.let { c.timeZone = it }
    val d = c.components(
        NSCalendarUnitYear or NSCalendarUnitMonth or NSCalendarUnitDay or NSCalendarUnitHour or NSCalendarUnitMinute or NSCalendarUnitSecond,
        NSDate(),
    )
    return LocalNow(d.year.toInt(), d.month.toInt(), d.day.toInt(), d.hour.toInt(), d.minute.toInt(), d.second.toInt())
}

actual fun decodeImage(data: ByteArray): ImageBitmap? = try {
    org.jetbrains.skia.Image.makeFromEncoded(data).toComposeImageBitmap()
} catch (e: Exception) {
    null
}
