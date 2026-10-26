package dev.omniflow.omniflow

import org.junit.Test

class HomeContractTest {
    @Test fun runPortableContract() { check(HomeContractChecks.runAll() > 0) }
}
