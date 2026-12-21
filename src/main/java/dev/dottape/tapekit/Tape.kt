package dev.dottape.tapekit

import android.util.JsonReader
import android.util.JsonToken
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.security.MessageDigest
import java.util.zip.CRC32

// Keep the verified mapping. Only materialize the compressed image while displaying its page.
class BookletPage(private val png: ByteBuffer?, val alt: String?, val title: String? = null, val text: String? = null) {
    val image get() = png?.bytes(0, png.limit())
}

private class Artwork(
    val cover: ByteArray? = null,
    val labels: List<ByteArray?> = listOf(null, null),
    val pages: List<BookletPage> = emptyList(),
    val spine: BookletPage? = null
)

/** A read-only mapping of an immutable, local v0.1 edition. No ZIP paths reach the filesystem. */
class Tape private constructor(
    val id: String,
    val title: String,
    val publisher: String,
    val capacityMs: Int,
    private val art: Artwork,
    val sampleRate: Int,
    val programmeMs: List<Int>,
    private val sides: List<List<Part>>
) {
    val cover get() = art.cover
    val labels get() = art.labels
    val booklet get() = art.pages
    val spine get() = art.spine

    private class Part(val startMs: Int, val frame: Long, val title: String?, val audio: Wave?)

    fun titleAt(side: Int, ms: Int): String? =
        if (ms in 0 until capacityMs) sides[side].lastOrNull { it.startMs <= ms }?.title else null

    /** Titles in playback order, preserving repeated recordings and omitting silence. */
    fun sequence(side: Int): List<String> = sides[side].mapNotNull { it.title }

    /** Frame numbers run from the start of each side. Reverse playback uses the same lookup. */
    fun sample(side: Int, frame: Long, channel: Int): Short {
        if (frame < 0 || frame >= capacityMs.toLong() * sampleRate / 1000) return 0
        val parts = sides[side]
        var low = 0
        var high = parts.size
        while (low + 1 < high) {
            val mid = (low + high) / 2
            if (parts[mid].frame <= frame) low = mid else high = mid
        }
        val part = parts[low]
        val wave = part.audio ?: return 0
        val offset = (frame - part.frame).toInt()
        if (offset >= wave.frames) return 0
        return wave.bytes.getShort(44 + 2 * (offset * wave.channels + channel % wave.channels))
    }

    companion object {
        /** Read an immutable local file off the main thread. Unsupported or malformed input throws. */
        fun read(file: File): Tape {
            val archive = Archive(file)
            val manifest = archive.take("manifest.json", MIB)
            val source = Charsets.UTF_8.newDecoder().decode(manifest).toString()
            val root = JsonReader(source.reader()).use {
                val value = parse(it, 0) as Record
                require(it.peek() == JsonToken.END_DOCUMENT)
                value
            }
            val illustrated = root.text("profile") == "illustrated"
            require(root.text("version") == "0.1" && (illustrated || root.text("profile") == "self-contained"))
            // This subset cannot verify credits, policy, certification or proofs. Fail closed.
            root.fields("version profile editionId title publisher sideCapacityMs sides assets" +
                if (illustrated) " design" else "")
            root.text("editionId")
            val capacity = root.positive("sideCapacityMs")
            require(capacity in setOf(900000, 1800000, 2700000))
            val waves = root.obj("assets").values.mapValues { (id, value) ->
                require(ID.matches(id))
                val asset = value as Record
                asset.fields("path mediaType sha256 byteLength")
                require(asset.text("mediaType") == "audio/wav" && AUDIO.matches(asset.text("path")))
                Wave(archive.verified(asset, 256 * MIB))
            }
            val rate = waves.values.map { it.rate }.distinct().single()
            val used = mutableSetOf<String>()
            val programme = mutableListOf<Int>()
            val sides = root.list("sides", 2..2).mapIndexed { index, side ->
                side.fields("label items")
                require(side.text("label") == if (index == 0) "A" else "B")
                var time = 0
                val parts = side.list("items", 1..4096).map { item ->
                    val duration = item.positive("durationMs")
                    require(duration <= capacity - time)
                    val frame = time.toLong() * rate / 1000
                    val part = when (item.text("kind")) {
                        "silence" -> {
                            item.fields("kind durationMs")
                            Part(time, frame, null, null)
                        }
                        "track", "intro" -> {
                            item.fields("kind durationMs title asset")
                            val key = item.text("asset")
                            val wave = waves.getValue(key)
                            require(wave.durationMs == duration)
                            used.add(key)
                            Part(time, frame, item.text("title"), wave)
                        }
                        else -> error("Unsupported tape item")
                    }
                    time += duration
                    part
                }
                programme.add(time)
                if (time < capacity) parts + Part(time, time.toLong() * rate / 1000, null, null) else parts
            }
            require(used == waves.keys)
            val art = if (illustrated) archive.artwork(root.obj("design")) else Artwork()
            require(archive.empty)
            val id = sha256(ByteBuffer.wrap(canonical(root).encodeToByteArray(throwOnInvalidSequence = true)))
            return Tape(id, root.text("title"), root.text("publisher"), capacity, art, rate, programme, sides)
        }
    }
}

private const val MIB = 1024 * 1024
private val ID = Regex("[A-Za-z0-9_-]{1,64}")
private val AUDIO = Regex("audio/[A-Za-z0-9._-]+[.]wav")
private val ART = Regex("artwork/[A-Za-z0-9._-]+[.]png")

private fun ByteBuffer.u16(index: Int) = getShort(index).toInt() and 65535
private fun ByteBuffer.bytes(start: Int, length: Int): ByteArray =
    ByteArray(length).also { duplicate().apply { position(start) }.get(it) }

private class Wave(val bytes: ByteBuffer) {
    val channels = bytes.u16(22)
    val rate = bytes.getInt(24)
    val frames: Int
    val durationMs: Int

    init {
        val size = bytes.limit()
        val stride = channels * 2
        require(size > 44 && bytes.getInt(0) == 0x46464952 && bytes.getInt(4) == size - 8)
        require(String(bytes.bytes(8, 8), Charsets.US_ASCII) == "WAVEfmt " && bytes.getInt(16) == 16)
        require(bytes.u16(20) == 1 && channels in 1..2 && rate in 8000..48000)
        require(bytes.getInt(28) == rate * stride && bytes.u16(32) == stride && bytes.u16(34) == 16)
        require(bytes.getInt(36) == 0x61746164 && bytes.getInt(40) == size - 44 && (size - 44) % stride == 0)
        frames = (size - 44) / stride
        durationMs = ((frames * 1000L + rate / 2) / rate).toInt()
    }
}

private fun sha256(bytes: ByteBuffer): String {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(bytes.duplicate())
    return digest.digest().joinToString("") { "%02x".format(it) }
}

private class Archive(file: File) {
    private val entries = mutableMapOf<String, ByteBuffer>()
    val empty get() = entries.isEmpty()

    init {
        val zip = file.inputStream().channel.use {
            val size = it.size()
            require(size in 22L..256L * MIB)
            it.map(FileChannel.MapMode.READ_ONLY, 0, size).order(ByteOrder.LITTLE_ENDIAN)
        }
        val end = zip.limit() - 22
        val count = zip.u16(end + 10)
        val directory = zip.getInt(end + 16)
        require(zip.getInt(end) == 0x06054b50 && zip.getInt(end + 4) == 0 && zip.u16(end + 20) == 0)
        require(count in 1..256 && count == zip.u16(end + 8))
        require(directory in 0 until end && zip.getInt(end + 12) == end - directory)
        val names = mutableSetOf<String>()
        val spans = java.util.TreeMap<Int, Int>()
        var cursor = directory
        repeat(count) {
            val n = zip.u16(cursor + 28)
            val size = zip.getInt(cursor + 24)
            val offset = zip.getInt(cursor + 42)
            val attributes = zip.getInt(cursor + 38)
            require(zip.getInt(cursor) == 0x02014b50 && zip.u16(cursor + 8) in setOf(0, 0x800))
            require(zip.u16(cursor + 10) == 0 && size > 0 && zip.getInt(cursor + 20) == size)
            require(zip.getInt(cursor + 30) == 0 && zip.u16(cursor + 34) == 0)
            require(attributes ushr 28 in setOf(0, 8) && attributes and 0x18 == 0)
            require(n in 1..200 && cursor + 46 + n <= end && offset in 0..directory - 30 - n)
            val start = offset + 30 + n
            require(size <= directory - start)
            // Bound checksum work even if many directory records point into the same payload.
            require((spans.floorEntry(offset)?.value ?: 0) <= offset)
            require((spans.ceilingKey(offset) ?: directory) >= start + size)
            spans[offset] = start + size
            require(zip.getInt(offset) == 0x04034b50 && zip.u16(offset + 28) == 0)
            require(zip.bytes(offset + 4, 24).contentEquals(zip.bytes(cursor + 6, 24)))
            val name = zip.bytes(cursor + 46, n)
            require(name.contentEquals(zip.bytes(offset + 30, n)))
            val path = String(name, Charsets.US_ASCII)
            require(path == "manifest.json" || AUDIO.matches(path) || ART.matches(path))
            require(names.add(path.lowercase()))
            val range = zip.duplicate()
            range.position(start)
            range.limit(start + size)
            val data = range.slice().order(ByteOrder.LITTLE_ENDIAN)
            val crc = CRC32().apply { update(data.duplicate()) }
            require(crc.value.toInt() == zip.getInt(cursor + 16))
            entries[path] = data
            cursor += 46 + n
        }
        require(cursor == end)
        var next = 0
        for ((start, stop) in spans) {
            require(start == next)
            next = stop
        }
        require(next == directory)
    }

    fun take(path: String, limit: Int): ByteBuffer {
        val bytes = requireNotNull(entries.remove(path))
        require(bytes.limit() <= limit)
        return bytes
    }

    fun verified(asset: Record, limit: Int): ByteBuffer {
        val data = take(asset.text("path"), limit)
        require(data.limit() == asset.positive("byteLength") && sha256(data) == asset.text("sha256"))
        return data
    }

    fun artwork(design: Record): Artwork {
        val labels = design.obj("labels")
        val keys = listOf(design.text("cover"), labels.text("A"), labels.text("B"))
        val images = design.obj("images").values
        require(images.size in 1..32 && images.keys.containsAll(keys))
        var total = 0
        val kept = mutableMapOf<String, ByteBuffer>()
        for ((id, item) in images) {
            val asset = item as Record
            require(ART.matches(asset.text("path")) && asset.text("mediaType") == "image/png")
            val png = verified(asset, 8 * MIB).order(ByteOrder.BIG_ENDIAN)
            total += png.limit()
            require(total <= 32 * MIB && png.limit() >= 33)
            require(png.getLong(0) == 0x89504e470d0a1a0aUL.toLong() && png.getInt(8) == 13 && png.getInt(12) == 0x49484452)
            val width = png.getInt(16)
            val height = png.getInt(20)
            require(width > 0 && height > 0 && width.toLong() * height <= 4_000_000)
            kept[id] = png
        }
        fun imagePage(id: String): BookletPage {
            val alt = (images[id] as Record).values["alt"] as? String
            return BookletPage(kept.getValue(id), alt)
        }
        fun optional(field: String) = (design.values[field] as? String)?.takeIf { it in kept }?.let(::imagePage)
        val spine = optional("spine")
        val pages = buildList {
            add(imagePage(keys.first()))
            spine?.let { add(it) }
            optional("back")?.let { add(it) }
            keys.drop(1).forEach { add(imagePage(it)) }
            for (item in (design.values["pages"] as? List<*>).orEmpty().take(32)) {
                val note = (item as? Record)?.values ?: continue
                val id = (note["image"] as? String)?.takeIf { it in kept }
                val title = (note["title"] as? String)?.takeIf { it.isNotBlank() }
                val body = (note["text"] as? String)?.takeIf { it.isNotBlank() }
                if (id == null && title == null && body == null) continue
                add(BookletPage(id?.let(kept::get), id?.let { imagePage(it).alt }, title, body))
            }
        }
        val assets = keys.map { kept.getValue(it).let { png -> png.bytes(0, png.limit()) } }
        return Artwork(assets.first(), assets.drop(1), pages, spine)
    }
}

private class Record(val values: Map<String, Any>) {
    fun fields(names: String) = require(values.keys == names.split(' ').toSet())
    fun text(key: String) = (values[key] as String).also { require(it.isNotBlank() && it.length <= 512) }
    fun positive(key: String) = (values[key] as Int).also { require(it > 0) }
    fun obj(key: String) = values[key] as Record
    fun list(key: String, size: IntRange): List<Record> {
        val list = values[key] as List<*>
        require(list.size in size)
        return list.map { it as Record }
    }
}

// Read duplicate keys before a dictionary can silently discard them. Only integer numbers are supported.
private fun parse(reader: JsonReader, depth: Int): Any {
    require(depth <= 16)
    return when (reader.peek()) {
        JsonToken.BEGIN_OBJECT -> {
            reader.beginObject()
            val fields = sortedMapOf<String, Any>()
            while (reader.hasNext()) {
                val name = reader.nextName()
                require(name.length <= 200 && name !in fields && fields.size < 256)
                fields[name] = parse(reader, depth + 1)
            }
            reader.endObject()
            Record(fields)
        }
        JsonToken.BEGIN_ARRAY -> {
            reader.beginArray()
            val items = mutableListOf<Any>()
            while (reader.hasNext()) {
                require(items.size < 4096)
                items.add(parse(reader, depth + 1))
            }
            reader.endArray()
            items
        }
        JsonToken.STRING -> reader.nextString()
        JsonToken.NUMBER -> reader.nextString().let { value ->
            value.toInt().also { require(it.toString() == value) }
        }
        else -> error("Unsupported tape value")
    }
}

// The manifest digest uses UTF-16 key order and unescaped slashes, as in the pinned adapter.
private fun canonical(value: Any?): String = when (value) {
    is Record -> value.values.entries.joinToString(",", "{", "}") { canonical(it.key) + ":" + canonical(it.value) }
    is List<*> -> value.joinToString(",", "[", "]") { canonical(it) }
    is Int -> value.toString()
    is String -> buildString {
        append('"')
        for (c in value) when (c) {
            '"', '\\' -> append('\\').append(c)
            '\b' -> append("\\b")
            '\u000c' -> append("\\f")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
        }
        append('"')
    }
    else -> error("Unsupported tape value")
}
