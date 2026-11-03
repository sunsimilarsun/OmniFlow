package dev.omniflow.omniflow

/** Shared by real JUnit and the SDK-independent Kotlin smoke runner. */
internal fun runSearchPerformanceChecks(): Int {
    var cases = 0
    fun case(test: () -> Unit) { test(); cases++ }
    case { check(SearchPerformancePolicy.queryDelayMs(null, 1000) == 0L) }
    case { check(SearchPerformancePolicy.queryDelayMs(1000, 1010) == 48L) }
    case { check(SearchPerformancePolicy.queryDelayMs(1000, 1179) == 48L) }
    case { check(SearchPerformancePolicy.queryDelayMs(1000, 1180) == 0L) }
    case { check(SearchPerformancePolicy.queryDelayMs(1000, 10000) == 0L) }
    case { check(SearchPerformancePolicy.queryDelayMs(1000, 900) == 0L) }
    case { check(SearchPerformancePolicy.queryDelayMs(1000, 1000) == 48L) }
    case {
        val frames = ArrayList<Runnable>()
        val out = ArrayList<Int>()
        var completed = 0
        val batcher = SearchFrameBatcher({ frames.add(it) }, { frames.remove(it) }, { 0L })
        batcher.submit((0 until 56).toList(), out::add) { completed++ }
        check(out == listOf(0, 1, 2, 3) && frames.size == 1 && completed == 0)
        while (frames.isNotEmpty()) frames.removeAt(0).run()
        check(out == (0 until 56).toList() && completed == 1)
    }
    case {
        val frames = ArrayList<Runnable>()
        val out = ArrayList<Int>()
        val batcher = SearchFrameBatcher({ frames.add(it) }, { frames.remove(it) }, { 0L })
        var completed = false
        batcher.submit((0..8).toList(), out::add) { completed = true }
        val stale = frames.single()
        batcher.cancel()
        stale.run() // Already-delivered callback must also be harmless.
        check(out.size == 4 && frames.isEmpty() && !completed)
    }
    case {
        val frames = ArrayList<Runnable>()
        val out = ArrayList<Int>()
        val batcher = SearchFrameBatcher({ frames.add(it) }, { frames.remove(it) }, { 0L })
        batcher.submit((0..9).toList(), out::add)
        val stale = frames.single()
        batcher.submit(listOf(90, 91), out::add)
        stale.run()
        check(out == listOf(0, 1, 2, 3, 90, 91) && frames.isEmpty())
    }
    case {
        val frames = ArrayList<Runnable>()
        var binds = 0
        var completed = 0
        val batcher = SearchFrameBatcher({ frames.add(it) }, { frames.remove(it) }, { 0L })
        batcher.submit(emptyList<Int>(), { binds++ }) { completed++ }
        check(binds == 0 && completed == 1 && frames.isEmpty())
    }
    case {
        val frames = ArrayList<Runnable>()
        var ticks = 0L
        val out = ArrayList<Int>()
        val batcher = SearchFrameBatcher({ frames.add(it) }, { frames.remove(it) }, { ticks })
        batcher.submit((0..9).toList(), { out.add(it); ticks += 2_000_000L })
        check(out == listOf(0) && frames.size == 1)
        while (frames.isNotEmpty()) frames.removeAt(0).run()
        check(out == (0..9).toList())
    }
    case {
        val frames = ArrayList<Runnable>()
        val out = ArrayList<Int>()
        var completed = false
        lateinit var batcher: SearchFrameBatcher
        batcher = SearchFrameBatcher({ frames.add(it) }, { frames.remove(it) }, { 0L })
        batcher.submit(listOf(1, 2, 3), { out.add(it); batcher.cancel() }) { completed = true }
        check(out == listOf(1) && !completed && frames.isEmpty())
    }
    case {
        val frames = ArrayList<Runnable>()
        val out = ArrayList<Int>()
        val batcher = SearchFrameBatcher({ frames.add(it) }, { frames.remove(it) }, { 0L })
        batcher.submit(listOf(1), out::add) { batcher.submit(listOf(2), out::add) }
        check(out == listOf(1, 2) && frames.isEmpty())
    }
    case {
        val frames = ArrayList<Runnable>()
        val batcher = SearchFrameBatcher({ frames.add(it) }, { frames.remove(it) }, { 0L })
        repeat(100) { batcher.submit((0..100).toList(), {}) }
        check(frames.size == 1)
        batcher.cancel()
        check(frames.isEmpty())
    }
    return cases
}
