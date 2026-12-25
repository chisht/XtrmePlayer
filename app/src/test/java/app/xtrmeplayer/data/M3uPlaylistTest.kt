package app.xtrmeplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class M3uPlaylistTest {
    private val text = """
        #EXTM3U url-tvg="http://guide.example/xmltv.xml,http://other"
        #EXTINF:-1 tvg-id="News1.uk" tvg-name="News One" tvg-logo="http://logo/n1.png" group-title="News" tvg-chno="7",News One HD
        http://stream.example/live/101.ts
        #EXTINF:-1 group-title="Movies",Beach Movie (2021)
        http://stream.example/vod/555.mkv
        #EXTINF:-1 tvg-name="Sport Two",
        #EXTGRP:Sports
        http://stream.example/live/107.m3u8?token=a,b
        #EXTINF:-1 group-title="News",Duplicate
        http://stream.example/live/101.ts
        # a comment
        #EXTINF:-1,No link follows
    """.trimIndent()

    @Test fun readsAttributesNamesGroupsAndTheGuideLink() {
        val list = M3uParser.parse(text.byteInputStream())
        assertEquals("http://guide.example/xmltv.xml", list.epgUrl)
        assertEquals(4, list.entries.size)
        val first = list.entries[0]
        assertEquals("News One HD", first.name)
        assertEquals("news1.uk", first.tvgId.lowercase())
        assertEquals("http://logo/n1.png", first.logo)
        assertEquals("News", first.group)
        assertEquals(7, first.number)
        assertEquals("Sports", list.entries[2].group) // from #EXTGRP
        assertEquals("Sport Two", list.entries[2].name) // from tvg-name when the title is empty
    }

    @Test fun splitsLiveChannelsFromMoviesAndKeepsEveryLink() {
        val built = M3uParser.catalogue(M3uParser.parse(text.byteInputStream()))
        assertEquals(listOf("News One HD", "Sport Two"), built.channels.map { it.name })
        assertEquals(listOf("Beach Movie (2021)"), built.movies.map { it.name })
        assertEquals("mkv", built.movies.single().extension)
        assertEquals(listOf("News", "Sports"), built.liveCategories.map { it.name })
        assertEquals(listOf("Movies"), built.vodCategories.map { it.name })
        assertEquals(3, built.urls.size) // the duplicate link is one entry
        assertTrue(built.urls.values.contains("http://stream.example/live/107.m3u8?token=a,b"))
        assertEquals("news1.uk", built.channels[0].epgId)
        assertEquals(built.liveCategories[0].id, built.channels[0].categoryId)
    }

    @Test fun aVideoFileIsAMovieEvenInAnOrdinaryGroup() {
        assertTrue(M3uParser.isMovie(M3uEntry("x", "http://h/a/b.mp4?x=1", "", "", "General", 0)))
        assertFalse(M3uParser.isMovie(M3uEntry("x", "http://h/live/1.ts", "", "", "General", 0)))
    }

    @Test fun aNameMayContainCommas() {
        val list = M3uParser.parse("""
            #EXTM3U
            #EXTINF:-1 group-title="News, Local",News, Weather and Sport
            http://stream.example/live/1.ts
        """.trimIndent().byteInputStream())
        assertEquals("News, Weather and Sport", list.entries.single().name)
        assertEquals("News, Local", list.entries.single().group)
    }
}
