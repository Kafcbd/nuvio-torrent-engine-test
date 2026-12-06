package dev.kafcbd.nuvio.torrenttest.tv

import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Strict, non-mutating preflight for private .torrent metadata.
 * Also exposes the v1 file list so TV episodes can be mapped to exact torrent files.
 */
internal object TorrentPreflight {
    private const val MAX_TORRENT_BYTES = 4 * 1024 * 1024
    private const val MAX_DEPTH = 64
    private const val MAX_NODES = 250_000

    data class TorrentFile(val index: Int, val path: String, val size: Long)

    data class Result(
        val infoHash: String,
        val privateTorrent: Boolean,
        val announceUrl: String,
        val trackerUrls: List<String>,
        val infoBytes: ByteArray,
        val files: List<TorrentFile>
    )

    fun inspect(bytes: ByteArray): Result {
        require(bytes.isNotEmpty()) { "Torrent is empty" }
        require(bytes.size <= MAX_TORRENT_BYTES) { "Torrent exceeds the 4 MiB safety limit" }

        val parser = Parser(bytes)
        val root = parser.parseDocument() as? Dict
            ?: throw IllegalArgumentException("Torrent root must be a bencoded dictionary")
        val infoNode = root.values["info"] as? Dict
            ?: throw IllegalArgumentException("Torrent is missing its info dictionary")

        val privateValue = infoNode.values["private"] as? IntValue
        require(privateValue?.value == 1L) {
            "Rejected: torrent does not explicitly declare private=1"
        }

        val announce = root.values["announce"] as? BytesValue
            ?: throw IllegalArgumentException("Private torrent is missing announce URL")
        val announceUrl = decodeUtf8(announce.value, "announce URL")
        validateTrackerUrl(announceUrl)

        val urls = linkedSetOf(announceUrl)
        val announceListNode = root.values["announce-list"]
        if (announceListNode != null) {
            val tiers = announceListNode as? ListValue
                ?: throw IllegalArgumentException("announce-list must be a list")
            for (tierNode in tiers.values) {
                val tier = tierNode as? ListValue
                    ?: throw IllegalArgumentException("announce-list tier must be a list")
                require(tier.values.isNotEmpty()) { "announce-list contains an empty tier" }
                for (trackerNode in tier.values) {
                    val tracker = trackerNode as? BytesValue
                        ?: throw IllegalArgumentException("announce-list tracker must be a byte string")
                    val url = decodeUtf8(tracker.value, "announce-list URL")
                    validateTrackerUrl(url)
                    urls.add(url)
                }
            }
        }
        require(urls.size == 1) {
            "Rejected: private torrent contains multiple distinct tracker URLs"
        }

        val files = readFiles(infoNode)
        require(files.isNotEmpty()) { "Torrent contains no files" }

        val infoBytes = bytes.copyOfRange(infoNode.start, infoNode.end)
        val hash = MessageDigest.getInstance("SHA-1").digest(infoBytes)
            .joinToString("") { "%02x".format(it) }

        return Result(
            infoHash = hash,
            privateTorrent = true,
            announceUrl = announceUrl,
            trackerUrls = urls.toList(),
            infoBytes = infoBytes,
            files = files
        )
    }

    private fun readFiles(info: Dict): List<TorrentFile> {
        val multi = info.values["files"] as? ListValue
        if (multi != null) {
            return multi.values.mapIndexed { index, node ->
                val entry = node as? Dict ?: throw IllegalArgumentException("Invalid torrent file entry")
                val length = (entry.values["length"] as? IntValue)?.value
                    ?: throw IllegalArgumentException("Torrent file is missing its length")
                require(length >= 0) { "Torrent file has a negative length" }
                val pathList = entry.values["path"] as? ListValue
                    ?: throw IllegalArgumentException("Torrent file is missing its path")
                val parts = pathList.values.map { part ->
                    val raw = part as? BytesValue ?: throw IllegalArgumentException("Invalid torrent path component")
                    decodeUtf8(raw.value, "torrent path")
                }
                require(parts.isNotEmpty() && parts.all { it != "." && it != ".." && !it.contains('/') && !it.contains('\\') }) {
                    "Torrent contains an unsafe file path"
                }
                TorrentFile(index, parts.joinToString("/"), length)
            }
        }

        val length = (info.values["length"] as? IntValue)?.value
            ?: throw IllegalArgumentException("Torrent is missing its file list")
        require(length >= 0) { "Torrent file has a negative length" }
        val name = info.values["name"] as? BytesValue
            ?: throw IllegalArgumentException("Single-file torrent is missing its name")
        val fileName = decodeUtf8(name.value, "torrent file name")
        require(fileName != "." && fileName != ".." && !fileName.contains('/') && !fileName.contains('\\')) {
            "Torrent contains an unsafe file name"
        }
        return listOf(TorrentFile(0, fileName, length))
    }

    private fun decodeUtf8(bytes: ByteArray, field: String): String =
        StandardCharsets.UTF_8.newDecoder()
            .decode(java.nio.ByteBuffer.wrap(bytes))
            .toString()
            .also { require(it.isNotBlank()) { "$field is blank" } }

    private fun validateTrackerUrl(value: String) {
        val uri = try { URI(value) } catch (_: Exception) {
            throw IllegalArgumentException("Invalid tracker URL")
        }
        require(uri.scheme.equals("http", true) ||
            uri.scheme.equals("https", true) ||
            uri.scheme.equals("udp", true)) { "Unsupported tracker URL scheme" }
        require(!uri.host.isNullOrBlank()) { "Tracker URL has no host" }
        val host = uri.host.lowercase()
        require(host == "diablotorrent.net" || host.endsWith(".diablotorrent.net")) {
            "Tracker URL is not a DiabloTorrent tracker"
        }
        require(uri.userInfo == null) { "Tracker URL must not embed credentials" }
        require(uri.fragment == null) { "Tracker URL must not contain a fragment" }
    }

    private sealed class Value(val start: Int, val end: Int)
    private class BytesValue(val value: ByteArray, start: Int, end: Int) : Value(start, end)
    private class IntValue(val value: Long, start: Int, end: Int) : Value(start, end)
    private class ListValue(val values: List<Value>, start: Int, end: Int) : Value(start, end)
    private class Dict(val values: Map<String, Value>, start: Int, end: Int) : Value(start, end)

    private class Parser(private val data: ByteArray) {
        private var position = 0
        private var nodes = 0

        fun parseDocument(): Value {
            val value = parseValue(0)
            require(position == data.size) { "Trailing bytes after torrent metadata" }
            return value
        }

        private fun parseValue(depth: Int): Value {
            require(depth <= MAX_DEPTH) { "Torrent nesting is too deep" }
            require(++nodes <= MAX_NODES) { "Torrent contains too many bencode values" }
            require(position < data.size) { "Unexpected end of torrent metadata" }
            val start = position
            return when (data[position].toInt().toChar()) {
                'i' -> parseInteger(start)
                'l' -> parseList(start, depth)
                'd' -> parseDictionary(start, depth)
                in '0'..'9' -> parseBytes(start)
                else -> throw IllegalArgumentException("Invalid bencode token at byte $position")
            }
        }

        private fun parseInteger(start: Int): Value {
            position++
            val end = findByte('e'.code.toByte())
            require(end > position) { "Empty bencode integer" }
            val text = String(data, position, end - position, StandardCharsets.US_ASCII)
            require(text.matches(Regex("-?(0|[1-9][0-9]*)")) && text != "-0") {
                "Invalid bencode integer"
            }
            val number = text.toLongOrNull() ?: throw IllegalArgumentException("Integer is out of range")
            position = end + 1
            return IntValue(number, start, position)
        }

        private fun parseBytes(start: Int): Value {
            val colon = findByte(':'.code.toByte())
            require(colon > position) { "Invalid bencode byte-string length" }
            val lengthText = String(data, position, colon - position, StandardCharsets.US_ASCII)
            require(lengthText.matches(Regex("0|[1-9][0-9]*"))) { "Invalid bencode byte-string length" }
            val length = lengthText.toLongOrNull()
                ?: throw IllegalArgumentException("Byte-string length is out of range")
            val bodyStart = colon + 1
            val bodyEnd = bodyStart.toLong() + length
            require(bodyEnd <= data.size) { "Truncated bencode byte string" }
            position = bodyEnd.toInt()
            return BytesValue(data.copyOfRange(bodyStart, position), start, position)
        }

        private fun parseList(start: Int, depth: Int): Value {
            position++
            val values = mutableListOf<Value>()
            while (peek() != 'e'.code.toByte()) {
                require(position < data.size) { "Unterminated bencode list" }
                values += parseValue(depth + 1)
            }
            position++
            return ListValue(values, start, position)
        }

        private fun parseDictionary(start: Int, depth: Int): Value {
            position++
            val values = linkedMapOf<String, Value>()
            var previousKey: ByteArray? = null
            while (peek() != 'e'.code.toByte()) {
                require(position < data.size) { "Unterminated bencode dictionary" }
                require(data[position].toInt().toChar() in '0'..'9') {
                    "Bencode dictionary key must be a byte string"
                }
                val keyNode = parseBytes(position) as BytesValue
                val prior = previousKey
                if (prior != null) {
                    require(compareBytes(prior, keyNode.value) < 0) {
                        "Bencode dictionary keys are duplicated or not sorted"
                    }
                }
                previousKey = keyNode.value
                val key = decodeUtf8(keyNode.value, "dictionary key")
                require(!values.containsKey(key)) { "Duplicate dictionary key" }
                values[key] = parseValue(depth + 1)
            }
            position++
            return Dict(values, start, position)
        }

        private fun compareBytes(left: ByteArray, right: ByteArray): Int {
            val limit = minOf(left.size, right.size)
            for (i in 0 until limit) {
                val a = left[i].toInt() and 0xff
                val b = right[i].toInt() and 0xff
                if (a != b) return a - b
            }
            return left.size - right.size
        }

        private fun findByte(target: Byte): Int {
            var index = position
            while (index < data.size && data[index] != target) index++
            require(index < data.size) { "Unterminated bencode value" }
            return index
        }

        private fun peek(): Byte = if (position < data.size) data[position] else (-1).toByte()
    }
}
