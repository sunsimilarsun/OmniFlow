package dev.omniflow.omniflow

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith

/** Same real-cache byte-plane scenario as the JVM test; execute only on an authorized test device. */
@RunWith(AndroidJUnit4::class)
class MediaCacheDeviceTest {
    @Test fun actualMediaCacheRangeAndReuse() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val report = MediaCacheIntegrationScenario.run(instrumentation.targetContext)
        instrumentation.sendStatus(0, Bundle().apply {
            putString("stream", "MediaCache resourceBytes=" + report.resourceBytes +
                " servedBodyBytes=" + report.servedBodyBytes +
                " duplicateExtra=" + report.duplicateSaveAdditionalBytes +
                " offlineExtra=" + report.offlineAdditionalBytes +
                " seekBeforeComplete=" + report.seekRequestedBeforeDownloadComplete + "\n")
        })
    }
}
