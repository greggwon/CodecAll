package org.wonderly.omnivox.android

import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.content.pm.ServiceInfo
import android.os.Looper
import androidx.core.app.ServiceCompat
import java.io.ByteArrayOutputStream
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.wonderly.omnivox.AudioFocus
import org.wonderly.omnivox.Car
import org.wonderly.omnivox.Store

/**
 * Android Auto (and any media controller: the lock screen, a headset, a
 * watch): the channel list to browse, Now Playing with who's talking, and
 * the play/pause button, which transmits or connects (Car.button).
 *
 * Omnivox plays its own audio (Player.kt); the media3 player here only
 * reports the state and takes the commands. ListenService keeps the
 * notification and the foreground; this service posts none of its own.
 */
@UnstableApi
class CarService : MediaLibraryService() {
    private var session: MediaLibrarySession? = null
    private var player: CarPlayer? = null
    private val watches = ArrayList<Car.Watch>()

    private val routes = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) = Car.audioRouteChanged()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) = Car.audioRouteChanged()
    }

    override fun onCreate() {
        super.onCreate()
        Store.init(this) // Android Auto may start us before MainActivity ever runs
        Model.get()
        val p = CarPlayer()
        player = p
        session = MediaLibrarySession.Builder(this, p, Library()).build()
        watches += Car.watch { now ->
            println("car: now playing ${now?.line1} / ${now?.line2}${if (now?.onAir == true) " (on air)" else ""}")
            p.changed()
        }
        watches += Car.watchChannels { p.changed() }
        val main = android.os.Handler(Looper.getMainLooper())
        AudioFocus.onChange = { main.post { player?.changed() } }
        getSystemService(AudioManager::class.java).registerAudioDeviceCallback(routes, null)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    /**
     * media3: an app that overrides this must itself put the service in
     * the foreground while playing and take it out after; else the session
     * isn't treated as playing and the service can be stopped. It shares
     * ListenService's notification (the same ID), so there's still one
     * "Listening" notification, not a second media one.
     */
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        val s = Model.state?.session
        if (s?.isActive == true) {
            try {
                ListenService.start(this)
                ServiceCompat.startForeground(
                    this, ListenService.NOTE_ID, ListenService.notification(this, s),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
            } catch (e: Exception) {
                println("car: could not hold the foreground: ${e.message}")
            }
        } else {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
        }
    }

    override fun onDestroy() {
        AudioFocus.onChange = null
        getSystemService(AudioManager::class.java).unregisterAudioDeviceCallback(routes)
        watches.forEach { it.cancel() }
        watches.clear()
        session?.release()
        session = null
        player?.release()
        player = null
        super.onDestroy()
    }

    /** The browse tree: one folder, the channels, each playable. */
    private inner class Library : MediaLibrarySession.Callback {
        /** The root's children may number at most this (the car's hint; 4 if it gives none). */
        private var rootLimit = 4

        override fun onGetLibraryRoot(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            rootLimit = params?.extras?.getInt(MediaConstants.EXTRAS_KEY_ROOT_CHILDREN_LIMIT, 4)?.takeIf { it > 0 } ?: 4
            return Futures.immediateFuture(LibraryResult.ofItem(root(), rootParams(params)))
        }

        /**
         * The tree Android Auto requires: the root holds only folders (its
         * tabs, at most rootLimit), the folders hold the playable channels.
         * Playable items at the root are not shown (Android Auto supports
         * only browsable root children unless it says otherwise), and the
         * car's list came up empty (2026-12-20). One tab per mode (YSF,
         * DMR, ...), the biggest first; past the limit the rest share "More".
         */
        override fun onGetChildren(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String,
            page: Int, pageSize: Int, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val tabs = tabs()
            val items = when (parentId) {
                ROOT -> tabs.map { folder(TAB + it.first, it.first) }
                else -> tabs.firstOrNull { TAB + it.first == parentId }?.second?.map(::channelItem) ?: emptyList()
            }
            return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(items), params))
        }

        /** (tab title, its channels), as the root shows them. */
        private fun tabs(): List<Pair<String, List<Car.Item>>> {
            val byMode = Car.items().groupBy { it.protocol.ifBlank { "Channels" } }.toList().sortedByDescending { it.second.size }
            if (byMode.size <= rootLimit) return byMode
            return byMode.take(rootLimit - 1) + ("More" to byMode.drop(rootLimit - 1).flatMap { it.second })
        }

        private fun rootParams(params: LibraryParams?) = LibraryParams.Builder()
            .setExtras(
                android.os.Bundle().apply {
                    putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
                    putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
                },
            )
            .setOffline(params?.isOffline == true)
            .build()

        override fun onGetItem(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val item = Car.items().firstOrNull { it.key.toString() == mediaId }
                ?: return Futures.immediateFuture(LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE))
            return Futures.immediateFuture(LibraryResult.ofItem(channelItem(item), null))
        }

        /**
         * A pick from the car's list arrives as its media ID only; a spoken
         * one ("Hey Google, play US Wide 93 on Omnivox") as a search query.
         */
        override fun onAddMediaItems(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            val all = Car.items()
            val found = mediaItems.mapNotNull { m ->
                all.firstOrNull { it.key.toString() == m.mediaId }
                    ?: m.requestMetadata.searchQuery?.let { q -> Car.search(q).firstOrNull() }
            }.map(::channelItem)
            return Futures.immediateFuture(found.toMutableList())
        }

        override fun onSearch(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> {
            session.notifySearchResultChanged(browser, query, Car.search(query).size, params)
            return Futures.immediateFuture(LibraryResult.ofVoid())
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String,
            page: Int, pageSize: Int, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
            Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(Car.search(query).map(::channelItem)), params))

        /**
         * What played last, to show on the car's dashboard card: the last
         * channel. Never to play: resuming would connect to a channel the
         * operator didn't pick (cars ask on their own when they connect).
         */
        override fun onPlaybackResumption(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo, isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            if (isForPlayback) {
                println("car: resume refused: pick a channel to connect")
                return Futures.immediateFailedFuture(UnsupportedOperationException("Pick a channel to connect"))
            }
            val items = listOfNotNull(Car.resume()).map(::channelItem)
            return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(items, 0, 0))
        }
    }

    private fun root() = folder(ROOT, "Omnivox")

    private fun folder(id: String, title: String) = MediaItem.Builder().setMediaId(id).setMediaMetadata(
        MediaMetadata.Builder().setTitle(title).setIsBrowsable(true).setIsPlayable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_RADIO_STATIONS).build(),
    ).build()

    private fun channelItem(i: Car.Item) = MediaItem.Builder().setMediaId(i.key.toString()).setMediaMetadata(
        MediaMetadata.Builder().setTitle(i.title).setSubtitle(i.subtitle).setIsBrowsable(false).setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION).build(),
    ).build()

    /**
     * The channels as a playlist, the connected (or selected) one current;
     * "playing" whenever connected, transmitting too (Android Auto moves
     * to another app when ours pauses), idle when not. Pause is the
     * button (PTT, connect/disconnect or mute, Car.buttonMode); play never
     * transmits, connects or disconnects (handleSetPlayWhenReady).
     */
    private inner class CarPlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        fun changed() = invalidateState()

        override fun getState(): State {
            val items = Car.items()
            val now = Car.nowPlaying()
            val list = items.map { i ->
                val meta = MediaMetadata.Builder().setTitle(i.title).setSubtitle(i.subtitle)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
                if (now != null && now.key == i.key) nowPlaying(meta, now)
                MediaItemData.Builder(i.key)
                    .setMediaItem(channelItem(i))
                    .setMediaMetadata(meta.build())
                    .setIsDynamic(true)
                    .build()
            }
            val index = items.indexOfFirst { it.key == now?.key }.coerceAtLeast(0)
            val connected = now?.connected == true
            return State.Builder()
                .setAvailableCommands(
                    Player.Commands.Builder().addAll(
                        Player.COMMAND_PLAY_PAUSE, Player.COMMAND_STOP,
                        Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS,
                        Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                        Player.COMMAND_SEEK_TO_MEDIA_ITEM, Player.COMMAND_SET_MEDIA_ITEM,
                        Player.COMMAND_CHANGE_MEDIA_ITEMS,
                        Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE,
                        Player.COMMAND_GET_METADATA,
                    ).build(),
                )
                .setPlaylist(list)
                .setCurrentMediaItemIndex(if (list.isEmpty()) C_INDEX_UNSET else index)
                .setPlaybackState(
                    when {
                        now?.connecting == true -> Player.STATE_BUFFERING
                        connected -> Player.STATE_READY
                        else -> Player.STATE_IDLE
                    },
                )
                .setPlayerError(
                    now?.problem?.let { PlaybackException(it, null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED) },
                )
                .setPlayWhenReady(now?.playing == true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .build()
        }

        /**
         * The car's Now Playing screen, laid out as MSeven does (Car.NowPlaying
         * line1..3): "CALL - Name" large, the QTH under it, the channel; the
         * picture (artwork) shows who and whether they are on air.
         */
        private fun nowPlaying(meta: MediaMetadata.Builder, now: Car.NowPlaying) {
            meta.setTitle(now.line1).setDisplayTitle(now.line1)
                .setArtist(now.line2).setSubtitle(now.line2)
                .setAlbumTitle(now.line3.ifEmpty { null })
            artwork(now)?.let { meta.setArtworkData(it, MediaMetadata.PICTURE_TYPE_FRONT_COVER) }
            if (now.line2.isEmpty()) meta.setArtist(null).setSubtitle(null)
        }

        private var photoUrl: String? = null
        private var photo: Bitmap? = null
        private var artKey: String? = null
        private var art: ByteArray? = null

        /** The app's icon, 300 px, for when there is no photo. */
        private val logo: Bitmap by lazy {
            val icon = packageManager.getApplicationIcon(packageName)
            Bitmap.createBitmap(ART, ART, Bitmap.Config.ARGB_8888).also { b ->
                icon.setBounds(0, 0, ART, ART)
                icon.draw(Canvas(b))
            }
        }

        /**
         * The station's QRZ photo, shrunk to 300 px (all Now Playing shows;
         * a QRZ photo can run to megabytes, too big to hand to the car).
         */
        private fun photo(now: Car.NowPlaying): Bitmap? {
            val url = now.photo ?: return null
            if (url == photoUrl) return photo
            val bytes = now.photoBytes() ?: return null
            photoUrl = url
            photo = try {
                val full = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                val scale = minOf(1f, ART.toFloat() / maxOf(full.width, full.height))
                if (scale < 1f) Bitmap.createScaledBitmap(full, (full.width * scale).toInt(), (full.height * scale).toInt(), true) else full
            } catch (e: Exception) {
                println("car: photo not usable: ${e.message}")
                null
            }
            return photo
        }

        /**
         * Always a picture, and it carries the state instead of more words
         * (as MSeven does): the photo framed green while the station talks,
         * plain after; no photo, the icon, on green while they talk; the
         * icon on red while we transmit.
         */
        private fun artwork(now: Car.NowPlaying): ByteArray? {
            val p = photo(now)
            val key = "${now.transmitting}|${if (p != null) photoUrl else null}|${now.onAir}"
            if (key == artKey) return art
            val image = when {
                now.transmitting -> onColor(logo, Color.rgb(0xE5, 0x39, 0x35))
                p != null && now.onAir -> framed(p, Color.rgb(0x2E, 0xCC, 0x40))
                p != null -> p
                now.onAir -> onColor(logo, Color.rgb(0x2E, 0xCC, 0x40))
                else -> logo
            }
            artKey = key
            art = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            return art
        }

        private fun onColor(b: Bitmap, color: Int): Bitmap =
            Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888).also { out ->
                Canvas(out).apply { drawColor(color); drawBitmap(b, 0f, 0f, null) }
            }

        /** A 6 px rounded frame over the photo, its corners cut to match. */
        private fun framed(b: Bitmap, color: Int): Bitmap =
            Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888).also { out ->
                val c = Canvas(out)
                val r = RectF(0f, 0f, b.width.toFloat(), b.height.toFloat())
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                c.drawRoundRect(r, 7f, 7f, paint)
                paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
                c.drawBitmap(b, 0f, 0f, paint)
                val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 6f; this.color = color }
                r.inset(3f, 3f)
                c.drawRoundRect(r, 7f, 7f, edge)
            }

        /**
         * Connected, but another app or the car itself has the audio
         * focus, so the car plays none of ours. Still shown playing: a
         * paused app loses Android Auto's Now Playing screen to the
         * channel list (2026-12-23); the next talker takes the audio back
         * (AudioFocus.spoke), or play does now.
         */
        fun silenced(now: Car.NowPlaying?): Boolean =
            now?.connected == true && !now.transmitting && !AudioFocus.held

        /** When a channel was last picked from the car's list (uptime ms). */
        private var pickedAt = 0L

        /**
         * Android Auto sends play and pause by itself around a pick and
         * when it connects or drops (which moves the audio focus); a pause
         * within SETTLE_MS of either is not the operator's, and must not
         * key the microphone.
         */
        private fun settling(): Long? {
            val since = android.os.SystemClock.uptimeMillis() - maxOf(pickedAt, AudioFocus.changedAt)
            return since.takeIf { it < SETTLE_MS }
        }

        /**
         * Pause is the button (Car.button, in its mode). Play never
         * transmits, connects or disconnects: it takes the car's audio back
         * if it was lost, unmutes, and while transmitting it stops.
         */
        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            val now = Car.nowPlaying()
            when {
                playWhenReady && silenced(now) ->
                    println("car: Android Auto play: taking the audio back${if (AudioFocus.reclaim()) "" else " refused"}")
                playWhenReady -> Car.button("Android Auto play", mayStart = false)
                now?.transmitting != true && settling() != null ->
                    println("car: Android Auto pause ignored: ${settling()} ms after a pick or the car connecting")
                else -> Car.button("Android Auto pause")
            }
            changed()
            return Futures.immediateVoidFuture()
        }

        override fun handleStop(): ListenableFuture<*> {
            Car.button("Android Auto stop", mayStart = false)
            changed()
            return Futures.immediateVoidFuture()
        }

        override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
            when (seekCommand) {
                Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> Car.step(1)
                Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> Car.step(-1)
                else -> Car.items().getOrNull(mediaItemIndex)?.let { Car.play(it.key) }
            }
            return Futures.immediateVoidFuture()
        }

        /** A channel picked from the car's list. */
        override fun handleSetMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
            val pick = mediaItems.getOrNull(if (startIndex == androidx.media3.common.C.INDEX_UNSET) 0 else startIndex)
            pickedAt = android.os.SystemClock.uptimeMillis()
            pick?.mediaId?.toLongOrNull()?.let { key ->
                // The channel already playing, picked again: the operator
                // wants to hear it, so take the audio back if it was lost.
                if (Car.nowPlaying()?.key == key && silenced(Car.nowPlaying())) AudioFocus.reclaim()
                Car.play(key)?.let { println("car: cannot connect: $it") }
            }
            return Futures.immediateVoidFuture()
        }

        override fun handlePrepare(): ListenableFuture<*> = Futures.immediateVoidFuture()
    }

    /**
     * ListenService starts this while a channel is connected, so the media
     * session lives the whole time: Android Auto and the headset buttons
     * go to the app with the newest session, and without ours they went
     * back to YouTube Music whenever the car reconnected (2026-12-20).
     */
    companion object {
        private const val ROOT = "root"
        private const val TAB = "tab:"
        private const val ART = 300
        private const val SETTLE_MS = 3000L
        private const val C_INDEX_UNSET = androidx.media3.common.C.INDEX_UNSET

        fun start(context: android.content.Context) {
            try {
                context.startService(android.content.Intent(context, CarService::class.java))
            } catch (e: Exception) {
                println("car: could not start the media session: ${e.message}")
            }
        }

        fun stop(context: android.content.Context) {
            context.stopService(android.content.Intent(context, CarService::class.java))
        }
    }
}
