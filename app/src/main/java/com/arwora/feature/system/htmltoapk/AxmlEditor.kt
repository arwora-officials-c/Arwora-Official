package com.arwora.feature.system.htmltoapk

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Binary AndroidManifest.xml (AXML) parser & surgical patcher.
 *
 * Reads AAPT2-compiled binary XML (`RES_XML_TYPE = 0x0003`), safely appends/updates
 * strings in the `RES_STRING_POOL_TYPE` (`0x0001`) chunk, updates `<manifest>`
 * (`package`, `versionCode`, `versionName`), `<application>` (`label`), and `<activity>`
 * (`label`) attributes, and recalculates all chunk offsets & total XML size cleanly.
 */
object AxmlEditor {

    private const val CHUNK_XML = 0x0003
    private const val CHUNK_STRING_POOL = 0x0001
    private const val CHUNK_RESOURCE_MAP = 0x0180
    private const val CHUNK_START_ELEMENT = 0x0102

    private const val FLAG_UTF8 = 0x0100

    private const val TYPE_STRING: Byte = 0x03
    private const val TYPE_INT_DEC: Byte = 0x10

    private const val ATTR_ID_LABEL = 0x01010001
    private const val ATTR_ID_VERSION_CODE = 0x0101021b
    private const val ATTR_ID_VERSION_NAME = 0x0101021c

    private val PACKAGE_REGEX = Regex("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+$")

    private val JAVA_KEYWORDS = setOf(
        "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char",
        "class", "const", "continue", "default", "do", "double", "else", "enum",
        "extends", "false", "final", "finally", "float", "for", "goto", "if",
        "implements", "import", "instanceof", "int", "interface", "long", "native",
        "new", "null", "package", "private", "protected", "public", "return",
        "short", "static", "strictfp", "super", "switch", "synchronized", "this",
        "throw", "throws", "transient", "true", "try", "void", "volatile", "while"
    )

    fun isValidPackageName(packageName: String): Boolean {
        if (!PACKAGE_REGEX.matches(packageName)) return false
        return packageName.split('.').none { it in JAVA_KEYWORDS }
    }

    /**
     * Normalizes user-provided package identifiers into valid Android applicationId segments.
     * Ensures >= 2 dot-separated lowercase segments starting with a letter and no Java keywords.
     */
    fun sanitizePackageName(raw: String, fallbackAppName: String = "webapp"): String {
        val cleaned = raw.trim()
            .lowercase()
            .replace(Regex("[\\s-]+"), "_")
            .replace(Regex("[^a-z0-9_.]"), "")
            .replace(Regex("\\.+"), ".")
            .trim('.')

        val rawSegments = cleaned.split('.').filter { it.isNotBlank() }
        val normalizedSegments = rawSegments.mapNotNull { seg ->
            var s = seg.trim('_').ifEmpty { "app" }
            if (s.first().isDigit()) {
                s = "app_$s"
            }
            if (s in JAVA_KEYWORDS) {
                s = "${s}_app"
            }
            s.takeIf { it.isNotBlank() }
        }.toMutableList()

        if (normalizedSegments.isEmpty()) {
            val suffix = fallbackAppName.trim().lowercase()
                .replace(Regex("[^a-z0-9]+"), "_")
                .trim('_')
                .ifEmpty { "webapp" }
            val safeSuffix = if (suffix.first().isDigit()) "app_$suffix" else suffix
            return "com.arwora.$safeSuffix"
        }

        if (normalizedSegments.size == 1) {
            normalizedSegments.add(0, "arwora")
            normalizedSegments.add(0, "com")
        }

        val candidate = normalizedSegments.joinToString(".")
        return if (isValidPackageName(candidate)) candidate else "com.arwora.webapp"
    }

    fun patchManifest(
        axmlBytes: ByteArray,
        packageName: String,
        appLabel: String,
        versionCode: Int = 1,
        versionName: String = "1.0.0"
    ): ByteArray {
        require(axmlBytes.size >= 16) { "Invalid AXML: file too small (${axmlBytes.size} bytes)" }

        val src = ByteBuffer.wrap(axmlBytes).order(ByteOrder.LITTLE_ENDIAN)
        val fileType = src.getShort(0).toInt() and 0xFFFF
        val fileHeaderSize = src.getShort(2).toInt() and 0xFFFF
        require(fileType == CHUNK_XML && fileHeaderSize >= 8) {
            "Invalid AXML root chunk type=0x${fileType.toString(16)}"
        }

        val poolOffset = fileHeaderSize
        val poolType = src.getShort(poolOffset).toInt() and 0xFFFF
        val poolHeaderSize = src.getShort(poolOffset + 2).toInt() and 0xFFFF
        val poolChunkSize = src.getInt(poolOffset + 4)
        require(poolType == CHUNK_STRING_POOL && poolHeaderSize >= 28 && poolOffset + poolChunkSize <= axmlBytes.size) {
            "Invalid AXML StringPool chunk at offset=$poolOffset"
        }

        val stringCount = src.getInt(poolOffset + 8)
        val styleCount = src.getInt(poolOffset + 12)
        val poolFlags = src.getInt(poolOffset + 16)
        val stringsStartRel = src.getInt(poolOffset + 20)
        val stylesStartRel = src.getInt(poolOffset + 24)
        val isUtf8 = (poolFlags and FLAG_UTF8) != 0

        val stringOffsetsOffset = poolOffset + poolHeaderSize
        val stringDataStart = poolOffset + stringsStartRel
        val strings = MutableList(stringCount) { idx ->
            val relOff = src.getInt(stringOffsetsOffset + idx * 4)
            val strPos = stringDataStart + relOff
            if (isUtf8) readUtf8PoolString(axmlBytes, strPos) else readUtf16PoolString(axmlBytes, strPos)
        }

        val styleOffsetsBytes: ByteArray
        val styleDataBytes: ByteArray
        if (styleCount > 0 && stylesStartRel > 0) {
            val styleOffsetsStart = stringOffsetsOffset + stringCount * 4
            val styleOffsetsLen = styleCount * 4
            styleOffsetsBytes = axmlBytes.copyOfRange(styleOffsetsStart, styleOffsetsStart + styleOffsetsLen)
            val styleDataAbsStart = poolOffset + stylesStartRel
            val poolEnd = poolOffset + poolChunkSize
            styleDataBytes = if (styleDataAbsStart < poolEnd) {
                axmlBytes.copyOfRange(styleDataAbsStart, poolEnd)
            } else {
                ByteArray(0)
            }
        } else {
            styleOffsetsBytes = ByteArray(0)
            styleDataBytes = ByteArray(0)
        }

        val tailBytes = axmlBytes.copyOfRange(poolOffset + poolChunkSize, axmlBytes.size)
        val tailBuf = ByteBuffer.wrap(tailBytes).order(ByteOrder.LITTLE_ENDIAN)

        // Locate RES_XML_RESOURCE_MAP_TYPE (0x0180) if present
        var resMapIds = IntArray(0)
        var cursor = 0
        while (cursor + 8 <= tailBytes.size) {
            val cType = tailBuf.getShort(cursor).toInt() and 0xFFFF
            val cHeader = tailBuf.getShort(cursor + 2).toInt() and 0xFFFF
            val cSize = tailBuf.getInt(cursor + 4)
            if (cSize < 8 || cursor + cSize > tailBytes.size) break
            if (cType == CHUNK_RESOURCE_MAP) {
                val count = (cSize - cHeader) / 4
                resMapIds = IntArray(count) { i -> tailBuf.getInt(cursor + cHeader + i * 4) }
                break
            }
            cursor += cSize
        }

        val cleanPkg = sanitizePackageName(packageName, appLabel)
        val cleanLabel = appLabel.trim().ifEmpty { "HTML App" }
        val cleanVerCode = versionCode.coerceAtLeast(1)
        val cleanVerName = versionName.trim().ifEmpty { "1.0.0" }

        // Append dedicated string entries so shared indices on unrelated attributes are untouched
        val pkgStrIdx = strings.size.also { strings.add(cleanPkg) }
        val labelStrIdx = strings.size.also { strings.add(cleanLabel) }
        val verNameStrIdx = strings.size.also { strings.add(cleanVerName) }

        // Patch target XML start-element chunks in-place inside tailBytes
        cursor = 0
        while (cursor + 8 <= tailBytes.size) {
            val cType = tailBuf.getShort(cursor).toInt() and 0xFFFF
            val cHeader = tailBuf.getShort(cursor + 2).toInt() and 0xFFFF
            val cSize = tailBuf.getInt(cursor + 4)
            if (cSize < 8 || cursor + cSize > tailBytes.size) break

            if (cType == CHUNK_START_ELEMENT && cursor + cHeader + 20 <= tailBytes.size) {
                val extOffset = cursor + cHeader
                val elemNameIdx = tailBuf.getInt(extOffset + 4)
                val elemName = strings.getOrNull(elemNameIdx)
                val attrStart = tailBuf.getShort(extOffset + 8).toInt() and 0xFFFF
                val attrSize = tailBuf.getShort(extOffset + 10).toInt() and 0xFFFF
                val attrCount = tailBuf.getShort(extOffset + 12).toInt() and 0xFFFF

                val attrsBase = extOffset + attrStart
                for (i in 0 until attrCount) {
                    val attrPos = attrsBase + i * attrSize
                    if (attrPos + 20 > tailBytes.size) break
                    val attrNameIdx = tailBuf.getInt(attrPos + 4)
                    val attrName = strings.getOrNull(attrNameIdx)
                    val attrResId = if (attrNameIdx in resMapIds.indices) resMapIds[attrNameIdx] else 0

                    when (elemName) {
                        "manifest" -> {
                            when {
                                attrName == "package" && attrResId == 0 -> {
                                    writeAttrString(tailBuf, attrPos, pkgStrIdx)
                                }
                                attrResId == ATTR_ID_VERSION_CODE || attrName == "versionCode" -> {
                                    writeAttrInt(tailBuf, attrPos, cleanVerCode)
                                }
                                attrResId == ATTR_ID_VERSION_NAME || attrName == "versionName" -> {
                                    writeAttrString(tailBuf, attrPos, verNameStrIdx)
                                }
                            }
                        }
                        "application", "activity" -> {
                            if (attrResId == ATTR_ID_LABEL || attrName == "label") {
                                writeAttrString(tailBuf, attrPos, labelStrIdx)
                            }
                        }
                    }
                }
            }
            cursor += cSize
        }

        // Encode updated StringPool as standard UTF-16LE (supports full Unicode labels cleanly)
        val rebuiltPool = encodeUtf16StringPool(
            strings = strings,
            styleCount = styleCount,
            styleOffsetsBytes = styleOffsetsBytes,
            styleDataBytes = styleDataBytes
        )

        val totalSize = 8 + rebuiltPool.size + tailBytes.size
        val out = ByteArrayOutputStream(totalSize)
        val rootHeader = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        rootHeader.putShort(CHUNK_XML.toShort())
        rootHeader.putShort(8.toShort())
        rootHeader.putInt(totalSize)
        out.write(rootHeader.array())
        out.write(rebuiltPool)
        out.write(tailBytes)
        return out.toByteArray()
    }

    private fun writeAttrString(buf: ByteBuffer, attrPos: Int, stringIndex: Int) {
        buf.putInt(attrPos + 8, stringIndex) // rawValue
        buf.putShort(attrPos + 12, 8.toShort()) // typedValue.size
        buf.put(attrPos + 14, 0.toByte()) // res0
        buf.put(attrPos + 15, TYPE_STRING) // dataType
        buf.putInt(attrPos + 16, stringIndex) // data
    }

    private fun writeAttrInt(buf: ByteBuffer, attrPos: Int, value: Int) {
        buf.putInt(attrPos + 8, -1) // rawValue
        buf.putShort(attrPos + 12, 8.toShort()) // typedValue.size
        buf.put(attrPos + 14, 0.toByte()) // res0
        buf.put(attrPos + 15, TYPE_INT_DEC) // dataType
        buf.putInt(attrPos + 16, value) // data
    }

    private fun readUtf8PoolString(bytes: ByteArray, offset: Int): String {
        var pos = offset
        // Skip u16 length (1 or 2 bytes)
        val first16 = bytes[pos].toInt() and 0xFF
        pos += if ((first16 and 0x80) != 0) 2 else 1

        // Read u8 byte length (1 or 2 bytes)
        val first8 = bytes[pos].toInt() and 0xFF
        val byteLen = if ((first8 and 0x80) != 0) {
            val second8 = bytes[pos + 1].toInt() and 0xFF
            pos += 2
            ((first8 and 0x7F) shl 8) or second8
        } else {
            pos += 1
            first8
        }
        val safeLen = byteLen.coerceIn(0, (bytes.size - pos).coerceAtLeast(0))
        return String(bytes, pos, safeLen, Charsets.UTF_8)
    }

    private fun readUtf16PoolString(bytes: ByteArray, offset: Int): String {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = offset
        val first = buf.getShort(pos).toInt() and 0xFFFF
        val charLen = if ((first and 0x8000) != 0) {
            val second = buf.getShort(pos + 2).toInt() and 0xFFFF
            pos += 4
            ((first and 0x7FFF) shl 16) or second
        } else {
            pos += 2
            first
        }
        val byteLen = (charLen * 2).coerceIn(0, (bytes.size - pos).coerceAtLeast(0))
        return String(bytes, pos, byteLen, Charsets.UTF_16LE)
    }

    private fun encodeUtf16StringPool(
        strings: List<String>,
        styleCount: Int,
        styleOffsetsBytes: ByteArray,
        styleDataBytes: ByteArray
    ): ByteArray {
        val stringDataOut = ByteArrayOutputStream()
        val offsets = IntArray(strings.size)

        for (i in strings.indices) {
            offsets[i] = stringDataOut.size()
            val s = strings[i]
            val len = s.length
            if (len >= 0x8000) {
                val hi = ((len ushr 16) and 0x7FFF) or 0x8000
                val lo = len and 0xFFFF
                stringDataOut.write(hi and 0xFF)
                stringDataOut.write((hi ushr 8) and 0xFF)
                stringDataOut.write(lo and 0xFF)
                stringDataOut.write((lo ushr 8) and 0xFF)
            } else {
                stringDataOut.write(len and 0xFF)
                stringDataOut.write((len ushr 8) and 0xFF)
            }
            val utf16 = s.toByteArray(Charsets.UTF_16LE)
            stringDataOut.write(utf16)
            // 2-byte UTF-16 null terminator
            stringDataOut.write(0)
            stringDataOut.write(0)
        }

        // Pad string data so styles/chunk end aligns cleanly to 4 bytes
        while (stringDataOut.size() % 4 != 0) {
            stringDataOut.write(0)
        }

        val headerSize = 28
        val offsetsTableSize = strings.size * 4 + styleOffsetsBytes.size
        val stringsStart = headerSize + offsetsTableSize
        val rawStringsBytes = stringDataOut.toByteArray()
        val stylesStart = if (styleCount > 0 && styleDataBytes.isNotEmpty()) {
            stringsStart + rawStringsBytes.size
        } else {
            0
        }

        val unpaddedTotal = stringsStart + rawStringsBytes.size + styleDataBytes.size
        val paddingNeeded = (4 - (unpaddedTotal % 4)) % 4
        val chunkSize = unpaddedTotal + paddingNeeded

        val buf = ByteBuffer.allocate(chunkSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(CHUNK_STRING_POOL.toShort())
        buf.putShort(headerSize.toShort())
        buf.putInt(chunkSize)
        buf.putInt(strings.size)
        buf.putInt(styleCount)
        buf.putInt(0) // UTF-16LE, unsorted
        buf.putInt(stringsStart)
        buf.putInt(stylesStart)

        for (off in offsets) {
            buf.putInt(off)
        }
        if (styleOffsetsBytes.isNotEmpty()) {
            buf.put(styleOffsetsBytes)
        }
        buf.put(rawStringsBytes)
        if (styleDataBytes.isNotEmpty()) {
            buf.put(styleDataBytes)
        }
        repeat(paddingNeeded) {
            buf.put(0.toByte())
        }
        return buf.array()
    }
}
