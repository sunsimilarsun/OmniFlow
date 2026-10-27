package dev.omniflow.omniflow

/** Execute actual pure policies, without mocking the Android platform. */
internal object PlaybackUiContractChecks {
    fun run(): Int {
        var n = 0
        fun case(name: String, block: () -> Boolean) { check(block()) { name }; n++ }
        case("normal entry") { PlayerModeState().mode == PlayerDisplayMode.NORMAL }
        case("process restore cannot claim PiP") { PlayerModeState(PlayerDisplayMode.PIP).mode == PlayerDisplayMode.NORMAL }
        case("pending PiP restore") { PlayerModeState(PlayerDisplayMode.PIP_REQUESTED).mode == PlayerDisplayMode.NORMAL }
        case("restored full mode") { PlayerModeState(PlayerDisplayMode.LANDSCAPE).mode == PlayerDisplayMode.LANDSCAPE }
        case("horizontal full") { PlayerModeState().apply { fullScreen(false) }.mode == PlayerDisplayMode.LANDSCAPE }
        case("vertical full") { PlayerModeState().apply { fullScreen(true) }.mode == PlayerDisplayMode.PORTRAIT }
        case("full back consumed") { val s=PlayerModeState(PlayerDisplayMode.LANDSCAPE);s.back()&&s.mode==PlayerDisplayMode.NORMAL }
        case("normal back delegated") { !PlayerModeState().back() }
        case("PiP request not success") { val s=PlayerModeState();s.requestPip()&&s.mode==PlayerDisplayMode.PIP_REQUESTED }
        case("duplicate PiP request rejected") { val s=PlayerModeState();s.requestPip();!s.requestPip() }
        case("PiP rejection restores full mode") { val s=PlayerModeState(PlayerDisplayMode.PORTRAIT);s.requestPip();s.pipRejected();s.mode==PlayerDisplayMode.PORTRAIT }
        case("PiP actual callback") { val s=PlayerModeState();s.requestPip();s.pipConfirmed();s.mode==PlayerDisplayMode.PIP }
        case("PiP exit restores earlier layout") { val s=PlayerModeState(PlayerDisplayMode.LANDSCAPE);s.requestPip();s.pipConfirmed();s.pipExited();s.mode==PlayerDisplayMode.LANDSCAPE }
        case("full switch ignored while PiP") { val s=PlayerModeState();s.pipConfirmed();s.fullScreen(true);s.mode==PlayerDisplayMode.PIP }
        case("pending full switch ignored") { val s=PlayerModeState();s.requestPip();s.fullScreen(false);s.mode==PlayerDisplayMode.PIP_REQUESTED }
        case("rejection cannot exit actual PiP") { val s=PlayerModeState();s.pipConfirmed();s.pipRejected();s.mode==PlayerDisplayMode.PIP }
        case("offscreen initially paused") { !PlaybackLifecycle().mayPlay }
        case("foreground respects play intent") { PlaybackLifecycle().apply { visible=true }.mayPlay }
        case("manual pause retained") { !PlaybackLifecycle(false).apply { visible=true }.mayPlay }
        case("PiP allowed without ordinary visibility") { PlaybackLifecycle().apply { inPip=true }.mayPlay }
        case("PiP preserves manual pause") { !PlaybackLifecycle(false).apply { inPip=true }.mayPlay }
        case("ordinary background pauses") { val s=PlaybackLifecycle();s.visible=true;s.visible=false;!s.mayPlay&&s.wantsPlay }
        case("closed session cannot play") { !PlaybackLifecycle().apply { visible=true;inPip=true;closed=true }.mayPlay }
        case("new preparation invalidates old") { val g=PlaybackGeneration();val old=g.next();g.next();!g.accepts(old) }
        case("latest accepted") { val g=PlaybackGeneration();g.accepts(g.next()) }
        case("destroy invalidates callbacks") { val g=PlaybackGeneration();val t=g.next();g.close();!g.accepts(t) }
        case("closed generation rejects next") { val g=PlaybackGeneration();g.close();runCatching{g.next()}.isFailure }
        case("unknown duration disables seek") { !PlaybackMath.canSeek(-9223372036854775807L,true) }
        case("live nonseekable disabled") { !PlaybackMath.canSeek(100000,false) }
        case("zero duration disabled") { PlaybackMath.seek(0,10000,0,true)==null }
        case("forward clamp") { PlaybackMath.seek(95000,10000,100000,true)==100000L }
        case("back clamp") { PlaybackMath.seek(5000,-10000,100000,true)==0L }
        case("position normalizes") { PlaybackMath.seek(-10,10000,100000,true)==10000L }
        case("forward overflow safe") { PlaybackMath.seek(Long.MAX_VALUE-20,Long.MAX_VALUE,Long.MAX_VALUE,true)==Long.MAX_VALUE }
        case("back minimum long safe") { PlaybackMath.seek(30,Long.MIN_VALUE,Long.MAX_VALUE,true)==0L }
        case("slider half") { PlaybackMath.fromSlider(500,100000)==50000L }
        case("slider below range") { PlaybackMath.fromSlider(-1,100000)==0L }
        case("slider above range") { PlaybackMath.fromSlider(1001,100000)==100000L }
        case("unknown slider") { PlaybackMath.fromSlider(1000,-1)==null }
        case("position-to-slider clamps") { PlaybackMath.toSlider(150000,100000)==1000 }
        case("speed NaN rejected") { PlaybackMath.speed(Float.NaN)==1f }
        case("speed infinite rejected") { PlaybackMath.speed(Float.POSITIVE_INFINITY)==1f }
        case("speed unsupported rejected") { PlaybackMath.speed(0f)==1f }
        case("speed accepted") { PlaybackMath.speed(1.25f)==1.25f }
        case("unknown clock") { PlaybackMath.time(-1)=="--:--" }
        case("hours clock") { PlaybackMath.time(3661000)=="1:01:01" }
        case("zero clock") { PlaybackMath.time(0)=="00:00" }
        case("exact resource retains position") { PlaybackMath.switchPosition("https://a/v?x=1","https://a/v?x=1",20)==20L }
        case("new signed URL is not same resource") { PlaybackMath.switchPosition("https://a/v?x=1","https://a/v?x=2",20)==0L }
        case("different format no implicit position") { PlaybackMath.switchPosition("https://a/v.m3u8","https://a/v.mp4",20)==0L }
        // MEDIA-A3/B10: actual pure Kotlin policy, not a static source assertion.
        fun matchedSeek(
            session: String? = "session-a",
            ref: String? = "ref-a",
            epoch: Long = 3L,
            position: Long = 2_000L,
            duration: Long = 10_000L,
            seekable: Boolean = true,
            preparing: Boolean = false,
            activeRef: String? = "ref-a",
        ) = MediaSeekPolicy.targetPosition(
            session, ref, epoch, "session-a", activeRef, 3L,
            position, duration, seekable, preparing,
        )
        case("matched timepoint seek") { matchedSeek() == 2_000L }
        case("timepoint clamps to known duration") { matchedSeek(position = Long.MAX_VALUE) == 10_000L }
        case("different session rejects seek") { matchedSeek(session = "session-b") == null }
        case("missing session rejects seek") { matchedSeek(session = null) == null }
        case("different media ref rejects seek") { matchedSeek(ref = "ref-b") == null }
        case("missing live media rejects seek") { matchedSeek(activeRef = null) == null }
        case("stale epoch rejects seek") { matchedSeek(epoch = 2L) == null }
        case("zero epoch rejects seek") { matchedSeek(epoch = 0L) == null }
        case("preparation rejects seek") { matchedSeek(preparing = true) == null }
        case("nonseekable media rejects seek") { matchedSeek(seekable = false) == null }
        case("unknown duration rejects seek") { matchedSeek(duration = -1L) == null }
        case("negative target rejects seek") { matchedSeek(position = -1L) == null }
        return n
    }
}
