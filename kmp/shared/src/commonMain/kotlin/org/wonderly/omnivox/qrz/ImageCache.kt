package org.wonderly.omnivox.qrz

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.wonderly.omnivox.CacheFiles
import org.wonderly.omnivox.decodeImage
import org.wonderly.omnivox.httpRequest
import org.wonderly.omnivox.net.Sha256

/**
 * Station photos: each URL is downloaded once and kept in the cache
 * folder (qrz-images/), then decoded once per run. Main thread only.
 */
object ImageCache {
    /** Biggest image file we keep. */
    private const val MAX_BYTES = 8 * 1024 * 1024

    /** Decoded photos by URL; Compose follows it. */
    val images = mutableStateMapOf<String, ImageBitmap>()
    private val failed = HashSet<String>()
    private val loading = HashSet<String>()
    private val scope: CoroutineScope = MainScope()

    fun failed(url: String) = url in failed

    private fun fileName(url: String) = "qrz-images/" + Sha256.digest(url.encodeToByteArray()).joinToString("") {
        (it.toInt() and 0xFF).toString(16).padStart(2, '0')
    }

    /** The photo's file, once [load] has it; for the car's and lock screen's artwork. */
    fun bytes(url: String): ByteArray? = if (url in images) CacheFiles.read(fileName(url)) else null

    fun load(url: String) {
        if (url in images || url in failed || !loading.add(url)) return
        scope.launch {
            val bmp = withContext(Dispatchers.IO) {
                val name = fileName(url)
                CacheFiles.read(name)?.let { decodeImage(it) }
                    ?: httpRequest(url)?.takeIf { it.status == 200 && it.body.size in 1..MAX_BYTES }?.body?.let { bytes ->
                        decodeImage(bytes)?.also { CacheFiles.write(name, bytes) }
                    }
            }
            loading.remove(url)
            if (bmp != null) images[url] = bmp else failed.add(url)
        }
    }
}
