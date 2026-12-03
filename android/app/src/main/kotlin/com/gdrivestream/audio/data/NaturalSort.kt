package com.gdrivestream.audio.data

import java.util.Locale

object NaturalSort {
    private val CHUNK_REGEX = Regex("\\d+|\\D+")

    fun compare(a: String?, b: String?): Int {
        val pa = CHUNK_REGEX.findAll((a ?: "").lowercase(Locale.US)).map { it.value }.toList()
        val pb = CHUNK_REGEX.findAll((b ?: "").lowercase(Locale.US)).map { it.value }.toList()
        val count = minOf(pa.size, pb.size)
        for (i in 0 until count) {
            val ca = pa[i]
            val cb = pb[i]
            if (ca != cb) {
                val na = ca.toBigIntegerOrNull()
                val nb = cb.toBigIntegerOrNull()
                if (na != null && nb != null) {
                    val d = na.compareTo(nb)
                    if (d != 0) return d
                }
                val s = ca.compareTo(cb)
                if (s != 0) return s
            }
        }
        return pa.size.compareTo(pb.size)
    }

    fun safeFileId(id: String?): String =
        (id?.takeIf { it.isNotBlank() } ?: "unknown").replace(Regex("[^A-Za-z0-9_-]"), "_")

    fun smartRewindSeconds(pausedSeconds: Long, enabled: Boolean): Long {
        if (!enabled || pausedSeconds < 30L) return 0L
        return when {
            pausedSeconds < 300L -> 5L
            pausedSeconds < 3600L -> 10L
            else -> 20L
        }
    }

    fun formatClock(seconds: Long): String {
        val s = seconds.coerceAtLeast(0L)
        val h = s / 3600L
        val m = (s % 3600L) / 60L
        val rem = s % 60L
        return if (h > 0L) "%d:%02d:%02d".format(Locale.US, h, m, rem)
        else "%d:%02d".format(Locale.US, m, rem)
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        if (bytes < 1048576L) return "${bytes / 1024L} KB"
        if (bytes < 1073741824L) return "%.1f MB".format(Locale.US, bytes / 1048576.0)
        return "%.2f GB".format(Locale.US, bytes / 1073741824.0)
    }
}
