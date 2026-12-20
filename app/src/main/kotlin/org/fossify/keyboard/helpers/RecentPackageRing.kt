package org.fossify.keyboard.helpers

import java.util.concurrent.ConcurrentLinkedDeque

/**
 * In-memory ring buffer holding recent package access history.
 * Holds last 5 (packageName, timestampMs) entries from onStartInput.
 * Never persisted; cleared on process death.
 */
class RecentPackageRing(private val capacity: Int = 5) {

    data class Entry(val packageName: String, val timestampMs: Long)

    private val ring = ConcurrentLinkedDeque<Entry>()

    fun recordPackage(packageName: String, timestampMs: Long = System.currentTimeMillis()) {
        if (packageName.isBlank() || packageName == "unknown") return
        ring.addFirst(Entry(packageName, timestampMs))
        while (ring.size > capacity) {
            ring.removeLast()
        }
    }

    /**
     * Returns the most recent package name that is not in [excludePackages]
     * and was recorded within [withinMs] from now.
     */
    fun mostRecent(
        excludePackages: Set<String>,
        withinMs: Long,
        now: Long = System.currentTimeMillis()
    ): String? {
        for (entry in ring) {
            if (entry.packageName !in excludePackages && (now - entry.timestampMs) <= withinMs) {
                return entry.packageName
            }
        }
        return null
    }

    fun clear() {
        ring.clear()
    }
}
