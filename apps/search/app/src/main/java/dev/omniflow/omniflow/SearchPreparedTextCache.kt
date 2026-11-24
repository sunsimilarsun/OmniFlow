package dev.omniflow.omniflow

/** Bounded, process-only memo of pure text preparation. Never owns a route or access decision.
 * Work runs outside the lock so a slow transliterator cannot block unrelated cache hits.
 * Oversized input is evaluated normally, but is not retained. Null is a valid cached result. */
internal class SearchPreparedTextCache<K, V>(private val capacity: Int,
                                             private val maxRetainedChars: Int = 256 * 1024) {
    private data class Value<V>(val value: V, val inputChars: Int)
    private val values = LinkedHashMap<K, Value<V>>(16, .75f, true)
    private var generation = 0L
    private var retainedChars = 0

    init { require(capacity in 1..2048 && maxRetainedChars > 0) }

    fun get(key: K, inputChars: Int, prepare: () -> V): V {
        if (inputChars !in 0..minOf(2048, maxRetainedChars)) return prepare()
        val epoch = synchronized(this) {
            values[key]?.let { return it.value }
            generation
        }
        val prepared = prepare()
        return synchronized(this) {
            if (generation == epoch) {
                values[key]?.let { return it.value }
                values[key] = Value(prepared, inputChars)
                retainedChars += inputChars
                while (values.size > capacity || retainedChars > maxRetainedChars) {
                    retainedChars -= requireNotNull(values.remove(values.keys.first())).inputChars
                }
            }
            prepared
        }
    }

    fun clear() = synchronized(this) { generation++; values.clear(); retainedChars = 0 }
}
