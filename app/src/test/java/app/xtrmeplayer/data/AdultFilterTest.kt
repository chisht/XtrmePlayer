package app.xtrmeplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdultFilterTest {
    @Test fun groupNamesFollowTheAddonRules() {
        listOf("XXX Channels", "FOR ADULTS 18+", "Adults only", "Erotica HD", "Porn TV", "Sexy Time", "+18 Movies", "Playboy")
            .forEach { assertTrue(it, AdultFilter.isAdultGroup(it)) }
        listOf("Adult Swim", "adult  swim", "Essex News", "Sussex Radio", "Adulthood Documentary", "Kids", "UK | Sports")
            .forEach { assertFalse(it, AdultFilter.isAdultGroup(it)) }
    }

    @Test fun itemNamesOnlyUseUnambiguousMarkers() {
        listOf("Hot XXX", "Some Porn Show", "Movie 18+", "Hentai Hour").forEach { assertTrue(it, AdultFilter.isAdultName(it)) }
        listOf("Sexy Beast (2000)", "Adult Swim Block", "Beach Movie").forEach { assertFalse(it, AdultFilter.isAdultName(it)) }
    }

    @Test fun flagsChannelsByFlagCategoryExtraCategoryAndName() {
        val categories = AdultFilter.categories(listOf(
            Category("1", "News", 0), Category("2", "Night", 1, adult = true), Category("3", "Adult Swim", 2),
        ))
        assertEquals(listOf(false, true, false), categories.map { it.adult })
        val channels = AdultFilter.channels(listOf(
            Channel("a", 1, "Plain", "", "", "1", 0),
            Channel("b", 2, "In group", "", "", "2", 1),
            Channel("c", 3, "Second group", "", "", "1", 2, categoryIds = listOf("1", "2")),
            Channel("d", 4, "Flagged", "", "", "1", 3, adult = true),
            Channel("e", 5, "Cartoons", "", "", "3", 4),
            Channel("f", 6, "Hot XXX", "", "", "1", 5),
        ), categories)
        assertEquals(listOf(false, true, true, true, false, true), channels.map { it.adult })
    }

    @Test fun guideNamesIgnoreCountryPrefixAndQualityTags() {
        assertEquals("bbcone", epgName("UK | BBC One HD"))
        assertEquals("bbcone", epgName("BBC One"))
        assertEquals("skysports1", epgName("SKY SPORTS 1 FHD"))
        assertEquals("cnn", epgName("US| CNN 4K"))
    }
}
