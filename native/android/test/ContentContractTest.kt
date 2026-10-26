package dev.omniflow.omniflow.content

import org.junit.Test

class ContentContractTest {
    @Test fun domainAndTokenizerContracts() = ContentContractChecks.runAll()
}
