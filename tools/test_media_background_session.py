"""MEDIA-A2 structural and Host-patch guards.

These are SDK-independent checks. They intentionally do not claim Media3 or
Android-device runtime validation.
"""
from __future__ import annotations

import importlib.util
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]


def read(relative: str) -> str:
    return (ROOT / relative).read_text(encoding="utf-8-sig")


def native(name: str) -> str:
    return read("native/android/" + name + ".kt")


def queue_target(service: str) -> str:
    start = service.index("private fun selectQueueTarget")
    return service[start:service.index("private fun ", start + 1)]


def load_patch_module():
    path = ROOT / "scripts/patch_player_host.py"
    spec = importlib.util.spec_from_file_location("patch_player_host", path)
    assert spec and spec.loader
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class MediaBackgroundSessionTests(unittest.TestCase):
    def test_single_exoplayer_builder_remains_in_owner(self):
        owner = native("PlaybackSessionOwner")
        service = native("MediaPlaybackService")
        activity = native("MediaPlayerActivity")
        self.assertEqual(owner.count("ExoPlayer.Builder("), 1)
        self.assertEqual(owner.count("setHandleAudioBecomingNoisy(true)"), 1)
        self.assertIn("setWakeMode(C.WAKE_MODE_LOCAL)", owner)
        self.assertIn("setAudioAttributes(", owner)
        self.assertNotIn("ExoPlayer.Builder(", service)
        self.assertNotIn("ExoPlayer.Builder(", activity)
        self.assertIn("PlaybackSessionOwner(applicationContext", service)
        self.assertIn("PlaybackSessionClient", activity)

    def test_checked_timepoint_seek_is_atomic_and_selection_generation_is_stable(self):
        service = native("MediaPlaybackService")
        host = native("MediaWorkspaceBridge")
        bridge = read("lib/src/media/media_session_bridge.dart")
        policy = native("PlaybackUiState")
        self.assertIn("internal object MediaSeekPolicy", policy)
        self.assertIn("expectedGeneration != generation", policy)
        self.assertIn("!PlaybackMath.canSeek(durationMs, seekable)", policy)
        self.assertIn("ACTION_SEEK_TO_MATCHED -> seekToMatched(args)", service)
        self.assertIn("controller.sendCustomCommand(", service)
        self.assertIn("owner.player.currentMediaItem?.mediaId != selected.id", service)
        self.assertIn("generation = selectionGeneration", service)
        self.assertIn("selectionGeneration += 1 // Every explicit reselect", service)
        self.assertIn("selectionGeneration += 1 // Advance epoch before owner", service)
        self.assertNotIn("generation += 1\\n        state = State", service)
        self.assertIn('"seek_to_checked" ->', host)
        self.assertIn("client.seekToMatched(expectedSession, expectedRef, expectedGeneration, position)", host)
        self.assertIn("Future<void> seekToSnapshot(MediaSessionSnapshot expected, int positionMs)", bridge)
        self.assertIn("'action': 'seek_to_checked'", bridge)
        for name in ("'sessionId'", "'mediaRef'", "'generation'", "'positionMs'"):
            self.assertIn(name, bridge)
        self.assertNotIn("'url'", bridge)

    def test_service_owns_media_session_and_private_commands(self):
        service = native("MediaPlaybackService")
        for token in (
            "class MediaPlaybackService : MediaSessionService()",
            "MediaSession.Builder(this, owner.player)",
            "MediaController.Builder(app, token).buildAsync()",
            "isAppController(controller)",
            "!controller.isTrusted",
            "MediaSession.ConnectionResult.reject()",
            "setAvailablePlayerCommands(",
            "Player.COMMAND_PLAY_PAUSE",
            "Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM",
            "ACTION_SELECT",
            "ACTION_ATTACH_PLAYLIST",
            "ACTION_STOP_SESSION",
        ):
            self.assertIn(token, service)
        self.assertNotIn("SimpleCache(", service)
        self.assertNotIn("DownloadManager(", service)
        self.assertNotIn("onConnectAsync(", service)
        self.assertIn("override fun onConnect(", service)

    def test_trusted_external_controller_cannot_replace_media(self):
        service = native("MediaPlaybackService")
        start = service.index("builder.setAvailablePlayerCommands(")
        end = service.index(".build(),", start)
        external = service[start:end]
        self.assertIn("Player.COMMAND_PLAY_PAUSE", external)
        self.assertIn("Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM", external)
        self.assertIn("Player.COMMAND_GET_METADATA", external)
        self.assertNotIn("Player.COMMAND_GET_CURRENT_MEDIA_ITEM", external)
        self.assertNotIn("Player.COMMAND_GET_TIMELINE", external)
        self.assertNotIn("Player.COMMAND_SET_MEDIA_ITEM", external)
        self.assertNotIn("Player.COMMAND_CHANGE_MEDIA_ITEMS", external)
        self.assertNotIn("ACTION_SELECT", external)

    def test_public_projection_never_contains_source_url_or_headers(self):
        service = native("MediaPlaybackService")
        start = service.index("fun currentWire(): Map<String, Any?>?")
        end = service.index("@Synchronized\n    fun clear", start)
        wire = service[start:end]
        for secret in ('"url"', '"referer"', '"userAgent"', ".url", ".referer", ".userAgent", ".title"):
            self.assertNotIn(secret, wire)
        for required in (
            '"sessionId"',
            '"generation"',
            '"mediaRef"',
            '"positionMs"',
            '"seekable"',
            '"title"',
        ):
            self.assertIn(required, wire)

    def test_public_display_title_never_echoes_http_url(self):
        store = native("MediaPlaylistStore")
        owner = native("PlaybackSessionOwner")
        service = native("MediaPlaybackService")
        self.assertIn("fun displayTitle(): String", store)
        self.assertIn('scheme == "http" || scheme == "https"', store)
        self.assertIn(".setTitle(item.displayTitle())", owner)
        self.assertIn('"title" to item.displayTitle()', service)

    def test_background_queue_reuses_existing_download_identity(self):
        block = queue_target(native("MediaPlaybackService"))
        identity = "MediaOfflineDownloads.stableId(target.url, target.headers())"
        for token in (
            f"it.request.id == {identity}",
            f"source.index.getDownload({identity})",
            "MediaOfflineDownloads.reuseModeForState(task?.state)",
            "val offline = reuse != MediaOfflineDownloads.ReuseMode.NONE",
            "val strict = reuse == MediaOfflineDownloads.ReuseMode.COMPLETED",
            "cacheOnly = strict",
            "offline = offline",
        ):
            self.assertIn(token, block)
        self.assertNotIn("MediaOfflineDownloads.enqueue(", block)

    def test_explicit_stop_clears_session_without_touching_downloads(self):
        owner = native("PlaybackSessionOwner")
        service = native("MediaPlaybackService")
        activity = native("MediaPlayerActivity")
        start = owner.index("fun stopSelection()")
        clear = owner[start:owner.index("fun seek(", start)]
        self.assertIn("selection = null", clear)
        self.assertRegex(clear, r"engine\.playWhenReady = false\s+engine\.stop\(\)\s+engine\.clearMediaItems\(\)")
        self.assertIn("ACTION_STOP_SESSION", service)
        self.assertIn("owner.stopSelection()", service)
        self.assertIn('"停止播放会话" to {stopPlaybackSession()}', activity)
        self.assertIn("code == SessionResult.RESULT_SUCCESS", activity)
        self.assertIn("停止播放未完成；当前会话保持原状态", activity)
        stop = service[service.index("private fun stopPlaybackSession"):]
        stop = stop[:stop.index("private fun configureSleep")]
        for forbidden in (
            "MediaOfflineDownloads.pause(",
            "MediaOfflineDownloads.remove(",
            "MediaOfflineDownloads.enqueue(",
        ):
            self.assertNotIn(forbidden, stop)
            self.assertNotIn(forbidden, clear)

    def test_process_restore_preserves_paused_intent(self):
        service = native("MediaPlaybackService")
        activity = native("MediaPlayerActivity")
        self.assertIn("wantsPlay: Boolean? = null", service)
        self.assertIn("wantsPlay ?: if (controller.mediaItemCount == 0)", service)
        self.assertIn("coldProcessRestore = savedInstanceState != null", activity)
        self.assertIn("retained?.owner == null && MediaPlaybackRuntime.currentItem() == null", activity)
        # Even a paused prepare may start network reads. Cold restoration defers
        # SELECT itself until Play, while a live session keeps its saved intent.
        start = activity.index("if (coldProcessRestore)")
        restore = activity[start:activity.index("loadPlaylist(", start)]
        cold, live = restore.split("} else select(", 1)
        self.assertIn("deferredRestore = requested", cold)
        self.assertNotIn("select(", cold)
        self.assertIn("source.getBoolean(STATE_WANTS, true)", live)
        self.assertIn("putBoolean(STATE_WANTS,deferredRestore == null && s.wantsPlay)", activity)
        start = activity.index('"play"->')
        play = activity[start:activity.index('"back"->', start)]
        self.assertIn("val restored = deferredRestore", play)
        self.assertRegex(play, r"if \(restored != null\) \{\s+deferredRestore = null\s+select\(restored.item, .*wantsPlay = true,")
        self.assertIn("val canReuse = live?.id == initial.id", activity)
        self.assertIn("val playbackIntent = if (!item.isAudio() && !started && !actuallyPip()) false else wantsPlay", activity)
        self.assertIn("owner.select(item, offline, strict, resumeAt, speed, playbackIntent, requestedPlaylistToken, freshNetwork)", activity)

    def test_playlist_selection_is_atomic_and_ui_restoration_read_only(self):
        service = native("MediaPlaybackService")
        activity = native("MediaPlayerActivity")
        self.assertIn("val requestedToken = args.getString(ARG_PLAYLIST_TOKEN)", service)
        self.assertIn("val sameQueue =", service)
        self.assertIn("if (!sameQueue) attachPlaylist(requestedToken)", service)
        self.assertIn("putString(MediaPlaybackService.ARG_PLAYLIST_TOKEN, playlistToken)", service)
        self.assertNotIn("owner.attachPlaylist(token)", activity)
        self.assertIn("private fun loadPlaylist(applyToSession: Boolean = false)", activity)
        self.assertIn("if (applyToSession && token != null && found != null && selected != null)", activity)
        start = activity.index("val receipt = owner.select(")
        selection = activity[start:activity.index("fun resumeAt()", start)]
        self.assertIn("receipt.addListener(", selection)
        self.assertIn("ticket != selectionGeneration) return@addListener", selection)
        rejected = selection.index("if (runCatching { receipt.get() }.getOrNull()?.resultCode != SessionResult.RESULT_SUCCESS)")
        self.assertLess(selection.index("return@addListener", rejected), selection.index("current = item"))

    def test_controller_snapshot_does_not_override_preparing_and_errors(self):
        service = native("MediaPlaybackService")
        start = service.index("fun snapshot(): PlayerUiSnapshot")
        end = service.index("fun toggleFromPip()", start)
        snapshot = service[start:end]
        self.assertIn("if (runtime.preparing", snapshot)
        self.assertIn("state?.item?.id != controller.currentMediaItem?.mediaId", snapshot)
        self.assertIn("return runtime", snapshot)
        self.assertNotIn("preparing = controller.playbackState", snapshot)

    def test_flutter_snapshot_does_not_connect_or_hang_waiting_commands(self):
        host = native("MediaWorkspaceBridge")
        start = host.index('"getMediaSessionSnapshot" ->')
        end = host.index('"mediaSessionCommand" ->', start)
        self.assertNotIn("ensureMediaWorkspaceClient(", host[start:end])
        self.assertIn("mediaWorkspaceSessionId = activeSessionId", host)
        self.assertIn("pending.forEach { it(closed) }", host)
        self.assertIn("Result.failure<PlaybackSessionClient>", host)

    def test_pause_during_prepare_is_not_overridden_by_old_wants_play(self):
        owner = native("PlaybackSessionOwner")
        start = owner.index("override fun onPlayWhenReadyChanged")
        end = owner.index("override fun onPlayerError", start)
        listener = owner[start:end]
        self.assertRegex(listener, r"if \(!syncingTransport\) \{\s+this@PlaybackSessionOwner\.wantsPlay = playWhenReady")
        self.assertNotIn("!preparing", listener)
        self.assertIn("wantsPlay && !preparing && failure.isEmpty()", owner)

    def test_queue_receipt_waits_for_actual_media_selection(self):
        service = native("MediaPlaybackService")
        self.assertIn("SettableFuture.create<SessionResult>()", service)
        self.assertIn("pendingQueueReceipts.add(receipt)", service)
        self.assertIn("completeQueueResult(receipt, SessionResult.RESULT_SUCCESS)", service)
        self.assertIn("invalidatePendingQueueCommands()", service)
        self.assertIn("QUEUE_SELECT_TIMEOUT_MS = 8_000L", service)
        self.assertIn("main.postDelayed(deadline, QUEUE_SELECT_TIMEOUT_MS)", service)
        self.assertIn("pendingQueueDeadlines.remove(receipt)?.let { main.removeCallbacks(it) }", service)
        command_start = service.index("if (customCommand.customAction == ACTION_STEP_QUEUE)")
        command_end = service.index("val handled = when (customCommand.customAction)", command_start)
        self.assertIn("return stepQueue(", service[command_start:command_end])
        target = queue_target(service)
        self.assertIn("MediaOfflineDownloads.reuseModeForState", target)
        self.assertIn("completeQueueResult(receipt, SessionError.ERROR_BAD_VALUE)", target)
        success = target.index("completeQueueResult(receipt, SessionResult.RESULT_SUCCESS)")
        self.assertLess(target.index("owner.select("), success)

    def test_destroyed_service_cannot_publish_stale_queue(self):
        service = native("MediaPlaybackService")
        self.assertIn("destroyed = true", service)
        self.assertIn("if (destroyed || ticket != queueSelectionGeneration", service)
        self.assertIn("if (destroyed || !::owner.isInitialized) return", service)
        self.assertIn("invalidatePendingQueueCommands()", service)

    def test_inactive_mini_uses_idle_poll_and_drops_stale_status(self):
        mini = read("lib/src/widgets/media_mini_player.dart")
        self.assertIn("idlePollInterval = const Duration(seconds: 5)", mini)
        self.assertIn("_failedReads >= 3", mini)
        self.assertIn("if (!_foreground) _timer?.cancel()", mini)
        self.assertIn("active ? widget.pollInterval : widget.idlePollInterval", mini)
        self.assertIn("state.wantsPlay ? Icons.pause : Icons.play_arrow", mini)
        self.assertIn("status + ' · ' + details", mini)

    def test_audio_mini_is_not_mistaken_for_video(self):
        service = native("MediaPlaybackService")
        bridge = read("lib/src/media/media_session_bridge.dart")
        mini = read("lib/src/widgets/media_mini_player.dart")
        self.assertIn('"isAudio" to item.isAudio()', service)
        self.assertIn("isAudio: boolean('isAudio')", bridge)
        self.assertIn("if (state == null || !state.isAudio)", mini)

    def test_activity_leaves_audio_to_service_but_pauses_background_video(self):
        activity = native("MediaPlayerActivity")
        start = activity.index("override fun onStop()")
        end = activity.index("@Deprecated", start)
        block = activity[start:end]
        self.assertIn("current?.isAudio()!=true", block)
        self.assertIn("owner.pause()", block)
        self.assertNotIn("owner.setVisible", block)
        self.assertNotIn("owner.setPip", block)
        self.assertIn("panel.videoView.player = owner.player", activity)
        self.assertIn("EXTRA_RESUME_SESSION", activity)

    def test_flutter_queue_commands_wait_for_session_receipt(self):
        service = native("MediaPlaybackService")
        host = native("MediaWorkspaceBridge")
        self.assertIn("fun stepQueue(direction: Int, automatic: Boolean = false): ListenableFuture<SessionResult>", service)
        self.assertIn("operation: (PlaybackSessionClient) -> ListenableFuture<SessionResult>?", host)
        self.assertIn("sessionResult.resultCode == SessionResult.RESULT_SUCCESS", host)
        self.assertIn('"MEDIA_COMMAND_REJECTED"', host)

    def test_flutter_bridge_is_bounded_and_root_mini_is_not_overlay(self):
        bridge = read("lib/src/media/media_session_bridge.dart")
        mini = read("lib/src/widgets/media_mini_player.dart")
        main = read("lib/main.dart")
        self.assertIn("getMediaSessionSnapshot", bridge)
        self.assertNotIn("'url'", bridge)
        self.assertNotIn("'referer'", bridge)
        self.assertIn("Column(", main)
        self.assertIn("FullWorkspacePages.miniPlayer()", main)
        self.assertIn("const MediaMiniPlayer()", read("lib/src/workspace/full_workspace_pages.dart"))
        self.assertNotIn("OverlayEntry", mini)
        self.assertNotIn("Stack(", mini)

    def test_host_patch_adds_private_session_service_and_permission_idempotently(self):
        patch = load_patch_module()
        raw = """<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
    <application>
        <activity android:name=".MediaPlayerActivity" android:exported="false" />
    </application>
</manifest>"""
        first = patch.rewrite(raw)
        second = patch.rewrite(first)
        self.assertEqual(first, second)
        root = ET.fromstring(first)
        ns = "{http://schemas.android.com/apk/res/android}"
        permissions = [p.get(ns + "name") for p in root.findall("uses-permission")]
        self.assertIn("android.permission.FOREGROUND_SERVICE", permissions)
        self.assertIn("android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK", permissions)
        self.assertIn("android.permission.WAKE_LOCK", permissions)
        self.assertEqual(permissions.count("android.permission.WAKE_LOCK"), 1)
        app = root.find("application")
        self.assertIsNotNone(app)
        services = [
            s for s in app.findall("service")
            if s.get(ns + "name") == ".MediaPlaybackService"
        ]
        self.assertEqual(len(services), 1)
        service = services[0]
        self.assertEqual(service.get(ns + "exported"), "false")
        self.assertEqual(service.get(ns + "foregroundServiceType"), "mediaPlayback")
        actions = [
            a.get(ns + "name")
            for filt in service.findall("intent-filter")
            for a in filt.findall("action")
        ]
        self.assertEqual(actions, ["androidx.media3.session.MediaSessionService"])

    def test_host_patch_rejects_exported_media_service(self):
        patch = load_patch_module()
        raw = """<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application>
        <activity android:name=".MediaPlayerActivity" android:exported="false" />
        <service
            android:name=".MediaPlaybackService"
            android:exported="true"
            android:foregroundServiceType="mediaPlayback">
            <intent-filter>
                <action android:name="androidx.media3.session.MediaSessionService" />
            </intent-filter>
        </service>
    </application>
</manifest>"""
        with self.assertRaisesRegex(ValueError, "private"):
            patch.rewrite(raw)


if __name__ == "__main__":
    unittest.main()
