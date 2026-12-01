package app.xtrmeplayer.data

import org.junit.Assert.assertEquals
import org.junit.Test

class StreamInfoTest {
    @Test fun fullDescription() {
        assertEquals(
            "1920×1080 (1080p)  ·  25 fps  ·  H.264  ·  4.5 Mbps   |   AAC stereo",
            StreamInfo.describe(1920, 1080, 25f, "video/avc", 4_500_000, "audio/mp4a-latm", 2, 0),
        )
    }

    @Test fun missingPartsAreLeftOut() {
        assertEquals(
            "1280×720 (720p)  ·  HEVC   |   AC-3 5.1   |   12 dropped frames",
            StreamInfo.describe(1280, 720, -1f, "video/hevc", -1, "audio/ac3", 6, 12),
        )
        assertEquals("Stream details not available yet", StreamInfo.describe(0, 0, -1f, null, -1, null, -1, 0))
    }

    @Test fun fractionalFrameRate() {
        assertEquals("1920×1080 (1080p)  ·  29.97 fps", StreamInfo.describe(1920, 1080, 29.97f, null, -1, null, -1, 0))
    }
}
