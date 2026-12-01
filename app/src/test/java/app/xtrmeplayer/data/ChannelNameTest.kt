package app.xtrmeplayer.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ChannelNameTest {
    @Test fun stripsCountryPrefixAndQuality() {
        assertEquals("Sky News", ChannelName.base("UK: Sky News HD"))
        assertEquals("SKY NEWS", ChannelName.base("|UK| SKY NEWS FHD"))
        assertEquals("Sky News", ChannelName.base("[UK] Sky News 4K"))
        assertEquals("Sky News", ChannelName.base("UK | Sky News (Backup)"))
        assertEquals("BBC One", ChannelName.base("BBC One HEVC"))
    }

    @Test fun keepsNamesThatAreOnlyTags() {
        assertEquals("HD", ChannelName.base("HD"))
        assertEquals("CNN", ChannelName.base("CNN"))
    }
}
