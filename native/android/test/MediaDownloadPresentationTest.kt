package dev.omniflow.omniflow

import androidx.media3.exoplayer.offline.Download
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.*
import org.junit.Test

@OptIn(UnstableApi::class)
class MediaDownloadPresentationTest {
    @Test fun progressIsNotInventedWhenStreamLengthUnknown() {
        assertNull(MediaDownloadPresentation.percentLabel(-1f))
        assertNull(MediaDownloadPresentation.percentLabel(Float.NaN))
        assertNull(MediaDownloadPresentation.percentLabel(Float.POSITIVE_INFINITY))
        assertNull(MediaDownloadPresentation.percentLabel(125f))
        assertEquals("0.0%", MediaDownloadPresentation.percentLabel(0f))
        assertEquals("58.4%", MediaDownloadPresentation.percentLabel(58.44f))
    }

    @Test fun savedBytesAndSpeedHaveRealUnits() {
        assertEquals("0 B", MediaDownloadPresentation.humanBytes(0))
        assertEquals("1023 B", MediaDownloadPresentation.humanBytes(1023))
        assertEquals("1 KiB", MediaDownloadPresentation.humanBytes(1024))
        assertEquals("1.5 MiB", MediaDownloadPresentation.humanBytes(1572864))
        assertEquals("1.00 GiB", MediaDownloadPresentation.humanBytes(1073741824))
        assertNull(MediaDownloadPresentation.speedLabel(0))
        assertEquals("1 KiB/s", MediaDownloadPresentation.speedLabel(1024))
    }

    @Test fun playbackPauseAndDownloadPauseRemainDifferentStates() {
        assertEquals("正在下载", MediaDownloadPresentation.stateLabel(Download.STATE_DOWNLOADING))
        assertEquals("下载已暂停", MediaDownloadPresentation.stateLabel(Download.STATE_STOPPED))
        assertEquals("保存完成", MediaDownloadPresentation.stateLabel(Download.STATE_COMPLETED))
        assertEquals("下载失败", MediaDownloadPresentation.stateLabel(Download.STATE_FAILED))
    }
}
