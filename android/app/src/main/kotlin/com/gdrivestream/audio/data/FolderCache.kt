package com.gdrivestream.audio.data

import com.gdrivestream.audio.model.DriveItem
import java.util.Locale

/**
 * Small in-memory LRU cache for folder listings.
 *
 * Entries are returned even when stale so the UI can show the previous listing
 * instantly and revalidate in the background ("stale-while-revalidate").
 * Nothing is ever written to disk.
 */
class FolderCache(
    private val maxEntries: Int = 16,
    private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    data class Entry(val items: List<DriveItem>, val fetchedAt: Long)

    // accessOrder = true makes the eldest entry the least recently used.
    private val entries = LinkedHashMap<String, Entry>(maxEntries, 0.75f, true)

    /** Stable key: provider, account, folder and normalised search query. */
    fun key(provider: String, account: String, folderId: String, query: String): String =
        listOf(provider, account, folderId.ifBlank { "root" }, query.trim().lowercase(Locale.US)).joinToString("|")

    @Synchronized
    fun get(key: String): Entry? = entries[key]

    fun isFresh(entry: Entry): Boolean = clock() - entry.fetchedAt < ttlMillis

    @Synchronized
    fun put(key: String, items: List<DriveItem>) {
        entries[key] = Entry(items, clock())
        while (entries.size > maxEntries) {
            val eldest = entries.keys.firstOrNull() ?: break
            entries.remove(eldest)
        }
    }

    @Synchronized
    fun invalidate(key: String? = null) {
        if (key == null) entries.clear() else entries.remove(key)
    }

    @Synchronized
    fun size(): Int = entries.size

    companion object {
        const val DEFAULT_TTL_MILLIS: Long = 5 * 60 * 1000L
    }
}
