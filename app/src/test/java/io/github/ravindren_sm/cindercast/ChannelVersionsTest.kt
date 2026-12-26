package io.github.ravindren_sm.cindercast

import io.github.ravindren_sm.cindercast.data.ChannelVersions
import io.github.ravindren_sm.cindercast.provider.LiveChannel
import org.junit.Assert.assertEquals
import org.junit.Test

class ChannelVersionsTest {
    private fun ch(id: String, name: String, number: String = id) = LiveChannel(id = id, number = number, name = name, cmd = null)

    @Test fun `finds the other qualities of a channel and keeps different channels apart`() {
        val hd = ch("3", "US| ESPN HD")
        val all = listOf(ch("1", "US| ESPN 4K", "9"), ch("2", "US| ESPN FHD 60FPS", "1"), hd, ch("4", "US| ESPN+ HD"), ch("5", "US| ESPN 2 HD"), ch("6", "UK| ESPN HD"))
        assertEquals(listOf("2", "3", "1"), ChannelVersions.of(hd, all).map { it.id })
    }

    @Test fun `a channel with no other versions is alone, and a name that is only a tag matches nothing`() {
        val news = ch("1", "News 12")
        assertEquals(listOf("1"), ChannelVersions.of(news, listOf(news, ch("2", "News 13 HD"))).map { it.id })
        val bare = ch("3", "4K")
        assertEquals(listOf("3"), ChannelVersions.of(bare, listOf(bare, ch("4", "HD"))).map { it.id })
    }

    @Test fun `RAW and BACKUP variants share the same channel key and are returned together`() {
        val hd = ch("1", "US| FOX HD", "10")
        val raw = ch("2", "US| FOX (RAW)", "11")
        val backup = ch("3", "US| FOX BACKUP", "12")
        val other = ch("4", "US| FOX 5 NY HD", "13")
        assertEquals(ChannelVersions.key(hd.name), ChannelVersions.key(raw.name))
        assertEquals(ChannelVersions.key(hd.name), ChannelVersions.key(backup.name))
        assertEquals(listOf("1", "2", "3"), ChannelVersions.of(hd, listOf(backup, other, hd, raw)).map { it.id })
    }
}
