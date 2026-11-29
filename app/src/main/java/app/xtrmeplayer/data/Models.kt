package app.xtrmeplayer.data

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

data class Category(val id: String, val name: String, val position: Int)
data class Channel(
    val id: String,
    val number: Int,
    val name: String,
    val logo: String,
    val epgId: String,
    val categoryId: String,
    val position: Int,
    val archive: Boolean = false,
    val archiveDays: Int = 0,
    val favourite: Boolean = false,
)
data class MediaItem(
    val id: String,
    val name: String,
    val image: String,
    val categoryId: String,
    val extension: String = "mp4",
    val plot: String = "",
    val rating: String = "",
    val position: Int = 0,
)
data class Episode(
    val id: String,
    val seriesId: String,
    val season: Int,
    val number: Int,
    val title: String,
    val extension: String,
    val plot: String = "",
    val image: String = "",
)
data class Programme(
    val channelId: String,
    val start: Long,
    val stop: Long,
    val title: String,
    val description: String = "",
)
data class CatalogueCounts(val live: Int = 0, val movies: Int = 0, val series: Int = 0)

fun JsonElement?.text(): String = when (this) {
    is JsonPrimitive -> contentOrNull ?: ""
    else -> ""
}

fun JsonObject.value(vararg names: String): String {
    for (name in names) {
        val value = this[name].text()
        if (value.isNotEmpty()) return value
    }
    return ""
}
