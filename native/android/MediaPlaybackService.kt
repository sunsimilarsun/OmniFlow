package dev.omniflow.omniflow

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * MEDIA-A2 single playback owner.
 *
 * The service owns the only ExoPlayer through PlaybackSessionOwner. Activities,
 * Flutter workspaces and system media controls connect through MediaController.
 * Custom commands that may contain a URL or request-context headers are exposed
 * only to controllers from this package.
 */
@OptIn(UnstableApi::class)
class MediaPlaybackService : MediaSessionService() {
    companion object {
        const val ACTION_SELECT = "dev.omniflow.media.SELECT"
        const val ACTION_SELECT_BROWSER = "dev.omniflow.media.SELECT_BROWSER"
        const val ACTION_SELECT_BROWSER_RESOURCE = "dev.omniflow.media.SELECT_BROWSER_RESOURCE"
        const val ACTION_RETRY_BROWSER = "dev.omniflow.media.RETRY_BROWSER"
        const val ACTION_ATTACH_PLAYLIST = "dev.omniflow.media.ATTACH_PLAYLIST"
        const val ACTION_UPDATE_QUEUE = "dev.omniflow.media.UPDATE_QUEUE"
        const val ACTION_STEP_QUEUE = "dev.omniflow.media.STEP_QUEUE"
        const val ACTION_CYCLE_REPEAT = "dev.omniflow.media.CYCLE_REPEAT"
        const val ACTION_SLEEP = "dev.omniflow.media.SLEEP"
        const val ACTION_STOP_SESSION = "dev.omniflow.media.STOP_SESSION"
        const val ACTION_SEEK_TO_MATCHED = "dev.omniflow.media.SEEK_TO_MATCHED"

        const val ARG_URL = "url"
        const val ARG_RESOURCE_ID = "resourceId"
        const val ARG_BROWSER_SESSION = "browserSession"
        const val ARG_KIND = "kind"
        const val ARG_TITLE = "title"
        const val ARG_REFERER = "referer"
        const val ARG_USER_AGENT = "userAgent"
        const val ARG_OFFLINE = "offline"
        const val ARG_STRICT = "strict"
        const val ARG_FRESH_NETWORK = "freshNetwork"
        const val ARG_POSITION = "positionMs"
        const val ARG_EXPECTED_SESSION_ID = "expectedSessionId"
        const val ARG_EXPECTED_MEDIA_REF = "expectedMediaRef"
        const val ARG_EXPECTED_GENERATION = "expectedGeneration"
        const val ARG_SPEED = "speed"
        const val ARG_WANTS_PLAY = "wantsPlay"
        const val ARG_PLAYLIST_TOKEN = "playlistToken"
        const val ARG_EXPECTED_PLAYLIST_TOKEN = "expectedPlaylistToken"
        const val ARG_DIRECTION = "direction"
        const val ARG_AUTOMATIC = "automatic"
        const val ARG_SLEEP_MODE = "sleepMode"
        const val ARG_SLEEP_MINUTES = "sleepMinutes"

        private const val QUEUE_SELECT_TIMEOUT_MS = 8_000L

        const val SLEEP_CANCEL = "cancel"
        const val SLEEP_MINUTES = "minutes"
        const val SLEEP_END = "end"
    }

    private lateinit var owner: PlaybackSessionOwner
    private lateinit var mediaSession: MediaSession
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "omniflow-media-session").apply { isDaemon = true }
    }
    private val queue = AudioQueueState()
    private var playlist: List<MediaPlaylistStore.Item> = emptyList()
    private var playlistToken: String? = null
    private var repeatGeneration = 0L
    private var destroyed = false
    private var queueSelectionGeneration = 0L
    private var selectionGeneration = 0L
    private val pendingQueueReceipts = LinkedHashSet<SettableFuture<SessionResult>>()
    private val pendingQueueDeadlines = HashMap<SettableFuture<SessionResult>, Runnable>()
    private var sessionError = ""
    private var stopAtEndId: String? = null
    private var sleepDeadlineElapsed = 0L
    private var advancePendingId: String? = null
    private val sessionId = UUID.randomUUID().toString()

    private val pauseAtDeadline = Runnable {
        sleepDeadlineElapsed = 0L
        if (::owner.isInitialized && owner.selection?.isAudio() == true) owner.pause()
        publish()
    }
    private val snapshotTick = object : Runnable {
        override fun run() {
            if (destroyed || !::owner.isInitialized) return
            publish()
            val selected = owner.selection
            if (selected != null) {
                main.postDelayed(this, if (owner.player.isPlaying) 1000L else 4000L)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        owner = PlaybackSessionOwner(applicationContext, wantsPlay = false)
        owner.onChanged = {
            handlePlaybackChange()
            scheduleSnapshotTick()
        }
        val resumeIntent = PendingIntent.getActivity(
            this,
            5302,
            Intent(this, MediaPlayerActivity::class.java).apply {
                putExtra(MediaPlayerActivity.EXTRA_RESUME_SESSION, true)
                addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        mediaSession = MediaSession.Builder(this, owner.player)
            .setSessionActivity(resumeIntent)
            .setCallback(SessionCallback())
            .build()
        publish()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession =
        mediaSession

    override fun onDestroy() {
        destroyed = true
        repeatGeneration += 1
        invalidatePendingQueueCommands()
        main.removeCallbacksAndMessages(null)
        io.shutdownNow()
        // Release the session before its Player (Media3 service lifetime contract).
        if (::mediaSession.isInitialized) mediaSession.release()
        if (::owner.isInitialized) {
            owner.onChanged = null
            owner.close()
        }
        MediaPlaybackRuntime.clear(sessionId)
        super.onDestroy()
    }

    private fun isAppController(controller: MediaSession.ControllerInfo): Boolean =
        controller.packageName == packageName && controller.uid == Process.myUid()

    private inner class SessionCallback : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            if (!isAppController(controller) && !controller.isTrusted) {
                return MediaSession.ConnectionResult.reject()
            }
            val builder = MediaSession.ConnectionResult.AcceptedResultBuilder(session)
            if (isAppController(controller)) {
                val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                    .buildUpon()
                    .add(SessionCommand(ACTION_SELECT, Bundle.EMPTY))
                    .add(SessionCommand(ACTION_SELECT_BROWSER, Bundle.EMPTY))
                    .add(SessionCommand(ACTION_SELECT_BROWSER_RESOURCE, Bundle.EMPTY))
                    .add(SessionCommand(ACTION_RETRY_BROWSER, Bundle.EMPTY))
                    .add(SessionCommand(ACTION_ATTACH_PLAYLIST, Bundle.EMPTY))
                    .add(SessionCommand(ACTION_UPDATE_QUEUE, Bundle.EMPTY))
                    .add(SessionCommand(ACTION_STEP_QUEUE, Bundle.EMPTY))
                    .add(SessionCommand(ACTION_CYCLE_REPEAT, Bundle.EMPTY))
                    .add(SessionCommand(ACTION_SLEEP, Bundle.EMPTY))
                    .add(SessionCommand(ACTION_STOP_SESSION, Bundle.EMPTY))
                    .add(SessionCommand(ACTION_SEEK_TO_MATCHED, Bundle.EMPTY))
                    .build()
                builder.setAvailableSessionCommands(commands)
            } else {
                // GET_CURRENT_MEDIA_ITEM and GET_TIMELINE expose MediaItem.localConfiguration
                // (including its signed URI). Trusted external media surfaces receive only
                // safe metadata and controls for the *current* item, never its source URI.
                builder.setAvailablePlayerCommands(
                    Player.Commands.Builder()
                        .add(Player.COMMAND_PLAY_PAUSE)
                        .add(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                        .add(Player.COMMAND_GET_METADATA)
                        .add(Player.COMMAND_GET_AUDIO_ATTRIBUTES)
                        .add(Player.COMMAND_GET_VOLUME)
                        .build(),
                )
            }
            return builder.build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (!isAppController(controller)) {
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
            }
            if (customCommand.customAction == ACTION_STEP_QUEUE) {
                // Next/previous only succeed after the download-index decision
                // and the actual service selection have completed.
                return stepQueue(
                    args.getInt(ARG_DIRECTION, 0),
                    args.getBoolean(ARG_AUTOMATIC, false),
                )
            }
            if (customCommand.customAction == ACTION_UPDATE_QUEUE) return updateQueue(args)
            val handled = when (customCommand.customAction) {
                ACTION_SELECT -> selectFromArgs(args)
                ACTION_SELECT_BROWSER -> selectBrowserFromArgs(args)
                ACTION_SELECT_BROWSER_RESOURCE -> selectBrowserResourceFromArgs(args)
                ACTION_RETRY_BROWSER -> {
                    val token = args.getString(ARG_BROWSER_SESSION)
                    token != null && token == owner.browserSessionToken && owner.retryBrowser()
                }
                ACTION_ATTACH_PLAYLIST -> attachPlaylist(args.getString(ARG_PLAYLIST_TOKEN))
                ACTION_CYCLE_REPEAT -> {
                    queue.cycleRepeat()
                    publish()
                    true
                }
                ACTION_SLEEP -> configureSleep(args)
                ACTION_STOP_SESSION -> stopPlaybackSession()
                ACTION_SEEK_TO_MATCHED -> seekToMatched(args)
                else -> false
            }
            return Futures.immediateFuture(
                SessionResult(
                    if (handled) SessionResult.RESULT_SUCCESS
                    else SessionError.ERROR_BAD_VALUE,
                ),
            )
        }
    }

    private fun selectBrowserFromArgs(args: Bundle): Boolean {
        val token = args.getString(ARG_BROWSER_SESSION) ?: return false
        // Reattaching an Activity is idempotent, including a deliberately paused session.
        if (token == owner.browserSessionToken) return true
        val session = MediaBrowserSessions.claim(token) ?: return false
        invalidatePendingQueueCommands()
        repeatGeneration += 1
        playlistToken = null
        playlist = listOf(session.candidate.item)
        queue.replace(emptyList(), "")
        cancelSleepTimer(); stopAtEndId = null; advancePendingId = null
        sessionError = ""
        selectionGeneration += 1
        owner.selectBrowser(session, args.getBoolean(ARG_WANTS_PLAY, true) && !session.saveOnly)
        publish()
        return true
    }

    private fun selectBrowserResourceFromArgs(args: Bundle): Boolean {
        val token = args.getString(ARG_BROWSER_SESSION) ?: return false
        val resourceId = args.getString(ARG_RESOURCE_ID) ?: return false
        if (token != owner.browserSessionToken) return false
        val session = MediaBrowserSessions.peek(token) ?: return false
        if (session.resources.none { it.id == resourceId }) return false
        if (session.resource.id == resourceId) return true
        invalidatePendingQueueCommands()
        repeatGeneration += 1
        cancelSleepTimer(); stopAtEndId = null; advancePendingId = null
        sessionError = ""
        selectionGeneration += 1
        if (!owner.selectBrowserResource(resourceId)) return false
        playlist = listOf(session.candidate.item)
        publish()
        return true
    }

    private fun selectFromArgs(args: Bundle): Boolean {
        var item = MediaPlaylistStore.item(
            args.getString(ARG_URL).orEmpty(),
            args.getString(ARG_KIND).orEmpty(),
            args.getString(ARG_TITLE).orEmpty(),
            mapOf(
                "Referer" to args.getString(ARG_REFERER).orEmpty(),
                "User-Agent" to args.getString(ARG_USER_AGENT).orEmpty(),
            ),
        ) ?: return false
        val speed = args.getFloat(ARG_SPEED, 1f)
        val position = args.getLong(ARG_POSITION, 0L).coerceAtLeast(0L)
        val offline = args.getBoolean(ARG_OFFLINE, false)
        val strict = args.getBoolean(ARG_STRICT, false)
        val freshNetwork = args.getBoolean(ARG_FRESH_NETWORK, false)
        if (freshNetwork && (item.isLocal() || offline || strict)) return false
        val requestedId = args.getString(ARG_RESOURCE_ID)
        if (requestedId != null && !requestedId.matches(Regex("[a-f0-9]{64}"))) return false
        if (requestedId != null && requestedId != item.id) {
            // Only an existing saved resource may supply its full-context identity.
            // App-private commands still recheck the actual index and exact URI;
            // a forged or stale id must never select another resource's cache.
            if ((!offline && !strict) || freshNetwork || item.isLocal()) return false
            val saved = runCatching { MediaOfflineDownloads.task(this, requestedId) }.getOrNull() ?: return false
            if (saved.request.id != requestedId || saved.request.uri.toString() != item.url ||
                saved.state in setOf(androidx.media3.exoplayer.offline.Download.STATE_REMOVING,
                    androidx.media3.exoplayer.offline.Download.STATE_RESTARTING) ||
                strict && saved.state != androidx.media3.exoplayer.offline.Download.STATE_COMPLETED) return false
            item = item.copy(id = requestedId)
        }
        val wantsPlay = args.getBoolean(ARG_WANTS_PLAY, true)
        val requestedToken = args.getString(ARG_PLAYLIST_TOKEN)
        invalidatePendingQueueCommands()
        val previous = owner.selection
        // Explicit selection and queue ownership are one serialized session command.
        // A separate Activity-side ATTACH command could arrive before SELECT and be
        // rejected (no selected item), or replace a newer queue on UI reattachment.
        val sameQueue = requestedToken != null && requestedToken == playlistToken
        if (!sameQueue) playlist = listOf(item)
        if (playlist.none { it.id == item.id }) {
            playlist = (playlist + item).distinctBy { it.id }.take(MediaPlaylistStore.MAX_ITEMS)
        }
        if (item.isAudio()) {
            queue.replace(playlist.filter { it.isAudio() }.map { it.id }, item.id)
            if (stopAtEndId != item.id) stopAtEndId = null
        } else {
            queue.replace(emptyList(), "")
            stopAtEndId = null
            cancelSleepTimer()
        }
        if (previous?.id != item.id) advancePendingId = null
        sessionError = ""
        selectionGeneration += 1 // Every explicit reselect invalidates older timepoint tokens.
        owner.select(item, offline, strict, position, speed, freshNetwork)
        owner.setWantsPlay(wantsPlay)
        if (requestedToken != null) {
            if (!sameQueue) attachPlaylist(requestedToken)
        } else {
            repeatGeneration += 1 // Discard any previous asynchronous playlist load.
            playlistToken = null
        }
        publish()
        return true
    }

    private fun attachPlaylist(token: String?): Boolean {
        if (owner.browserSessionToken != null) return false
        val current = owner.selection ?: return false
        val ticket = ++repeatGeneration
        playlistToken = token
        if (token == null) {
            playlist = listOf(current)
            if (current.isAudio()) queue.replace(listOf(current.id), current.id)
            publish()
            return true
        }
        io.execute {
            val found = MediaPlaylistStore.load(applicationContext, token)
            main.post {
                if (destroyed || ticket != repeatGeneration || !::owner.isInitialized) return@post
                val selected = owner.selection ?: return@post
                val restored = found.orEmpty()
                    .distinctBy { it.id }
                    .take(MediaPlaylistStore.MAX_ITEMS)
                playlist = if (restored.any { it.id == selected.id }) restored
                    else (restored.take(MediaPlaylistStore.MAX_ITEMS - 1) + selected)
                if (selected.isAudio()) queue.replace(playlist.filter { it.isAudio() }.map { it.id }, selected.id)
                publish()
            }
        }
        return true
    }

    /** Editing a queue never selects a source or resets transport state. */
    private fun updateQueue(args: Bundle): ListenableFuture<SessionResult> {
        if (owner.browserSessionToken != null) return completedQueueResult(SessionError.ERROR_BAD_VALUE)
        val selected = owner.selection ?: return completedQueueResult(SessionError.ERROR_BAD_VALUE)
        val expectedId = args.getString(ARG_EXPECTED_MEDIA_REF)
        val expectedGeneration = args.getLong(ARG_EXPECTED_GENERATION, -1)
        val expectedToken = args.getString(ARG_EXPECTED_PLAYLIST_TOKEN)
        if (args.getString(ARG_EXPECTED_SESSION_ID) != sessionId || expectedId != selected.id ||
            expectedGeneration != selectionGeneration || expectedToken != playlistToken)
            return completedQueueResult(SessionError.ERROR_BAD_VALUE)
        val token = args.getString(ARG_PLAYLIST_TOKEN)
            ?: return completedQueueResult(SessionError.ERROR_BAD_VALUE)
        invalidatePendingQueueCommands()
        val ticket = ++repeatGeneration
        val receipt = SettableFuture.create<SessionResult>()
        pendingQueueReceipts.add(receipt)
        val timeout = Runnable { completeQueueResult(receipt, SessionError.ERROR_BAD_VALUE) }
        pendingQueueDeadlines[receipt] = timeout
        main.postDelayed(timeout, QUEUE_SELECT_TIMEOUT_MS)
        io.execute {
            val found = MediaPlaylistStore.load(applicationContext, token)
            main.post {
                if (receipt !in pendingQueueReceipts) return@post
                val valid = !destroyed && ticket == repeatGeneration && expectedGeneration == selectionGeneration &&
                    owner.selection?.id == expectedId && playlistToken == expectedToken && found?.any { it.id == expectedId } == true
                if (!valid) {
                    completeQueueResult(receipt, SessionError.ERROR_BAD_VALUE)
                    return@post
                }
                playlist = checkNotNull(found).distinctBy { it.id }.take(MediaPlaylistStore.MAX_ITEMS)
                playlistToken = token
                queue.replace(if (selected.isAudio()) playlist.filter { it.isAudio() }.map { it.id } else emptyList(),
                    if (selected.isAudio()) selected.id else "")
                publish()
                completeQueueResult(receipt, SessionResult.RESULT_SUCCESS)
            }
        }
        return receipt
    }

    private fun completedQueueResult(code: Int): ListenableFuture<SessionResult> =
        Futures.immediateFuture(SessionResult(code))

    private fun completeQueueResult(receipt: SettableFuture<SessionResult>, code: Int) {
        pendingQueueDeadlines.remove(receipt)?.let { main.removeCallbacks(it) }
        pendingQueueReceipts.remove(receipt)
        receipt.set(SessionResult(code))
    }

    private fun invalidatePendingQueueCommands() {
        queueSelectionGeneration += 1
        pendingQueueReceipts.toList().forEach {
            completeQueueResult(it, SessionError.ERROR_BAD_VALUE)
        }
    }

    private fun stepQueue(direction: Int, automatic: Boolean): ListenableFuture<SessionResult> {
        if (owner.browserSessionToken != null) return completedQueueResult(SessionError.ERROR_BAD_VALUE)
        val selected = owner.selection
        if (selected?.isAudio() != true || direction !in setOf(-1, 1)) {
            return completedQueueResult(SessionError.ERROR_BAD_VALUE)
        }
        val targetId = queue.target(direction, automatic)
        if (targetId == null) {
            if (automatic) {
                owner.pause()
                publish()
                return completedQueueResult(SessionResult.RESULT_SUCCESS)
            }
            return completedQueueResult(SessionError.ERROR_BAD_VALUE)
        }
        if (targetId == selected.id) {
            if (automatic && owner.snapshot().ended) owner.toggle()
            publish()
            return completedQueueResult(SessionResult.RESULT_SUCCESS)
        }
        val target = playlist.firstOrNull { it.id == targetId && it.isAudio() }
            ?: return completedQueueResult(SessionError.ERROR_BAD_VALUE)
        return selectQueueTarget(target)
    }

    private fun selectQueueTarget(target: MediaPlaylistStore.Item): ListenableFuture<SessionResult> {
        val previousId = owner.selection?.id
            ?: return completedQueueResult(SessionError.ERROR_BAD_VALUE)
        // A new command supersedes an older in-flight index lookup. Both the
        // service state and the waiting Flutter call receive this cancellation.
        invalidatePendingQueueCommands()
        val ticket = queueSelectionGeneration
        val receipt = SettableFuture.create<SessionResult>()
        pendingQueueReceipts.add(receipt)
        val deadline = Runnable {
            if (receipt in pendingQueueReceipts) {
                sessionError = "保存状态查询超时；已暂停且未重新请求媒体"
                owner.pause()
                publish()
                invalidatePendingQueueCommands()
            }
        }
        pendingQueueDeadlines[receipt] = deadline
        main.postDelayed(deadline, QUEUE_SELECT_TIMEOUT_MS)
        val source = try {
            MediaOfflineDownloads.listSource(this)
        } catch (_: Exception) {
            sessionError = "无法核对下一首的保存状态；已暂停且未偷偷回源"
            owner.pause()
            publish()
            completeQueueResult(receipt, SessionError.ERROR_BAD_VALUE)
            return receipt
        }
        try {
            io.execute {
                val state = runCatching {
                    source.activeDownloads.firstOrNull {
                        it.request.id == MediaOfflineDownloads.stableId(target.url, target.headers())
                    } ?: source.index.getDownload(MediaOfflineDownloads.stableId(target.url, target.headers()))
                }
                main.post {
                    if (destroyed || ticket != queueSelectionGeneration ||
                        owner.selection?.id != previousId) {
                        completeQueueResult(receipt, SessionError.ERROR_BAD_VALUE)
                        return@post
                    }
                    if (state.isFailure) {
                        sessionError = "无法读取下一首保存状态；已暂停且未自动重试"
                        owner.pause()
                        publish()
                        completeQueueResult(receipt, SessionError.ERROR_BAD_VALUE)
                        return@post
                    }
                    val task = state.getOrNull()
                    val reuse = MediaOfflineDownloads.reuseModeForState(task?.state)
                    if (reuse == MediaOfflineDownloads.ReuseMode.BUSY) {
                        sessionError = "下一首资源正在移除或重建；已暂停"
                        owner.pause()
                        publish()
                        completeQueueResult(receipt, SessionError.ERROR_BAD_VALUE)
                        return@post
                    }
                    val offline = reuse != MediaOfflineDownloads.ReuseMode.NONE
                    val strict = reuse == MediaOfflineDownloads.ReuseMode.COMPLETED
                    queue.select(target.id)
                    stopAtEndId = stopAtEndId?.takeIf { it == target.id }
                    advancePendingId = null
                    sessionError = ""
                    selectionGeneration += 1 // Advance epoch before owner callbacks publish.
                    owner.select(
                        target,
                        offline = offline,
                        cacheOnly = strict,
                        positionMs = 0L,
                        speed = owner.snapshot().speed,
                    )
                    publish()
                    completeQueueResult(receipt, SessionResult.RESULT_SUCCESS)
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            sessionError = "媒体队列服务已经关闭；未切换资源"
            owner.pause()
            publish()
            completeQueueResult(receipt, SessionError.ERROR_BAD_VALUE)
        }
        return receipt
    }

    /**
     * All identity checks and the Player seek run on the service main thread.
     * A queued timepoint cannot jump into a newly selected track or session.
     * Neither the command nor its receipt contains a URL or request headers.
     */
    private fun seekToMatched(args: Bundle): Boolean {
        val selected = owner.selection ?: return false
        if (owner.player.currentMediaItem?.mediaId != selected.id) return false
        val ui = owner.snapshot()
        val target = MediaSeekPolicy.targetPosition(
            expectedSessionId = args.getString(ARG_EXPECTED_SESSION_ID),
            expectedMediaRef = args.getString(ARG_EXPECTED_MEDIA_REF),
            expectedGeneration = args.getLong(ARG_EXPECTED_GENERATION, -1L),
            sessionId = sessionId,
            mediaRef = selected.id,
            generation = selectionGeneration,
            positionMs = args.getLong(ARG_POSITION, -1L),
            durationMs = ui.durationMs,
            seekable = ui.seekable,
            preparing = ui.preparing,
        ) ?: return false
        owner.player.seekTo(target)
        publish()
        return true
    }

    private fun stopPlaybackSession(): Boolean {
        repeatGeneration += 1
        invalidatePendingQueueCommands()
        cancelSleepTimer()
        playlist = emptyList()
        playlistToken = null
        queue.replace(emptyList(), "")
        stopAtEndId = null
        advancePendingId = null
        sessionError = ""
        selectionGeneration += 1
        owner.stopSelection()
        publish()
        return true
    }

    private fun configureSleep(args: Bundle): Boolean {
        return when (args.getString(ARG_SLEEP_MODE)) {
            SLEEP_CANCEL -> {
                cancelSleepTimer()
                stopAtEndId = null
                publish()
                true
            }
            SLEEP_END -> {
                cancelSleepTimer()
                stopAtEndId = owner.selection?.takeIf { it.isAudio() }?.id ?: return false
                publish()
                true
            }
            SLEEP_MINUTES -> {
                val minutes = args.getInt(ARG_SLEEP_MINUTES, 0)
                if (minutes !in 1..24 * 60 || owner.selection?.isAudio() != true) return false
                stopAtEndId = null
                main.removeCallbacks(pauseAtDeadline)
                val delay = minutes * 60_000L
                sleepDeadlineElapsed = SystemClock.elapsedRealtime() + delay
                main.postDelayed(pauseAtDeadline, delay)
                publish()
                true
            }
            else -> false
        }
    }

    private fun cancelSleepTimer() {
        main.removeCallbacks(pauseAtDeadline)
        sleepDeadlineElapsed = 0L
    }

    private fun handlePlaybackChange() {
        if (destroyed) return
        val selected = owner.selection
        val snapshot = owner.snapshot()
        if (owner.browserSessionToken != null) {
            if (playlist.singleOrNull()?.id != selected?.id) {
                selectionGeneration += 1
                playlist = listOfNotNull(selected)
            }
            publish()
            return
        }
        if (selected?.isAudio() == true) {
            if (!snapshot.ended) {
                advancePendingId = null
            } else if (snapshot.wantsPlay && advancePendingId != selected.id) {
                advancePendingId = selected.id
                main.post {
                    if (destroyed || !::owner.isInitialized || owner.selection?.id != selected.id) return@post
                    val latest = owner.snapshot()
                    if (!latest.ended) return@post
                    if (stopAtEndId == selected.id) {
                        stopAtEndId = null
                        owner.pause()
                    } else {
                        stepQueue(1, automatic = true)
                    }
                }
            }
        }
        publish()
    }

    private fun scheduleSnapshotTick() {
        if (destroyed) return
        main.removeCallbacks(snapshotTick)
        if (owner.selection != null) main.postDelayed(snapshotTick, 1000L)
    }

    private fun publish() {
        if (destroyed || !::owner.isInitialized) return
        owner.rememberPosition()
        val selected = owner.selection
        val rawUi = owner.snapshot()
        val ui = if (sessionError.isBlank()) rawUi else rawUi.copy(
            error = sessionError,
            message = "操作未完成",
            preparing = false,
        )
        val audio = selected?.isAudio() == true
        MediaPlaybackRuntime.publish(
            sessionId = sessionId,
            generation = selectionGeneration,
            item = selected,
            ui = ui.copy(
                queuePosition = if (audio) queue.position else -1,
                queueCount = if (audio) queue.count else 0,
                canPrevious = audio && queue.canPrevious(),
                canNext = audio && queue.canNext(),
                repeatMode = if (audio) queue.repeatMode else AudioRepeatMode.ORDER,
                sleepDeadlineElapsed = sleepDeadlineElapsed,
                stopAtEnd = audio && stopAtEndId == selected?.id,
            ),
            requestedOffline = owner.requestedOffline,
            strictOffline = owner.strictOffline,
            playlistToken = playlistToken,
            freshNetwork = owner.freshNetwork,
            playlistItems = playlist.toList(),
            browserSessionToken = owner.browserSessionToken,
        )
    }
}

/**
 * Process-local read-only projection. Reading it never starts the service or
 * touches the network. Public maps deliberately contain mediaRef, never a URL.
 */
internal object MediaPlaybackRuntime {
    internal data class State(
        val sessionId: String,
        val generation: Long,
        val item: MediaPlaylistStore.Item?,
        val ui: PlayerUiSnapshot,
        val requestedOffline: Boolean,
        val strictOffline: Boolean,
        val playlistToken: String?,
        val freshNetwork: Boolean = false,
        val playlistItems: List<MediaPlaylistStore.Item> = emptyList(),
        val browserSessionToken: String? = null,
    )

    @Volatile private var state: State? = null

    @Synchronized
    fun publish(
        sessionId: String,
        generation: Long,
        item: MediaPlaylistStore.Item?,
        ui: PlayerUiSnapshot,
        requestedOffline: Boolean,
        strictOffline: Boolean,
        playlistToken: String?,
        freshNetwork: Boolean = false,
        playlistItems: List<MediaPlaylistStore.Item> = emptyList(),
        browserSessionToken: String? = null,
    ) {
        state = State(
            sessionId,
            generation,
            item,
            ui,
            requestedOffline,
            strictOffline,
            playlistToken,
            freshNetwork,
            playlistItems.toList(),
            browserSessionToken,
        )
    }

    fun currentState(): State? = state
    fun currentItem(): MediaPlaylistStore.Item? = state?.item
    fun currentPlaylistToken(): String? = state?.playlistToken
    // App-private projection only. The public wire map never exposes source URLs.
    fun currentPlaylist(): List<MediaPlaylistStore.Item> = state?.playlistItems?.toList().orEmpty()

    fun currentWire(): Map<String, Any?>? {
        val current = state ?: return null
        val item = current.item ?: return null
        val ui = current.ui
        return mapOf(
            "schemaVersion" to 1,
            "sessionId" to current.sessionId,
            "generation" to current.generation,
            "mediaRef" to item.id,
            "isAudio" to item.isAudio(),
            "title" to item.displayTitle(),
            "positionMs" to ui.positionMs.coerceAtLeast(0L),
            "durationMs" to ui.durationMs,
            "seekable" to ui.seekable,
            "playing" to ui.playing,
            "wantsPlay" to ui.wantsPlay,
            "buffering" to ui.buffering,
            "speed" to ui.speed,
            "message" to ui.message.take(160),
            "error" to ui.error.take(160),
            "queuePosition" to ui.queuePosition,
            "queueCount" to ui.queueCount,
            "canPrevious" to ui.canPrevious,
            "canNext" to ui.canNext,
            "repeatMode" to ui.repeatMode.name,
            "sleepDeadlineElapsed" to ui.sleepDeadlineElapsed,
            "stopAtEnd" to ui.stopAtEnd,
        )
    }

    @Synchronized
    fun clear(sessionId: String) {
        if (state?.sessionId == sessionId) state = null
    }
}

/** UI-side controller. Releasing it never releases the service-owned Player. */
@OptIn(UnstableApi::class)
internal class PlaybackSessionClient private constructor(
    private val controller: MediaController,
) {
    var onChanged: (() -> Unit)? = null
    val player: Player get() = controller
    val selection: MediaPlaylistStore.Item? get() = MediaPlaybackRuntime.currentItem()
    val requestedOffline: Boolean get() = MediaPlaybackRuntime.currentState()?.requestedOffline ?: false
    val strictOffline: Boolean get() = MediaPlaybackRuntime.currentState()?.strictOffline ?: false
    val freshNetwork: Boolean get() = MediaPlaybackRuntime.currentState()?.freshNetwork ?: false
    val browserSessionToken: String? get() = MediaPlaybackRuntime.currentState()?.browserSessionToken

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            onChanged?.invoke()
        }
    }

    init {
        controller.addListener(listener)
    }

    fun snapshot(): PlayerUiSnapshot {
        val state = MediaPlaybackRuntime.currentState()
        val runtime = state?.ui ?: PlayerUiSnapshot()
        // MediaController may still expose the previous item while the service
        // prepares the next one. Never overwrite its authoritative preparing,
        // error or intended-play state with this stale controller projection.
        if (runtime.preparing || state?.item?.id != controller.currentMediaItem?.mediaId) {
            return runtime
        }
        return runtime.copy(
            buffering = controller.playbackState == Player.STATE_BUFFERING,
            playing = controller.isPlaying,
            wantsPlay = controller.playWhenReady,
            ended = controller.playbackState == Player.STATE_ENDED,
            positionMs = controller.currentPosition.coerceAtLeast(0L),
            durationMs = controller.duration,
            bufferedPositionMs = controller.bufferedPosition.coerceAtLeast(0L),
            seekable = controller.isCurrentMediaItemSeekable,
            speed = controller.playbackParameters.speed,
        )
    }

    fun toggleFromPip() = toggle()

    fun toggle() {
        if (controller.playbackState == Player.STATE_ENDED) {
            controller.seekToDefaultPosition()
            controller.play()
        } else if (controller.playWhenReady) {
            controller.pause()
        } else {
            controller.play()
        }
    }

    fun pause() = controller.pause()

    fun seek(delta: Long) {
        val next = PlaybackMath.seek(
            controller.currentPosition,
            delta,
            controller.duration,
            controller.isCurrentMediaItemSeekable,
        ) ?: return
        controller.seekTo(next)
    }

    fun seekTo(positionMs: Long) {
        if (!controller.isCurrentMediaItemSeekable || controller.duration <= 0L) return
        controller.seekTo(positionMs.coerceIn(0L, controller.duration))
    }

    /** For B10 timepoints: service rechecks all identities immediately before seek. */
    fun seekToMatched(
        sessionId: String,
        mediaRef: String,
        generation: Long,
        positionMs: Long,
    ): ListenableFuture<SessionResult> = send(
        MediaPlaybackService.ACTION_SEEK_TO_MATCHED,
        Bundle().apply {
            putString(MediaPlaybackService.ARG_EXPECTED_SESSION_ID, sessionId)
            putString(MediaPlaybackService.ARG_EXPECTED_MEDIA_REF, mediaRef)
            putLong(MediaPlaybackService.ARG_EXPECTED_GENERATION, generation)
            putLong(MediaPlaybackService.ARG_POSITION, positionMs)
        },
    )

    fun seekFraction(value: Int) {
        if (!controller.isCurrentMediaItemSeekable) return
        PlaybackMath.fromSlider(value, controller.duration)?.let(controller::seekTo)
    }

    fun setSpeed(value: Float) {
        controller.setPlaybackSpeed(PlaybackMath.speed(value))
    }

    /** No URL or headers cross the session command boundary for browser sources. */
    fun selectBrowser(token: String, wantsPlay: Boolean = true): ListenableFuture<SessionResult> = send(
        MediaPlaybackService.ACTION_SELECT_BROWSER,
        Bundle().apply {
            putString(MediaPlaybackService.ARG_BROWSER_SESSION, token)
            putBoolean(MediaPlaybackService.ARG_WANTS_PLAY, wantsPlay)
        },
    )

    fun retryBrowser(): ListenableFuture<SessionResult> = send(
        MediaPlaybackService.ACTION_RETRY_BROWSER,
        Bundle().apply { putString(MediaPlaybackService.ARG_BROWSER_SESSION, browserSessionToken) },
    )

    fun selectBrowserResource(token: String, resourceId: String): ListenableFuture<SessionResult> = send(
        MediaPlaybackService.ACTION_SELECT_BROWSER_RESOURCE,
        Bundle().apply {
            putString(MediaPlaybackService.ARG_BROWSER_SESSION, token)
            putString(MediaPlaybackService.ARG_RESOURCE_ID, resourceId)
        },
    )

    fun select(
        item: MediaPlaylistStore.Item,
        offline: Boolean,
        cacheOnly: Boolean,
        positionMs: Long = 0L,
        speed: Float = 1f,
        wantsPlay: Boolean? = null,
        playlistToken: String? = null,
        freshNetwork: Boolean = false,
    ): ListenableFuture<SessionResult> {
        return send(
            MediaPlaybackService.ACTION_SELECT,
            Bundle().apply {
                putString(MediaPlaybackService.ARG_PLAYLIST_TOKEN, playlistToken)
                putString(MediaPlaybackService.ARG_URL, item.url)
                if (!freshNetwork && (offline || cacheOnly)) putString(MediaPlaybackService.ARG_RESOURCE_ID, item.id)
                putString(MediaPlaybackService.ARG_KIND, item.kind)
                putString(MediaPlaybackService.ARG_TITLE, item.title)
                putString(MediaPlaybackService.ARG_REFERER, item.referer)
                putString(MediaPlaybackService.ARG_USER_AGENT, item.userAgent)
                putBoolean(MediaPlaybackService.ARG_OFFLINE, offline || cacheOnly)
                putBoolean(MediaPlaybackService.ARG_STRICT, cacheOnly)
                putBoolean(MediaPlaybackService.ARG_FRESH_NETWORK, freshNetwork)
                putLong(MediaPlaybackService.ARG_POSITION, positionMs.coerceAtLeast(0L))
                putFloat(MediaPlaybackService.ARG_SPEED, PlaybackMath.speed(speed))
                putBoolean(
                    MediaPlaybackService.ARG_WANTS_PLAY,
                    wantsPlay ?: if (controller.mediaItemCount == 0) true else controller.playWhenReady,
                )
            },
        )
    }

    fun attachPlaylist(token: String?) {
        send(
            MediaPlaybackService.ACTION_ATTACH_PLAYLIST,
            Bundle().apply { putString(MediaPlaybackService.ARG_PLAYLIST_TOKEN, token) },
        )
    }

    fun updateQueue(playlistToken: String, expectedCurrentId: String,
                    expectedPlaylistToken: String? = MediaPlaybackRuntime.currentPlaylistToken()): ListenableFuture<SessionResult> {
        val state = MediaPlaybackRuntime.currentState()
        return send(MediaPlaybackService.ACTION_UPDATE_QUEUE, Bundle().apply {
            putString(MediaPlaybackService.ARG_PLAYLIST_TOKEN, playlistToken)
            putString(MediaPlaybackService.ARG_EXPECTED_SESSION_ID, state?.sessionId)
            putString(MediaPlaybackService.ARG_EXPECTED_MEDIA_REF, expectedCurrentId)
            putString(MediaPlaybackService.ARG_EXPECTED_PLAYLIST_TOKEN, expectedPlaylistToken)
            putLong(MediaPlaybackService.ARG_EXPECTED_GENERATION, state?.generation ?: -1)
        })
    }

    fun stepQueue(direction: Int, automatic: Boolean = false): ListenableFuture<SessionResult> {
        return send(
            MediaPlaybackService.ACTION_STEP_QUEUE,
            Bundle().apply {
                putInt(MediaPlaybackService.ARG_DIRECTION, direction)
                putBoolean(MediaPlaybackService.ARG_AUTOMATIC, automatic)
            },
        )
    }

    fun cycleRepeat(): ListenableFuture<SessionResult> =
        send(MediaPlaybackService.ACTION_CYCLE_REPEAT, Bundle.EMPTY)

    fun sleepMinutes(minutes: Int): ListenableFuture<SessionResult> = send(
        MediaPlaybackService.ACTION_SLEEP,
        Bundle().apply {
            putString(MediaPlaybackService.ARG_SLEEP_MODE, MediaPlaybackService.SLEEP_MINUTES)
            putInt(MediaPlaybackService.ARG_SLEEP_MINUTES, minutes)
        },
    )

    fun sleepAtEnd(): ListenableFuture<SessionResult> = send(
        MediaPlaybackService.ACTION_SLEEP,
        Bundle().apply {
            putString(MediaPlaybackService.ARG_SLEEP_MODE, MediaPlaybackService.SLEEP_END)
        },
    )

    fun cancelSleep(): ListenableFuture<SessionResult> = send(
        MediaPlaybackService.ACTION_SLEEP,
        Bundle().apply {
            putString(MediaPlaybackService.ARG_SLEEP_MODE, MediaPlaybackService.SLEEP_CANCEL)
        },
    )

    fun stopSession(): ListenableFuture<SessionResult> =
        send(MediaPlaybackService.ACTION_STOP_SESSION, Bundle.EMPTY)

    private fun send(action: String, args: Bundle): ListenableFuture<SessionResult> =
        controller.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), args)

    fun close() {
        onChanged = null
        controller.removeListener(listener)
        controller.release()
    }

    companion object {
        fun connect(
            context: Context,
            callback: (Result<PlaybackSessionClient>) -> Unit,
        ): ListenableFuture<MediaController> {
            val app = context.applicationContext
            val token = SessionToken(app, ComponentName(app, MediaPlaybackService::class.java))
            val future = MediaController.Builder(app, token).buildAsync()
            val main = Handler(Looper.getMainLooper())
            // Always dispatch later: a synchronously completed future must not
            // run before the caller stores its controllerFuture reference.
            val executor = Executor { runnable -> main.post(runnable) }
            future.addListener(
                {
                    callback(runCatching { PlaybackSessionClient(future.get()) })
                },
                executor,
            )
            return future
        }
    }
}
