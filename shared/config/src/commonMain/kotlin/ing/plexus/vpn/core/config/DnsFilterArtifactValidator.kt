package ing.plexus.vpn.core.config

/** Structural validator for the small geosite subset used by the bundled DNS
 * filter. xray would reject malformed protobuf while building the instance;
 * validating before compilation lets the VPN fail open instead of turning a
 * corrupt asset into a tunnel-start failure. The validator never decodes or
 * exposes domain values — it only checks wire shape, UTF-8 well-formedness,
 * required category codes and non-empty entry counts. */
object DnsFilterArtifactValidator {
    const val MaxArtifactBytes = 32 * 1024 * 1024

    val requiredCodes: Set<String> = setOf("ADTRACK", "ADWILD", "ADEX", "THREAT")

    data class Result(
        val valid: Boolean,
        val categoryCounts: Map<String, Int> = emptyMap(),
        val error: String? = null,
    )

    fun validate(bytes: ByteArray, required: Set<String> = requiredCodes): Result {
        if (bytes.isEmpty()) return invalid("empty artifact")
        if (bytes.size > MaxArtifactBytes) return invalid("artifact too large")
        return try {
            val counts = mutableMapOf<String, Int>()
            val reader = Reader(bytes, 0, bytes.size)
            while (reader.hasRemaining()) {
                val key = reader.readKey()
                if (key.fieldNumber == 1 && key.wireType == WireLengthDelimited) {
                    val entryReader = reader.readLengthDelimitedReader()
                    val entry = parseGeoSiteEntry(entryReader)
                    if (counts.put(entry.first, entry.second) != null) {
                        throw IllegalArgumentException("duplicate category")
                    }
                } else {
                    reader.skip(key.wireType)
                }
            }
            val missing = required.filter { (counts[it] ?: 0) <= 0 }
            if (missing.isNotEmpty()) return invalid("required category missing")
            Result(valid = true, categoryCounts = counts.toMap())
        } catch (_: IllegalArgumentException) {
            invalid("malformed protobuf")
        } catch (_: IndexOutOfBoundsException) {
            invalid("truncated protobuf")
        }
    }

    private fun invalid(error: String) = Result(valid = false, error = error)

    private fun parseGeoSiteEntry(reader: Reader): Pair<String, Int> {
        var code: String? = null
        var domains = 0
        while (reader.hasRemaining()) {
            val key = reader.readKey()
            when {
                key.fieldNumber == 1 && key.wireType == WireLengthDelimited -> {
                    val codeReader = reader.readLengthDelimitedReader()
                    if (!isValidUtf8(codeReader.bytes, codeReader.pos, codeReader.end)) {
                        throw IllegalArgumentException("invalid category utf8")
                    }
                    code = codeReader.bytes.copyOfRange(codeReader.pos, codeReader.end).decodeToString()
                }
                key.fieldNumber == 2 && key.wireType == WireLengthDelimited -> {
                    validateDomain(reader.readLengthDelimitedReader())
                    domains++
                }
                else -> reader.skip(key.wireType)
            }
        }
        if (code.isNullOrEmpty() || domains == 0) throw IllegalArgumentException("empty geosite entry")
        return code to domains
    }

    private fun validateDomain(reader: Reader) {
        var sawValue = false
        while (reader.hasRemaining()) {
            val key = reader.readKey()
            when {
                key.fieldNumber == 1 && key.wireType == WireVarint -> {
                    val kind = reader.readVarint()
                    if (kind > 3L) throw IllegalArgumentException("unknown domain kind")
                }
                key.fieldNumber == 2 && key.wireType == WireLengthDelimited -> {
                    val start = reader.readLengthDelimitedStart()
                    val fieldEnd = reader.pos
                    if (start == fieldEnd) throw IllegalArgumentException("empty domain value")
                    if (!isValidUtf8(reader.bytes, start, fieldEnd)) {
                        throw IllegalArgumentException("invalid domain utf8")
                    }
                    sawValue = true
                }
                else -> reader.skip(key.wireType)
            }
        }
        if (!sawValue) throw IllegalArgumentException("domain without value")
    }

    private const val WireVarint = 0
    private const val WireFixed64 = 1
    private const val WireLengthDelimited = 2
    private const val WireFixed32 = 5

    private data class Key(val fieldNumber: Int, val wireType: Int)

    private class Reader(
        val bytes: ByteArray,
        start: Int,
        val end: Int,
    ) {
        var pos: Int = start

        fun hasRemaining(): Boolean = pos < end

        fun readVarint(): Long {
            var result = 0L
            var shift = 0
            while (pos < end && shift < 64) {
                val byte = bytes[pos].toInt() and 0xff
                pos++
                if (shift == 63 && byte != 0 && byte != 1) throw IllegalArgumentException("varint overflow")
                result = result or ((byte and 0x7f).toLong() shl shift)
                if (byte and 0x80 == 0) return result
                shift += 7
            }
            throw IllegalArgumentException("bad varint")
        }

        fun readKey(): Key {
            val key = readVarint()
            val fieldNumberLong = key ushr 3
            val wireType = (key and 0x7).toInt()
            if (fieldNumberLong <= 0L || fieldNumberLong > Int.MAX_VALUE.toLong()) {
                throw IllegalArgumentException("bad field key")
            }
            return Key(fieldNumberLong.toInt(), wireType)
        }

        /** Returns the value start and positions this reader immediately after
         * the length-delimited payload. Callers must validate/use the range at
         * once; there is intentionally no copy of multi-megabyte entries. */
        fun readLengthDelimitedStart(): Int {
            val length = readVarint()
            if (length < 0 || length > Int.MAX_VALUE.toLong()) throw IllegalArgumentException("length overflow")
            val size = length.toInt()
            if (size < 0 || size > end - pos) throw IllegalArgumentException("truncated field")
            val start = pos
            pos += size
            return start
        }

        fun readLengthDelimitedReader(): Reader {
            val start = readLengthDelimitedStart()
            return Reader(bytes, start, pos)
        }

        fun skip(wireType: Int) {
            when (wireType) {
                WireVarint -> readVarint()
                WireFixed64 -> skipBytes(8)
                WireLengthDelimited -> readLengthDelimitedStart()
                WireFixed32 -> skipBytes(4)
                else -> throw IllegalArgumentException("unsupported wire type")
            }
        }

        private fun skipBytes(count: Int) {
            if (count < 0 || count > end - pos) throw IllegalArgumentException("truncated scalar")
            pos += count
        }
    }

    private fun isValidUtf8(bytes: ByteArray, start: Int, end: Int): Boolean {
        var index = start
        while (index < end) {
            val first = bytes[index].toInt() and 0xff
            when {
                first <= 0x7f -> index++
                first in 0xc2..0xdf -> {
                    if (!continuation(bytes, index + 1, end)) return false
                    index += 2
                }
                first == 0xe0 -> {
                    if (index + 1 >= end || (bytes[index + 1].toInt() and 0xff) !in 0xa0..0xbf ||
                        !continuation(bytes, index + 2, end)
                    ) return false
                    index += 3
                }
                first in 0xe1..0xec || first in 0xee..0xef -> {
                    if (!continuation(bytes, index + 1, end) || !continuation(bytes, index + 2, end)) return false
                    index += 3
                }
                first == 0xed -> {
                    if (index + 1 >= end || (bytes[index + 1].toInt() and 0xff) !in 0x80..0x9f ||
                        !continuation(bytes, index + 2, end)
                    ) return false
                    index += 3
                }
                first == 0xf0 -> {
                    if (index + 1 >= end || (bytes[index + 1].toInt() and 0xff) !in 0x90..0xbf ||
                        !continuation(bytes, index + 2, end) || !continuation(bytes, index + 3, end)
                    ) return false
                    index += 4
                }
                first in 0xf1..0xf3 -> {
                    if (!continuation(bytes, index + 1, end) || !continuation(bytes, index + 2, end) ||
                        !continuation(bytes, index + 3, end)
                    ) return false
                    index += 4
                }
                first == 0xf4 -> {
                    if (index + 1 >= end || (bytes[index + 1].toInt() and 0xff) !in 0x80..0x8f ||
                        !continuation(bytes, index + 2, end) || !continuation(bytes, index + 3, end)
                    ) return false
                    index += 4
                }
                else -> return false
            }
        }
        return true
    }

    private fun continuation(bytes: ByteArray, index: Int, end: Int): Boolean =
        index < end && (bytes[index].toInt() and 0xc0) == 0x80
}
