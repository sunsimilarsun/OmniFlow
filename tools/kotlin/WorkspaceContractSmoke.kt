package dev.omniflow.omniflow

fun main() {
    val scenarios = WorkspaceContractChecks.runAll()
    scenarios.forEach { println("PASS: $it") }
    println("${scenarios.size} pure Kotlin scenarios passed. Not Android/Flutter/device tests.")
}
