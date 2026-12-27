package com.santiovox.quilproduction

import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.TileSize
import org.junit.Assert.assertEquals
import org.junit.Test

class GridTest {
    @Test
    fun tileSizeCyclesThroughAllSizes() {
        assertEquals(TileSize.WIDE, TileSize.SMALL.next())
        assertEquals(TileSize.LARGE, TileSize.WIDE.next())
        assertEquals(TileSize.SMALL, TileSize.LARGE.next())
    }

    @Test
    fun unknownStoredValueFallsBackToSmall() {
        assertEquals(TileSize.SMALL, TileSize.fromInt(99))
        assertEquals(TileSize.SMALL, TileSize.fromInt(-1))
        assertEquals(TileSize.LARGE, TileSize.fromInt(2))
    }

    @Test
    fun spansFitTwoColumnPhones() {
        assertEquals(listOf(1, 2, 2), TileSize.entries.map { it.span })
    }

    @Test
    fun entityExposesTileFromStoredInt() {
        val a = AppEntity("a", "m", "n", "1", "", false, false, emptySet(), emptySet(), "s", 1, true, 0, 0, null, tileSize = 2)
        assertEquals(TileSize.LARGE, a.tile)
    }
}
