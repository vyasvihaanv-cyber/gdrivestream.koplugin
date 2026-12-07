package com.gdrivestream.audio.data

object PlaylistOrder {
    fun <T> move(list: List<T>, fromIndex: Int, toIndex: Int): List<T> {
        if (list.isEmpty()) return list
        val from = fromIndex.coerceIn(0, list.size - 1)
        val to = toIndex.coerceIn(0, list.size - 1)
        if (from == to) return list.toList()
        val mutable = list.toMutableList()
        val item = mutable.removeAt(from)
        mutable.add(to, item)
        return mutable
    }

    fun calculateNewCurrentIndex(currentIndex: Int, fromIndex: Int, toIndex: Int, size: Int): Int {
        if (size <= 0 || currentIndex < 0 || currentIndex >= size) return currentIndex
        val from = fromIndex.coerceIn(0, size - 1)
        val to = toIndex.coerceIn(0, size - 1)
        if (from == to) return currentIndex

        return when {
            currentIndex == from -> to
            from < currentIndex && currentIndex <= to -> currentIndex - 1
            to <= currentIndex && currentIndex < from -> currentIndex + 1
            else -> currentIndex
        }
    }
}
