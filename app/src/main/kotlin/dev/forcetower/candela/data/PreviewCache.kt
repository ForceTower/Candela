package dev.forcetower.candela.data

import dev.forcetower.candela.plex.PlexMetadata

/**
 * Items as a list showed them (title, artwork, year...), so the page that opens one can draw its
 * header while it slides in, instead of an empty page with a spinner, and fill in the rest when
 * the full item arrives.
 */
class PreviewCache(private val capacity: Int = 200) {
    private val items = object : LinkedHashMap<String, PlexMetadata>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PlexMetadata>?) = size > capacity
    }

    @Synchronized
    fun put(item: PlexMetadata) {
        if (item.title.isNotEmpty()) items[item.ratingKey] = item
    }

    @Synchronized
    operator fun get(ratingKey: String): PlexMetadata? = items[ratingKey]
}
