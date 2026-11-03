package dev.omniflow.omniflow

fun main() {
    val count = runSearchPerformanceChecks()
    check(count == 15)
    println("PASS: $count Search performance policy/batching cases (pure Kotlin, not Android instrumentation)")
}
