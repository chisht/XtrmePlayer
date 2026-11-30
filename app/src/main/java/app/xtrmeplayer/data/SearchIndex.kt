package app.xtrmeplayer.data

/**
 * Turns a guide channel key from a programme search hit back into the channels that show it: by the channel's own
 * guide id, and by display name for channels whose provider gave no usable id (the same rule the guide itself uses).
 */
class SearchIndex(private val db: PlayerDb, channels: List<Channel>) {
    private val byEpgId = channels.filter { it.epgId.isNotBlank() }.groupBy { it.epgId.lowercase() }
    private val byNameKey = channels.groupBy { epgName(it.name) }.filterKeys { it.isNotEmpty() }

    fun channelsFor(key: String): List<Channel> {
        val found = LinkedHashSet<Channel>()
        byEpgId[key.lowercase()]?.let(found::addAll)
        for (name in db.epgNamesFor(key)) byNameKey[name]?.let(found::addAll)
        return found.toList()
    }
}
