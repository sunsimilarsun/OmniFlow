package dev.omniflow.omniflow

/** Per-query scratch values seeded from the public launcher snapshot, including null readings. */
internal class SearchTranscriptionMemo(private val transcribe: (String) -> String?) {
    private val values = HashMap<String, String?>()
    fun seed(label: String, reading: String?) { values[label] = reading }
    fun read(value: String): String? {
        if (!values.containsKey(value)) values[value] = transcribe(value)
        return values[value]
    }
}
