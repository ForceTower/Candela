package dev.forcetower.candela.ass

import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Reads the fonts attached to a Matroska file over HTTP, with range requests for only the parts
 * needed: the segment's SeekHead (or, without one, its top-level elements up to the first
 * cluster) to find the Attachments element, then that element. Media3 doesn't read attachments,
 * and ASS styles usually name fonts that only the file has.
 */
class MatroskaFonts(private val client: OkHttpClient, private val url: String, private val headers: Map<String, String>) {
    /** The file's fonts; empty for other containers, servers without range support, or errors. */
    fun load(maxBytes: Long = MAX_ATTACHMENTS_BYTES): List<AssFont> = runCatching {
        val ebml = header(0) ?: return emptyList()
        if (ebml.id != ID_EBML) return emptyList()
        val segment = header(ebml.end) ?: return emptyList()
        if (segment.id != ID_SEGMENT) return emptyList()
        val attachments = findAttachments(segment) ?: return emptyList()
        if (attachments.size <= 0 || attachments.size > maxBytes) return emptyList()
        parseAttachments(read(attachments.dataStart, attachments.size.toInt()))
    }.getOrDefault(emptyList())

    private fun findAttachments(segment: Element): Element? {
        var offset = segment.dataStart
        repeat(MAX_TOP_LEVEL_ELEMENTS) {
            val element = header(offset) ?: return null
            when (element.id) {
                ID_ATTACHMENTS -> return element
                ID_SEEK_HEAD -> seekPosition(element, ID_ATTACHMENTS)?.let { position ->
                    return header(segment.dataStart + position)?.takeIf { it.id == ID_ATTACHMENTS }
                }
                ID_CLUSTER -> return null
            }
            if (element.size < 0) return null
            offset = element.end
        }
        return null
    }

    /** The SeekPosition (relative to the segment's data) of [target] in a SeekHead. */
    private fun seekPosition(seekHead: Element, target: Long): Long? {
        if (seekHead.size <= 0 || seekHead.size > 1 shl 20) return null
        val data = read(seekHead.dataStart, seekHead.size.toInt())
        for (seek in children(data, 0, data.size)) {
            if (seek.id != ID_SEEK) continue
            var id: Long? = null
            var position: Long? = null
            for (entry in children(data, seek.dataStart.toInt(), seek.end.toInt())) {
                when (entry.id) {
                    ID_SEEK_ID -> id = unsigned(data, entry)
                    ID_SEEK_POSITION -> position = unsigned(data, entry)
                }
            }
            if (id == target && position != null) return position
        }
        return null
    }

    private fun parseAttachments(data: ByteArray): List<AssFont> = children(data, 0, data.size)
        .filter { it.id == ID_ATTACHED_FILE }
        .mapNotNull { file ->
            var name: String? = null
            var mime: String? = null
            var content: Element? = null
            for (field in children(data, file.dataStart.toInt(), file.end.toInt())) {
                when (field.id) {
                    ID_FILE_NAME -> name = String(data, field.dataStart.toInt(), field.size.toInt(), Charsets.UTF_8)
                    ID_FILE_MIME_TYPE -> mime = String(data, field.dataStart.toInt(), field.size.toInt(), Charsets.US_ASCII)
                    ID_FILE_DATA -> content = field
                }
            }
            val fileName = name ?: return@mapNotNull null
            val bytes = content ?: return@mapNotNull null
            if (!isFont(fileName, mime)) return@mapNotNull null
            AssFont(fileName, data.copyOfRange(bytes.dataStart.toInt(), bytes.end.toInt()))
        }

    /** Reads the element header at [offset] (ID and size). */
    private fun header(offset: Long): Element? {
        val bytes = read(offset, 12)
        val idLength = vintLength(bytes[0]) ?: return null
        if (idLength > 4) return null
        var id = 0L
        for (i in 0 until idLength) id = (id shl 8) or (bytes[i].toLong() and 0xFF)
        val sizeLength = vintLength(bytes[idLength]) ?: return null
        val size = vintValue(bytes, idLength, sizeLength)
        return Element(id, offset + idLength + sizeLength, size)
    }

    /** Child elements of [data] between [from] and [to] (already downloaded). */
    private fun children(data: ByteArray, from: Int, to: Int): List<Element> {
        val result = mutableListOf<Element>()
        var offset = from
        while (offset < to) {
            val idLength = vintLength(data[offset]) ?: break
            if (offset + idLength >= to) break
            var id = 0L
            for (i in 0 until idLength) id = (id shl 8) or (data[offset + i].toLong() and 0xFF)
            val sizeLength = vintLength(data[offset + idLength]) ?: break
            val size = vintValue(data, offset + idLength, sizeLength)
            val start = offset + idLength + sizeLength
            if (size < 0 || start + size > to) break
            result += Element(id, start.toLong(), size)
            offset = (start + size).toInt()
        }
        return result
    }

    private fun read(offset: Long, length: Int): ByteArray {
        val request = Request.Builder().url(url)
            .header("Range", "bytes=$offset-${offset + length - 1}")
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .build()
        client.newCall(request).execute().use { response ->
            // Without range support the server would send the whole file: give up instead.
            check(response.code == 206) { "No range support (HTTP ${response.code})" }
            return response.body.bytes()
        }
    }

    private class Element(val id: Long, val dataStart: Long, val size: Long) {
        val end: Long get() = dataStart + size
    }

    private companion object {
        const val ID_EBML = 0x1A45DFA3L
        const val ID_SEGMENT = 0x18538067L
        const val ID_SEEK_HEAD = 0x114D9B74L
        const val ID_SEEK = 0x4DBBL
        const val ID_SEEK_ID = 0x53ABL
        const val ID_SEEK_POSITION = 0x53ACL
        const val ID_ATTACHMENTS = 0x1941A469L
        const val ID_ATTACHED_FILE = 0x61A7L
        const val ID_FILE_NAME = 0x466EL
        const val ID_FILE_MIME_TYPE = 0x4660L
        const val ID_FILE_DATA = 0x465CL
        const val ID_CLUSTER = 0x1F43B675L
        const val MAX_TOP_LEVEL_ELEMENTS = 32
        const val MAX_ATTACHMENTS_BYTES = 128L * 1024 * 1024
        val FONT_EXTENSIONS = setOf("ttf", "otf", "ttc", "otc")

        fun isFont(name: String, mime: String?): Boolean {
            val type = mime.orEmpty().lowercase()
            return "font" in type || "truetype" in type || "opentype" in type ||
                name.substringAfterLast('.', "").lowercase() in FONT_EXTENSIONS
        }

        /** Length (1..8) of the EBML variable-length integer starting with [first]. */
        fun vintLength(first: Byte): Int? {
            val value = first.toInt() and 0xFF
            if (value == 0) return null
            return Integer.numberOfLeadingZeros(value) - 23
        }

        /** Value of an EBML size (marker bit removed); -1 for "unknown size". */
        fun vintValue(data: ByteArray, offset: Int, length: Int): Long {
            var value = (data[offset].toLong() and 0xFF) and (0xFFL shr length)
            var allOnes = value == (0xFFL shr length)
            for (i in 1 until length) {
                val byte = data[offset + i].toLong() and 0xFF
                allOnes = allOnes && byte == 0xFFL
                value = (value shl 8) or byte
            }
            return if (allOnes) -1 else value
        }

        fun unsigned(data: ByteArray, element: Element): Long {
            var value = 0L
            for (i in 0 until element.size.toInt()) value = (value shl 8) or (data[element.dataStart.toInt() + i].toLong() and 0xFF)
            return value
        }
    }
}
