/*
 *     Copyright (C) 2026 Gramophone extras contributors
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package org.akanework.gramophone.extras.youtube

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reads real replies of YouTube's page API, cut down to the fields the parser looks at. */
class PageParserTest {

    private fun reply(name: String): JSONObject = JSONObject(
        requireNotNull(javaClass.classLoader?.getResourceAsStream("yt/$name.json")) { "no yt/$name.json" }
            .use { it.readBytes() }.toString(Charsets.UTF_8),
    )

    @Test fun `a search lists videos with length views and age`() {
        val page = PageParser.items(reply("search"))
        // The advert, the live stream and the repeated video are left out.
        assertEquals(listOf("A4TU2h_rDlM", "FJdxzaH-038", "m9fbOc9ic4A"), page.items.map { it.id })
        val first = page.items[0]
        assertEquals("Gates of Imagination", first.channel)
        assertTrue(first.verified)
        assertEquals(65 * 3600 + 14 * 60 + 28, first.durationSec)
        assertEquals(3_578_966L, first.views)
        assertEquals("2 years ago", first.age)
        assertEquals("https://www.youtube.com/watch?v=A4TU2h_rDlM", first.url)
        assertTrue(first.imageUrl.orEmpty().startsWith("https://"))
        assertTrue(page.more.orEmpty().startsWith("EsoDEhlz"))
    }

    @Test fun `a search for playlists says how many parts each has`() {
        val lists = PageParser.items(reply("playlists")).items
        assertEquals(listOf(78, 72, 56), lists.map { it.parts })
        assertTrue(lists.all { it.isPlaylist })
        assertEquals("Sherlock Holmes Stories Magpie Audio", lists[0].channel)
        assertEquals("Bookstream Audiobooks", lists[2].channel) // YouTube calls this one a podcast
        assertEquals("https://www.youtube.com/playlist?list=PLZrCyG_xOH1jC5siVt75wbGGvPRJleTRy", lists[0].url)
        assertNull(lists[0].views) // not said here, only on the playlist's own page
    }

    @Test fun `a playlist has its views and the views of every part`() {
        val list = requireNotNull(PageParser.playlist("PLZr", reply("playlist")))
        assertTrue(list.title.startsWith("Sherlock Holmes - The Complete Canon"))
        assertEquals("Sherlock Holmes Stories Magpie Audio", list.channel)
        assertEquals(5_948_680L, list.views)
        assertEquals(78, list.count)
        assertTrue(list.description.contains("Greg Wagland"))
        // The private video is not there to be listened to.
        assertEquals(listOf(1_200_000L, 824_000L, 728_000L, 768_000L), list.parts.items.map { it.views })
        assertEquals(50 * 60 + 43, list.parts.items[0].durationSec)
        assertEquals("9 years ago", list.parts.items[0].age)
        assertTrue(list.parts.more.orEmpty().startsWith("4qmFsgJb"))
        assertNull(PageParser.playlist("PLZr", JSONObject("""{"alerts": []}""")))
    }

    @Test fun `a video has likes comments and the date`() {
        val page = requireNotNull(PageParser.video("84VVFgGmeSA", reply("video")))
        assertEquals("Sherlock Holmes Stories | Read by Benedict Cumberbatch", page.title)
        assertEquals("Just Free Audiobooks", page.channel)
        assertEquals("UCRBrIKv6CiunVj-1qLE2OTg", page.channelId)
        assertEquals("48.7K subscribers", page.subscribers)
        assertEquals(3_044_146L, page.views)
        assertEquals(44_498L, page.likes) // the button says 44K
        assertEquals(812L, page.comments)
        assertEquals(1_670_284_800_000L, page.publishedAt)
        assertEquals("4 years ago", page.age)
        assertNotNull(page.commentsToken)
        assertNull(PageParser.video("x", JSONObject("""{"contents": {}}""")))
    }

    @Test fun `chapters come from the video or else from its description`() {
        val marked = requireNotNull(PageParser.video("ORZ9_q6f4bo", reply("video_computer_voice"))).chapters
        assertEquals(listOf("Introduction", "Chapter I", "Chapter II", "Chapter III", "Chapter IV", "Chapter V"), marked.map { it.title })
        assertEquals(listOf(0L, 11_000L, 1_315_000L), marked.take(3).map { it.startMs })
        assertEquals(marked[1].startMs, marked[0].endMs)

        val written = requireNotNull(PageParser.video("84VVFgGmeSA", reply("video"))).chapters
        assertEquals(4, written.size)
        assertEquals("Story 1 · An Inscrutable Masquerade", written[0].title)
        assertEquals(0L, written[0].startMs) // written as 0:10; nobody wants ten seconds without a chapter
        assertEquals("Story 4 · The 10.59 Assassin", written[3].title)
        assertEquals(((1 * 60 + 30) * 60 + 55) * 1000L, written[3].startMs)
    }

    @Test fun `a channel shows its newest videos with views`() {
        val channel = PageParser.channel(reply("channel"))
        assertEquals("Gates of Imagination", channel.title)
        assertTrue(channel.avatarUrl.orEmpty().startsWith("https://yt3.googleusercontent.com/"))
        assertEquals(listOf(31_000L, 18_000L, 58_000L), channel.videos.items.map { it.views })
        assertNull(channel.videos.items[0].channel) // its own page does not repeat the name
        assertEquals((7 * 60 + 24) * 60 + 5, channel.videos.items[2].durationSec)
    }

    @Test fun `comments keep their likes and answers to them are left out`() {
        val comments = PageParser.comments(reply("comments"))
        assertEquals(listOf("@listener0", "@listener1", "@listener2"), comments.map { it.author })
        assertEquals(listOf(1_200L, 245L, 0L), comments.map { it.likes })
        assertEquals("4 weeks ago", comments[1].age)
    }

    @Test fun `counts are read the way the buttons write them`() {
        assertEquals(44_000L, PageParser.count("44K"))
        assertEquals(1_234L, PageParser.count("1,234"))
        assertEquals(2_500_000L, PageParser.count("2.5M"))
        assertNull(PageParser.count("Like"))
        assertNull(PageParser.count(""))
    }

    @Test fun `an unknown reply is an empty page`() {
        val page = PageParser.items(JSONObject("""{"contents": {"somethingNew": {"videoId": "x"}}}"""))
        assertTrue(page.items.isEmpty())
        assertNull(page.more)
        assertFalse(PageParser.comments(JSONObject("{}")).any())
    }
}
