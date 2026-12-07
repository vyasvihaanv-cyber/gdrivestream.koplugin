package com.gdrivestream.audio.data

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistOrderTest {
    @Test
    fun testMoveForward() {
        val list = listOf("A", "B", "C", "D")
        val moved = PlaylistOrder.move(list, 0, 2)
        assertEquals(listOf("B", "C", "A", "D"), moved)
    }

    @Test
    fun testMoveBackward() {
        val list = listOf("A", "B", "C", "D")
        val moved = PlaylistOrder.move(list, 3, 1)
        assertEquals(listOf("A", "D", "B", "C"), moved)
    }

    @Test
    fun testCalculateNewCurrentIndex() {
        // Moving current item (index 0) to index 2 in list of size 4 ("A", "B", "C", "D") -> new current index is 2
        assertEquals(2, PlaylistOrder.calculateNewCurrentIndex(0, 0, 2, 4))
        // Moving item from index 0 to 2 when current is index 1 ("B") -> current shifts left to 0
        assertEquals(0, PlaylistOrder.calculateNewCurrentIndex(1, 0, 2, 4))
        // Moving item from index 3 to 1 when current is index 2 ("C") -> current shifts right to 3
        assertEquals(3, PlaylistOrder.calculateNewCurrentIndex(2, 3, 1, 4))
    }
}
