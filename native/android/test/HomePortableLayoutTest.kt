package dev.omniflow.omniflow

import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class HomePortableLayoutTest {
    @Test fun portableLayoutPolicyAndLegacyPreflight() {
        check(HomePortableLayoutChecks.runAll() >= 22)
    }
}
