package app.xtrmeplayer.data

/** One line about the stream being played: resolution, frame rate, codecs, bitrate, audio layout, dropped frames. */
object StreamInfo {
    fun describe(
        width: Int, height: Int, frameRate: Float, videoMime: String?, videoBitrate: Int,
        audioMime: String?, audioChannels: Int, dropped: Int,
    ): String {
        val video = buildList {
            if (width > 0 && height > 0) add("${width}×$height (${label(height)})")
            if (frameRate > 0) add(if (frameRate % 1f == 0f) "${frameRate.toInt()} fps" else "%.2f fps".format(frameRate))
            videoCodec(videoMime)?.let(::add)
            if (videoBitrate > 0) add("%.1f Mbps".format(videoBitrate / 1_000_000.0))
        }
        val audio = listOfNotNull(audioCodec(audioMime), channels(audioChannels)).joinToString(" ")
        return buildList {
            if (video.isNotEmpty()) add(video.joinToString("  ·  "))
            if (audio.isNotEmpty()) add(audio)
            if (dropped > 0) add("$dropped dropped frames")
        }.joinToString("   |   ").ifEmpty { "Stream details not available yet" }
    }

    fun label(height: Int) = when {
        height >= 2160 -> "4K"
        height >= 1080 -> "1080p"
        height >= 720 -> "720p"
        height >= 576 -> "576p"
        else -> "${height}p"
    }

    fun videoCodec(mime: String?): String? = when (mime) {
        null -> null
        "video/avc" -> "H.264"
        "video/hevc" -> "HEVC"
        "video/av01" -> "AV1"
        "video/x-vnd.on2.vp9" -> "VP9"
        "video/mpeg2" -> "MPEG-2"
        "video/mp4v-es" -> "MPEG-4"
        else -> mime.substringAfter('/')
    }

    fun audioCodec(mime: String?): String? = when (mime) {
        null -> null
        "audio/mp4a-latm" -> "AAC"
        "audio/ac3" -> "AC-3"
        "audio/eac3" -> "E-AC-3"
        "audio/mpeg" -> "MP3"
        "audio/mpeg-L2" -> "MP2"
        "audio/opus" -> "Opus"
        "audio/vnd.dts", "audio/vnd.dts.hd" -> "DTS"
        else -> mime.substringAfter('/')
    }

    fun channels(count: Int): String? = when {
        count <= 0 -> null
        count == 1 -> "mono"
        count == 2 -> "stereo"
        count == 6 -> "5.1"
        count == 8 -> "7.1"
        else -> "$count ch"
    }
}
