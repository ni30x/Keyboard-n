package org.fossify.keyboard.helpers

data class EventRecord(
    val path: String,
    val delta: String,
    val resultingShadow: String,
    val sessionKey: String,
    val timestamp: Long = System.currentTimeMillis()
)

interface RecordingEngineTestSpy {
    fun onEvent(path: String, delta: String, resultingShadow: String, sessionKey: String)
    fun snapshot(): List<EventRecord>
    fun clear()
    fun onEventRecorded(path: String, textDelta: String, shadowText: String, sessionKey: String) {
        onEvent(path, textDelta, shadowText, sessionKey)
    }
}

class DefaultRecordingEngineTestSpy : RecordingEngineTestSpy {
    private val records = mutableListOf<EventRecord>()

    override fun onEvent(path: String, delta: String, resultingShadow: String, sessionKey: String) {
        synchronized(records) {
            records.add(EventRecord(path, delta, resultingShadow, sessionKey))
        }
    }

    override fun snapshot(): List<EventRecord> {
        synchronized(records) {
            return ArrayList(records)
        }
    }

    override fun clear() {
        synchronized(records) {
            records.clear()
        }
    }
}
