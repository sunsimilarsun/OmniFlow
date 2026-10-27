"""Structural safety guards. These supplement, not replace, Kotlin/Android tests."""
from pathlib import Path
import unittest
ROOT=Path(__file__).resolve().parents[1]
def read(path):return (ROOT/path).read_text(encoding='utf-8-sig')
def native(name):return read('native/android/'+name+'.kt')
class PlayerContractTests(unittest.TestCase):
    def test_single_player_owner(self):
        owner=native('PlaybackSessionOwner');activity=native('MediaPlayerActivity');service=native('MediaPlaybackService')
        self.assertEqual(owner.count('ExoPlayer.Builder('),1)
        self.assertNotIn('ExoPlayer.Builder(',activity);self.assertNotIn('ExoPlayer.Builder(',service)
        self.assertIn('panel.videoView.player = owner.player',activity)
        self.assertIn('PlaybackSessionOwner(applicationContext',service)
        self.assertIn('MediaSession.Builder(this, owner.player)',service)
    def test_async_prepare_generations(self):
        t=native('PlaybackSessionOwner')
        for s in ('worker.execute','main.post','generation.accepts(ticket)','generation.close()','player.release()'):self.assertIn(s,t)
    def test_strict_cache_failure_never_online_branch(self):
        t=native('PlaybackSessionOwner');start=t.index('else if (cacheOnly)');end=t.index('} else {',start)
        self.assertIn('return@post',t[start:end]);self.assertNotIn('DefaultHttpDataSource',t[start:end])
        self.assertIn('requestedStrict && task?.state!=Download.STATE_COMPLETED',native('MediaPlayerActivity'))
    def test_owner_never_controls_download(self):
        t=native('PlaybackSessionOwner')
        for s in ('MediaOfflineDownloads.enqueue(', 'MediaOfflineDownloads.pause(', 'MediaOfflineDownloads.remove(', 'MediaOfflineDownloads.resume('):self.assertNotIn(s,t)
    def test_activity_stop_preserves_audio_session_and_download(self):
        t=native('MediaPlayerActivity');t=t[t.index('override fun onStop()'):]
        self.assertIn('current?.isAudio()!=true',t);self.assertIn('owner.pause()',t)
        self.assertNotIn('owner.setVisible(false)',t);self.assertNotIn('owner.setPip(false)',t)
        for s in ('MediaOfflineDownloads.pause(', 'MediaOfflineDownloads.remove(', 'MediaOfflineDownloads.enqueue('):self.assertNotIn(s,t)
    def test_cache_identity_not_reimplemented(self):
        t=native('MediaPlayerActivity');self.assertIn('MediaOfflineDownloads.stableId(item.url)',t)
        self.assertNotIn('SimpleCache(',t);self.assertNotIn('DownloadManager(',t)
    def test_only_original_confirmed_save_path(self):
        t=native('MediaPlayerActivity')
        for s in ('确认保存','POST_NOTIFICATIONS','pendingSave=item.id','MediaOfflineDownloads.enqueue(this,item.url,item.kind,item.headers())'):self.assertIn(s,t)
    def test_actual_download_projection(self):
        t=native('DownloadTaskProjection')
        for s in ('m.currentDownloads.firstOrNull','index.getDownload(requested)','ticket != generation','removeListener(listener)','io.shutdownNow()'):self.assertIn(s,t)
        self.assertNotIn('bufferedPercentage',native('MediaPlayerActivity'))
    def test_token_bounded_private_playlist(self):
        t=native('MediaPlaylistStore')
        for s in ('MAX_ITEMS = 40','MAX_BYTES = 96 * 1024','MAX_FILES = 12','TTL_MS','context.cacheDir','AtomicFile','tokenPattern.matches'):self.assertIn(s,t)
    def test_five_controls_and_single_play_button(self):
        t=native('MediaPlayerPanel')
        self.assertEqual(t.count('private val play = image('),1);self.assertIn('useController = false',t)
        captions=['"全屏"','"列表"','"下载"','"竖屏全屏"','"画中画"'];pos=[t.index(c,t.index('val defs')) for c in captions]
        self.assertEqual(pos,sorted(pos))
    def test_pip_is_system_not_overlay(self):
        t=native('PlayerModeController')
        for s in ('Build.VERSION.SDK_INT >= 26','FEATURE_PICTURE_IN_PICTURE','enterPictureInPictureMode','FLAG_IMMUTABLE','PlayerPipActionReceiver'):self.assertIn(s,t)
        self.assertNotIn('SYSTEM_ALERT_WINDOW',t)
    def test_private_pip_nonce_checks(self):
        t=native('PlayerPipActionReceiver')
        for s in ('intent.action!=','intent.data?.toString()!=','WeakReference','toggleFromPip'):self.assertIn(s,t)
    def test_rotation_state_and_no_pause_override(self):
        t=native('MediaPlayerActivity')
        for s in ('lastNonConfigurationInstance','onRetainNonConfigurationInstance','STATE_WANTS','STATE_SPEED','STATE_ORIENTATION','onPictureInPictureModeChanged'):self.assertIn(s,t)
        self.assertNotIn('override fun onPause()',t)
    def test_no_sensitive_exception_message(self):
        for f in ('PlaybackSessionOwner','MediaPlaybackService','MediaPlayerActivity','DownloadTaskProjection'):
            self.assertNotIn('error.message',native(f));self.assertNotIn('printStackTrace',native(f))
if __name__=='__main__':unittest.main()
