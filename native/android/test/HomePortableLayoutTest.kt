package dev.omniflow.omniflow

import org.junit.Test

class HomePortableLayoutTest {
    @Test fun portableLayoutPolicyAndLegacyPreflight() {
        check(HomePortableLayoutChecks.runAll() >= 22)
    }
}
