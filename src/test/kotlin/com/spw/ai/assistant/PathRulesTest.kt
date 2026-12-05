package com.spw.ai.assistant

import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PathRulesTest {
    @Test
    fun `track lookup keys preserve URI spelling and trailing separators`() {
        val cases = listOf(
            "" to "",
            "  " to "",
            " C:\\Music\\I.FLAC " to "c:/music/i.flac",
            "C:/Music/" to "c:/music/",
            "C:/" to "c:/",
            "/" to "/",
            "\\\\Server\\Share\\A.FLAC" to "//server/share/a.flac",
            " file:///C:/Music/A%20B+C.FLAC/ " to "file:///c:/music/a%20b+c.flac/",
            "C:/Music/../A.flac" to "c:/music/../a.flac"
        )
        cases.forEach { (raw, expected) ->
            assertEquals(expected, PathRules.normalizePathKey(raw), raw)
        }
    }

    @Test
    fun `display paths decode file URIs but preserve literal plus and malformed escapes`() {
        val cases = listOf(
            "" to "",
            "  " to "",
            " C:\\Music\\I.FLAC\\ " to "C:/Music/I.FLAC",
            "C:/" to "C:/",
            "C:////" to "C:/",
            "/" to "/",
            "\\\\Server\\Share\\" to "//Server/Share",
            "FILE:///C:/Music/A%20B+C.flac/" to "C:/Music/A B+C.flac",
            "file://C:/Music/%E6%AD%8C%2B1.flac" to "C:/Music/歌+1.flac",
            "file://server/share/a.flac" to "server/share/a.flac",
            "file:///C:/Music/A%ZZ%20B.flac" to "C:/Music/A%ZZ%20B.flac",
            "C:/Music/A%20B.flac" to "C:/Music/A%20B.flac",
            "C:/Music/../A.flac" to "C:/Music/../A.flac"
        )
        cases.forEach { (raw, expected) ->
            assertEquals(expected, PathRules.toDisplayFsPath(raw), raw)
        }
    }

    @Test
    fun `folder match keys and track lookup keys retain different equivalence rules`() {
        val uri = "file:///C:/Music/A%20B+C.FLAC/"
        val local = "c:\\music\\a b+c.flac"
        assertEquals("c:/music/a b+c.flac", PathRules.normalizeMatchKey(uri))
        assertEquals(PathRules.normalizeMatchKey(local), PathRules.normalizeMatchKey(uri))
        assertNotEquals(PathRules.normalizePathKey(local), PathRules.normalizePathKey(uri))
        assertNotEquals(PathRules.normalizePathKey("C:/Music"), PathRules.normalizePathKey("C:/Music/"))
        assertEquals(PathRules.normalizeMatchKey("C:/Music"), PathRules.normalizeMatchKey("C:/Music/"))
    }

    @Test
    fun `parent extraction keeps legacy roots and filename behavior`() {
        listOf(
            "" to "", "a.flac" to "", "C:/a.flac" to "C:", "C:/" to "C:",
            "C:\\Music\\a.flac" to "C:/Music", "file:///C:/A%20B/a.flac" to "C:/A B",
            "\\\\Server\\Share\\a.flac" to "//Server/Share"
        ).forEach { (raw, expected) -> assertEquals(expected, PathRules.parentDirOf(raw), raw) }
    }

    @Test
    fun `audio extension recognition needs no existing file`() {
        listOf("song.FLAC", "song.MP3", "song.m4a", "song.dsf", "song.OpUs").forEach {
            assertTrue(PathRules.isSupportedAudioFile(Path.of(it)), it)
        }
        listOf(".flac", "song", "song.", "song.cue", "song.flac.txt").forEach {
            assertFalse(PathRules.isSupportedAudioFile(Path.of(it)), it)
        }
    }
}
