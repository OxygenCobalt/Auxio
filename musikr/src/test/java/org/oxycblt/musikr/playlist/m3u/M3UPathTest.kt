/*
 * Copyright (c) 2023 Auxio Project
 * M3UPathTest.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
 
package org.oxycblt.musikr.playlist.m3u

import org.junit.Assert.assertEquals
import org.junit.Test

class M3UPathTest {
    @Test
    fun decodePathBytes_spaces() {
        assertEquals(
            "party/Mike Posner - Ibiza (SeeB Remix).mp3",
            decodePathBytes("party/Mike%20Posner%20-%20Ibiza%20%28SeeB%20Remix%29.mp3"),
        )
    }

    @Test
    fun decodePathBytes_hexLetterAfterEscape() {
        // The letters A-F right after an escape are part of the name, not the escape.
        assertEquals("Song Abba.mp3", decodePathBytes("Song%20Abba.mp3"))
        assertEquals("a Dad.mp3", decodePathBytes("a%20Dad.mp3"))
        assertEquals("1 2.mp3", decodePathBytes("1%202.mp3"))
    }

    @Test
    fun decodePathBytes_lowercaseHex() {
        assertEquals("a b/c", decodePathBytes("a%20b%2fc"))
    }

    @Test
    fun decodePathBytes_utf8() {
        assertEquals("Café.mp3", decodePathBytes("Caf%C3%A9.mp3"))
        assertEquals("日本.mp3", decodePathBytes("%E6%97%A5%E6%9C%AC.mp3"))
    }

    @Test
    fun decodePathBytes_leavesPlainAndBrokenEscapes() {
        assertEquals("music/100% juice.mp3", decodePathBytes("music/100% juice.mp3"))
        assertEquals("a%zzb", decodePathBytes("a%zzb"))
        assertEquals("a%2", decodePathBytes("a%2"))
    }
}
