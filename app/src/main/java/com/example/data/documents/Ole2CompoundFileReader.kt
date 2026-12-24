package com.example.data.documents

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import kotlin.math.pow

/**
 * Pure-Kotlin Microsoft Compound File Binary Format (OLE2 / MS-CFB) parser and legacy
 * Office 97-2003 document extractors for Word (.doc), Excel (.xls BIFF8), and PowerPoint (.ppt).
 *
 * Zero external native or desktop-Java dependencies (no Apache POI / java.awt crashes on Android).
 */
object Ole2CompoundFileReader {

    private val OLE2_MAGIC = byteArrayOf(
        0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(),
        0xA1.toByte(), 0xB1.toByte(), 0x1A.toByte(), 0xE1.toByte()
    )

    private const val END_OF_CHAIN = -2 // 0xFFFFFFFE
    private const val FREE_SECTOR = -1  // 0xFFFFFFFF

    private val CP1254: Charset = runCatching { Charset.forName("windows-1254") }
        .getOrElse { Charsets.ISO_8859_1 }

    fun isOle2Header(bytes: ByteArray): Boolean {
        if (bytes.size < 512) return false
        for (i in OLE2_MAGIC.indices) {
            if (bytes[i] != OLE2_MAGIC[i]) return false
        }
        return true
    }

    /**
     * Parses an OLE2 container into a map of stream names -> raw stream bytes.
     */
    fun readStreams(bytes: ByteArray): Map<String, ByteArray> {
        if (!isOle2Header(bytes)) return emptyMap()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        val sectorShift = buf.getShort(0x1E).toInt() and 0xFFFF
        val miniSectorShift = buf.getShort(0x20).toInt() and 0xFFFF
        if (sectorShift < 7 || sectorShift > 16 || miniSectorShift < 4 || miniSectorShift > sectorShift) {
            return emptyMap()
        }
        val sectorSize = 1 shl sectorShift
        val miniSectorSize = 1 shl miniSectorShift

        val firstDirSector = buf.getInt(0x30)
        val miniStreamCutoff = buf.getInt(0x38).coerceAtLeast(0)
        val firstMiniFatSector = buf.getInt(0x3C)
        val numMiniFatSectors = buf.getInt(0x40).coerceAtLeast(0)
        val firstDifatSector = buf.getInt(0x44)
        val numDifatSectors = buf.getInt(0x48).coerceAtLeast(0)

        fun sectorOffset(sectorId: Int): Int = (sectorId + 1) * sectorSize

        // 1. Collect FAT sector IDs from header DIFAT (109 entries at 0x4C) + chained DIFAT sectors
        val fatSectorIds = mutableListOf<Int>()
        for (i in 0 until 109) {
            val sid = buf.getInt(0x4C + i * 4)
            if (sid >= 0) fatSectorIds.add(sid)
        }
        var difatSec = firstDifatSector
        var difatCount = 0
        val intsPerSector = sectorSize / 4
        while (difatSec >= 0 && difatCount < numDifatSectors && difatCount < 1024) {
            val off = sectorOffset(difatSec)
            if (off < 0 || off + sectorSize > bytes.size) break
            for (i in 0 until intsPerSector - 1) {
                val sid = buf.getInt(off + i * 4)
                if (sid >= 0) fatSectorIds.add(sid)
            }
            difatSec = buf.getInt(off + (intsPerSector - 1) * 4)
            difatCount++
        }

        // 2. Build FAT table
        val fat = IntArray(fatSectorIds.size * intsPerSector) { FREE_SECTOR }
        fatSectorIds.forEachIndexed { idx, sid ->
            val off = sectorOffset(sid)
            if (off >= 0 && off + sectorSize <= bytes.size) {
                for (i in 0 until intsPerSector) {
                    fat[idx * intsPerSector + i] = buf.getInt(off + i * 4)
                }
            }
        }

        fun readChain(startSector: Int, expectedSize: Int = -1): ByteArray {
            if (startSector < 0) return ByteArray(0)
            val out = ByteArrayOutputStream()
            var cur = startSector
            val visited = HashSet<Int>()
            val limit = if (expectedSize > 0) expectedSize else Int.MAX_VALUE
            while (cur >= 0 && cur < fat.size && visited.add(cur) && out.size() < limit) {
                val off = sectorOffset(cur)
                if (off < 0 || off >= bytes.size) break
                val avail = minOf(sectorSize, bytes.size - off, limit - out.size())
                if (avail <= 0) break
                out.write(bytes, off, avail)
                val next = fat[cur]
                if (next == END_OF_CHAIN || next == FREE_SECTOR || next < 0) break
                cur = next
            }
            return out.toByteArray()
        }

        // 3. Read Directory stream
        val dirBytes = readChain(firstDirSector)
        if (dirBytes.size < 128) return emptyMap()
        val dirBuf = ByteBuffer.wrap(dirBytes).order(ByteOrder.LITTLE_ENDIAN)
        val numEntries = dirBytes.size / 128

        data class DirEntry(
            val name: String,
            val type: Int,
            val startSector: Int,
            val size: Long
        )

        val entries = mutableListOf<DirEntry>()
        for (i in 0 until numEntries) {
            val base = i * 128
            val objType = dirBytes[base + 0x42].toInt() and 0xFF
            if (objType == 0) continue
            val nameLenBytes = (dirBuf.getShort(base + 0x40).toInt() and 0xFFFF).coerceIn(0, 64)
            val rawNameLen = (nameLenBytes - 2).coerceAtLeast(0)
            val name = if (rawNameLen > 0) {
                String(dirBytes, base, rawNameLen, Charsets.UTF_16LE)
            } else {
                ""
            }
            val startSec = dirBuf.getInt(base + 0x74)
            val lowSize = dirBuf.getInt(base + 0x78).toLong() and 0xFFFFFFFFL
            val highSize = if (sectorSize >= 4096) (dirBuf.getInt(base + 0x7C).toLong() and 0xFFFFFFFFL) else 0L
            val fullSize = lowSize or (highSize shl 32)
            entries.add(DirEntry(name, objType, startSec, fullSize))
        }

        // 4. Read Root Entry MiniStream + MiniFAT (for streams < miniStreamCutoff)
        val rootEntry = entries.firstOrNull { it.type == 5 }
        val miniStream = if (rootEntry != null && rootEntry.startSector >= 0 && rootEntry.size > 0) {
            readChain(rootEntry.startSector, rootEntry.size.coerceAtMost(32L * 1024 * 1024).toInt())
        } else {
            ByteArray(0)
        }
        val miniFatBytes = if (firstMiniFatSector >= 0 && numMiniFatSectors > 0) {
            readChain(firstMiniFatSector, numMiniFatSectors * sectorSize)
        } else {
            ByteArray(0)
        }
        val miniFat = IntArray(miniFatBytes.size / 4) { i ->
            ByteBuffer.wrap(miniFatBytes, i * 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        }

        fun readMiniChain(startSector: Int, size: Int): ByteArray {
            if (startSector < 0 || size <= 0 || miniStream.isEmpty()) return ByteArray(0)
            val out = ByteArrayOutputStream(size)
            var cur = startSector
            val visited = HashSet<Int>()
            while (cur >= 0 && cur < miniFat.size && visited.add(cur) && out.size() < size) {
                val off = cur * miniSectorSize
                if (off < 0 || off >= miniStream.size) break
                val avail = minOf(miniSectorSize, miniStream.size - off, size - out.size())
                if (avail <= 0) break
                out.write(miniStream, off, avail)
                val next = miniFat[cur]
                if (next == END_OF_CHAIN || next == FREE_SECTOR || next < 0) break
                cur = next
            }
            return out.toByteArray()
        }

        val streams = LinkedHashMap<String, ByteArray>()
        entries.forEach { entry ->
            if (entry.type == 2 && entry.name.isNotBlank() && entry.size in 1L..(32L * 1024 * 1024)) {
                val sz = entry.size.toInt()
                val data = if (sz < miniStreamCutoff && miniStream.isNotEmpty() && miniFat.isNotEmpty()) {
                    readMiniChain(entry.startSector, sz)
                } else {
                    readChain(entry.startSector, sz)
                }
                streams[entry.name] = data
            }
        }
        return streams
    }

    /**
     * Extracts readable text from a legacy Microsoft Word `.doc` file.
     * Automatically handles real OLE2 MS-DOC (CLX Piece Table UTF-16LE + Windows-1254/1252),
     * as well as misnamed RTF, HTML, OOXML (.docx), or plain-text files with a `.doc` extension.
     */
    fun extractDocText(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""

        // Real-world .doc files are frequently RTF, HTML, or OOXML ZIP under the hood
        if (OfficeDocumentCodec.looksLikeZip(bytes)) {
            return runCatching { OfficeDocumentCodec.extractDocxText(bytes) }
                .getOrElse { OfficeDocumentCodec.decodeTextSmart(bytes) }
        }
        val headerProbe = String(bytes, 0, minOf(bytes.size, 256), Charsets.ISO_8859_1).trimStart()
        if (headerProbe.startsWith("{\\rtf", ignoreCase = true)) {
            return OfficeDocumentCodec.extractRtfText(bytes)
        }
        if (headerProbe.startsWith("<!doctype html", ignoreCase = true) ||
            headerProbe.startsWith("<html", ignoreCase = true) ||
            headerProbe.startsWith("MIME-Version:", ignoreCase = true)
        ) {
            return OfficeDocumentCodec.extractHtmlReadableText(OfficeDocumentCodec.decodeTextSmart(bytes))
        }

        if (!isOle2Header(bytes)) {
            return OfficeDocumentCodec.decodeTextSmart(bytes)
        }

        val streams = readStreams(bytes)
        val wordStream = streams["WordDocument"]
            ?: throw IllegalArgumentException("Geçerli bir Word (.doc) dosyası değil.")

        // Try exact MS-DOC FIB + CLX Piece Table decoding first
        val pieceText = runCatching { extractWord97PieceTableText(wordStream, streams) }.getOrNull()
        if (!pieceText.isNullOrBlank()) {
            return cleanWordControlText(pieceText)
        }

        // Fallback for Word 6/95 or non-standard FIB: scan readable Unicode/ANSI runs in WordDocument
        val fallback = extractFallbackWordStreamText(wordStream)
        if (fallback.isNotBlank()) {
            return cleanWordControlText(fallback)
        }

        throw IllegalArgumentException("Word (.doc) belgesinden metin okunamadı (parola korumalı olabilir).")
    }

    private fun extractWord97PieceTableText(
        wordStream: ByteArray,
        streams: Map<String, ByteArray>
    ): String {
        if (wordStream.size < 0x1B0) return ""
        val wb = ByteBuffer.wrap(wordStream).order(ByteOrder.LITTLE_ENDIAN)

        val wIdent = wb.getShort(0x00).toInt() and 0xFFFF
        if (wIdent != 0xA5EC && wIdent != 0xA5DC) return ""

        val flags = wb.getShort(0x0A).toInt() and 0xFFFF
        val isEncrypted = (flags and 0x0100) != 0
        if (isEncrypted) {
            throw IllegalArgumentException("Bu Word (.doc) dosyası parola korumalıdır.")
        }
        val use1Table = (flags and 0x0200) != 0
        val tableStream = (if (use1Table) streams["1Table"] else streams["0Table"])
            ?: streams["1Table"]
            ?: streams["0Table"]
            ?: return ""

        val ccpText = wb.getInt(0x4C)
        val fcClx = wb.getInt(0x01A2)
        val lcbClx = wb.getInt(0x01A6)
        if (fcClx < 0 || lcbClx <= 0 || fcClx + lcbClx > tableStream.size) {
            return ""
        }

        val tb = ByteBuffer.wrap(tableStream).order(ByteOrder.LITTLE_ENDIAN)
        var pos = fcClx
        val clxEnd = fcClx + lcbClx

        // Skip optional Prc (0x01) records until Pcdt (0x02)
        while (pos < clxEnd) {
            val clxt = tableStream[pos].toInt() and 0xFF
            if (clxt == 0x01) {
                if (pos + 3 > clxEnd) return ""
                val cbGrpprl = tb.getShort(pos + 1).toInt() and 0xFFFF
                pos += 3 + cbGrpprl
            } else if (clxt == 0x02) {
                pos += 1
                break
            } else {
                return ""
            }
        }
        if (pos + 4 > clxEnd) return ""

        val pcdtLen = tb.getInt(pos)
        pos += 4
        if (pcdtLen <= 4 || pos + pcdtLen > clxEnd) return ""

        // PlcPcd: (n + 1) CPs (4 bytes each) followed by n Pcds (8 bytes each) => 4*(n+1) + 8*n = 12*n + 4
        val nPieces = (pcdtLen - 4) / 12
        if (nPieces <= 0) return ""

        val cps = IntArray(nPieces + 1) { i -> tb.getInt(pos + i * 4) }
        val pcdBase = pos + (nPieces + 1) * 4

        val sb = StringBuilder()
        var totalCharsEmitted = 0
        val maxBodyChars = if (ccpText > 0) ccpText else Int.MAX_VALUE

        for (i in 0 until nPieces) {
            if (totalCharsEmitted >= maxBodyChars) break
            val cpStart = cps[i]
            val cpEnd = cps[i + 1]
            val charCount = (cpEnd - cpStart).coerceAtLeast(0)
            if (charCount == 0) continue

            val pcdOffset = pcdBase + i * 8
            if (pcdOffset + 8 > tableStream.size) break
            val fcRaw = tb.getInt(pcdOffset + 2)
            val isCompressed = (fcRaw and 0x40000000) != 0
            val fcActual = fcRaw and 0x3FFFFFFF

            val charsToTake = minOf(charCount, maxBodyChars - totalCharsEmitted)
            if (isCompressed) {
                val byteStart = fcActual / 2
                if (byteStart in 0 until wordStream.size) {
                    val byteLen = minOf(charsToTake, wordStream.size - byteStart)
                    sb.append(String(wordStream, byteStart, byteLen, CP1254))
                    totalCharsEmitted += byteLen
                }
            } else {
                val byteStart = fcActual
                if (byteStart in 0 until wordStream.size) {
                    val byteLen = minOf(charsToTake * 2, wordStream.size - byteStart)
                    val evenLen = byteLen - (byteLen % 2)
                    if (evenLen > 0) {
                        sb.append(String(wordStream, byteStart, evenLen, Charsets.UTF_16LE))
                        totalCharsEmitted += evenLen / 2
                    }
                }
            }
        }
        return sb.toString()
    }

    private fun cleanWordControlText(raw: String): String {
        val sb = StringBuilder(raw.length)
        var fieldDepth = 0
        var inFieldCode = false
        var prevWasCellSep = false

        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            when (ch.code) {
                0x13 -> { // Field begin
                    fieldDepth++
                    inFieldCode = true
                }
                0x14 -> { // Field separator -> visible display result follows
                    inFieldCode = false
                }
                0x15 -> { // Field end
                    fieldDepth = (fieldDepth - 1).coerceAtLeast(0)
                    if (fieldDepth == 0) inFieldCode = false
                }
                else -> if (!inFieldCode) {
                    when (ch.code) {
                        0x0D -> {
                            sb.append('\n')
                            prevWasCellSep = false
                        }
                        0x0B, 0x0C -> {
                            sb.append('\n')
                            prevWasCellSep = false
                        }
                        0x07 -> { // Table cell / row end
                            if (prevWasCellSep) {
                                sb.append('\n')
                                prevWasCellSep = false
                            } else {
                                sb.append("  |  ")
                                prevWasCellSep = true
                            }
                        }
                        0x09 -> {
                            sb.append('\t')
                            prevWasCellSep = false
                        }
                        0x01, 0x02, 0x05, 0x08, 0x1E, 0x1F -> Unit // Special object/footnote/hyphen anchors
                        else -> {
                            if (ch.code >= 0x20 || ch == '\n') {
                                sb.append(ch)
                                prevWasCellSep = false
                            }
                        }
                    }
                }
            }
            i++
        }
        return sb.toString()
            .replace(Regex("  \\|  \\n"), "\n")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }

    private fun extractFallbackWordStreamText(wordStream: ByteArray): String {
        if (wordStream.size <= 512) return ""
        val sb = StringBuilder()
        var i = 512
        val current = StringBuilder()
        while (i < wordStream.size) {
            val b = wordStream[i].toInt() and 0xFF
            if ((b in 0x20..0x7E) || b == 0x0D || b == 0x0A || b == 0x09) {
                current.append(if (b == 0x0D) '\n' else b.toChar())
            } else {
                if (current.length >= 12) {
                    sb.append(current).append('\n')
                }
                current.setLength(0)
            }
            i++
        }
        if (current.length >= 12) sb.append(current)
        return sb.toString().trim()
    }

    /**
     * Parses legacy Microsoft Excel `.xls` (BIFF8 OLE2) into named [SpreadsheetSheet]s.
     */
    fun parseXlsSheets(bytes: ByteArray, maxRowsPerSheet: Int = 500): List<SpreadsheetSheet> {
        if (bytes.isEmpty()) return emptyList()
        if (OfficeDocumentCodec.looksLikeZip(bytes)) {
            return OfficeDocumentCodec.parseXlsxSheets(bytes, maxRowsPerSheet)
        }
        if (!isOle2Header(bytes)) {
            val text = OfficeDocumentCodec.decodeTextSmart(bytes)
            val sheet = OfficeDocumentCodec.parseDelimitedTable(text, "Sayfa 1")
            return if (sheet.rows.isNotEmpty()) listOf(sheet) else emptyList()
        }

        val streams = readStreams(bytes)
        val wbBytes = streams["Workbook"] ?: streams["Book"]
            ?: throw IllegalArgumentException("Geçerli bir Excel (.xls) çalışma kitabı bulunamadı.")
        val bb = ByteBuffer.wrap(wbBytes).order(ByteOrder.LITTLE_ENDIAN)

        val sharedStrings = mutableListOf<String>()
        val sheetInfos = mutableListOf<Pair<String, Int>>() // name -> bofOffset

        // Pass 1: Read workbook globals (BOUNDSHEET + SST)
        var pos = 0
        while (pos + 4 <= wbBytes.size) {
            val recId = bb.getShort(pos).toInt() and 0xFFFF
            val recLen = bb.getShort(pos + 2).toInt() and 0xFFFF
            val dataStart = pos + 4
            if (dataStart + recLen > wbBytes.size) break

            when (recId) {
                0x0085 -> { // BOUNDSHEET
                    if (recLen >= 8) {
                        val bofOffset = bb.getInt(dataStart)
                        val nameLen = wbBytes[dataStart + 6].toInt() and 0xFF
                        val flags = wbBytes[dataStart + 7].toInt() and 0xFF
                        val isUtf16 = (flags and 0x01) != 0
                        val nameStart = dataStart + 8
                        val name = if (isUtf16 && nameStart + nameLen * 2 <= dataStart + recLen) {
                            String(wbBytes, nameStart, nameLen * 2, Charsets.UTF_16LE)
                        } else if (!isUtf16 && nameStart + nameLen <= dataStart + recLen) {
                            String(wbBytes, nameStart, nameLen, CP1254)
                        } else {
                            "Sayfa ${sheetInfos.size + 1}"
                        }
                        sheetInfos.add(name to bofOffset)
                    }
                }
                0x00FC -> { // SST (Shared String Table) + following CONTINUE (0x003C) records
                    val (parsed, nextPos) = parseBiff8Sst(wbBytes, bb, pos)
                    sharedStrings.addAll(parsed)
                    pos = nextPos
                    continue
                }
                0x000A -> { // EOF of workbook globals
                    break
                }
            }
            pos = dataStart + recLen
        }

        // Pass 2: Parse each worksheet at its BOF offset
        val sheets = mutableListOf<SpreadsheetSheet>()
        sheetInfos.forEachIndexed { idx, (sheetName, bofOffset) ->
            if (bofOffset < 0 || bofOffset + 4 > wbBytes.size) return@forEachIndexed
            val rowMap = sortedMapOf<Int, MutableMap<Int, String>>()
            var p = bofOffset
            var lastFormulaCell: Pair<Int, Int>? = null

            while (p + 4 <= wbBytes.size) {
                val recId = bb.getShort(p).toInt() and 0xFFFF
                val recLen = bb.getShort(p + 2).toInt() and 0xFFFF
                val d = p + 4
                if (d + recLen > wbBytes.size) break

                when (recId) {
                    0x000A -> break // Sheet EOF
                    0x00FD -> { // LABELSST
                        if (recLen >= 10) {
                            val r = bb.getShort(d).toInt() and 0xFFFF
                            val c = bb.getShort(d + 2).toInt() and 0xFFFF
                            val sstIdx = bb.getInt(d + 6)
                            if (r < maxRowsPerSheet && c < 64) {
                                rowMap.getOrPut(r) { hashMapOf() }[c] = sharedStrings.getOrElse(sstIdx) { "" }
                            }
                        }
                    }
                    0x0204 -> { // LABEL
                        if (recLen >= 8) {
                            val r = bb.getShort(d).toInt() and 0xFFFF
                            val c = bb.getShort(d + 2).toInt() and 0xFFFF
                            val strLen = bb.getShort(d + 6).toInt() and 0xFFFF
                            if (r < maxRowsPerSheet && c < 64 && d + 9 <= d + recLen) {
                                val flags = wbBytes[d + 8].toInt() and 0xFF
                                val isUtf16 = (flags and 0x01) != 0
                                val text = if (isUtf16 && d + 9 + strLen * 2 <= d + recLen) {
                                    String(wbBytes, d + 9, strLen * 2, Charsets.UTF_16LE)
                                } else if (!isUtf16 && d + 9 + strLen <= d + recLen) {
                                    String(wbBytes, d + 9, strLen, CP1254)
                                } else ""
                                rowMap.getOrPut(r) { hashMapOf() }[c] = text
                            }
                        }
                    }
                    0x0203 -> { // NUMBER (IEEE 754 double)
                        if (recLen >= 14) {
                            val r = bb.getShort(d).toInt() and 0xFFFF
                            val c = bb.getShort(d + 2).toInt() and 0xFFFF
                            val num = bb.getDouble(d + 6)
                            if (r < maxRowsPerSheet && c < 64) {
                                rowMap.getOrPut(r) { hashMapOf() }[c] = formatExcelNumber(num)
                            }
                        }
                    }
                    0x027E -> { // RK
                        if (recLen >= 10) {
                            val r = bb.getShort(d).toInt() and 0xFFFF
                            val c = bb.getShort(d + 2).toInt() and 0xFFFF
                            val rk = bb.getInt(d + 6)
                            if (r < maxRowsPerSheet && c < 64) {
                                rowMap.getOrPut(r) { hashMapOf() }[c] = formatExcelNumber(decodeRk(rk))
                            }
                        }
                    }
                    0x00BD -> { // MULRK
                        if (recLen >= 10) {
                            val r = bb.getShort(d).toInt() and 0xFFFF
                            val firstCol = bb.getShort(d + 2).toInt() and 0xFFFF
                            val lastCol = bb.getShort(d + recLen - 2).toInt() and 0xFFFF
                            val count = (lastCol - firstCol + 1).coerceAtLeast(0)
                            if (r < maxRowsPerSheet) {
                                for (k in 0 until count) {
                                    val rkPos = d + 4 + k * 6 + 2
                                    if (rkPos + 4 <= d + recLen - 2 && firstCol + k < 64) {
                                        val rk = bb.getInt(rkPos)
                                        rowMap.getOrPut(r) { hashMapOf() }[firstCol + k] =
                                            formatExcelNumber(decodeRk(rk))
                                    }
                                }
                            }
                        }
                    }
                    0x0205 -> { // BOOLERR
                        if (recLen >= 8) {
                            val r = bb.getShort(d).toInt() and 0xFFFF
                            val c = bb.getShort(d + 2).toInt() and 0xFFFF
                            val valByte = wbBytes[d + 6].toInt() and 0xFF
                            val isErr = wbBytes[d + 7].toInt() != 0
                            if (r < maxRowsPerSheet && c < 64) {
                                rowMap.getOrPut(r) { hashMapOf() }[c] =
                                    if (isErr) "#ERR" else if (valByte != 0) "TRUE" else "FALSE"
                            }
                        }
                    }
                    0x0006 -> { // FORMULA cached value
                        if (recLen >= 14) {
                            val r = bb.getShort(d).toInt() and 0xFFFF
                            val c = bb.getShort(d + 2).toInt() and 0xFFFF
                            val b6 = wbBytes[d + 12].toInt() and 0xFF
                            val b7 = wbBytes[d + 13].toInt() and 0xFF
                            if (b6 == 0xFF && b7 == 0xFF) {
                                val kind = wbBytes[d + 6].toInt() and 0xFF
                                if (kind == 0) {
                                    lastFormulaCell = r to c
                                } else if (kind == 1 && r < maxRowsPerSheet && c < 64) {
                                    rowMap.getOrPut(r) { hashMapOf() }[c] =
                                        if (wbBytes[d + 8].toInt() != 0) "TRUE" else "FALSE"
                                }
                            } else if (r < maxRowsPerSheet && c < 64) {
                                rowMap.getOrPut(r) { hashMapOf() }[c] = formatExcelNumber(bb.getDouble(d + 6))
                            }
                        }
                    }
                    0x0207 -> { // STRING result following FORMULA
                        val target = lastFormulaCell
                        if (target != null && recLen >= 3) {
                            val strLen = bb.getShort(d).toInt() and 0xFFFF
                            val flags = wbBytes[d + 2].toInt() and 0xFF
                            val isUtf16 = (flags and 0x01) != 0
                            val text = if (isUtf16 && d + 3 + strLen * 2 <= d + recLen) {
                                String(wbBytes, d + 3, strLen * 2, Charsets.UTF_16LE)
                            } else if (!isUtf16 && d + 3 + strLen <= d + recLen) {
                                String(wbBytes, d + 3, strLen, CP1254)
                            } else ""
                            if (target.first < maxRowsPerSheet && target.second < 64) {
                                rowMap.getOrPut(target.first) { hashMapOf() }[target.second] = text
                            }
                        }
                        lastFormulaCell = null
                    }
                    else -> lastFormulaCell = null
                }
                p = d + recLen
            }

            val rows = rowMap.values.map { cols ->
                val maxC = cols.keys.maxOrNull() ?: -1
                if (maxC < 0) emptyList()
                else List(maxC + 1) { colIdx -> cols[colIdx].orEmpty() }
            }.filter { row -> row.any { it.isNotBlank() } }

            sheets.add(SpreadsheetSheet(name = sheetName.ifBlank { "Sayfa ${idx + 1}" }, rows = rows))
        }
        return sheets
    }

    private fun parseBiff8Sst(
        wbBytes: ByteArray,
        bb: ByteBuffer,
        sstPos: Int
    ): Pair<List<String>, Int> {
        val sstLen = bb.getShort(sstPos + 2).toInt() and 0xFFFF
        val uniqueCount = if (sstLen >= 8) bb.getInt(sstPos + 8) else 0
        if (uniqueCount <= 0 || uniqueCount > 200_000) {
            return emptyList<String>() to (sstPos + 4 + sstLen)
        }

        // Gather SST payload + any immediately following CONTINUE (0x003C) records as segments
        val segments = mutableListOf<Pair<Int, Int>>() // (startOffset, endOffset)
        segments.add((sstPos + 12) to (sstPos + 4 + sstLen))
        var nextPos = sstPos + 4 + sstLen
        while (nextPos + 4 <= wbBytes.size) {
            val nextId = bb.getShort(nextPos).toInt() and 0xFFFF
            val nextLen = bb.getShort(nextPos + 2).toInt() and 0xFFFF
            if (nextId != 0x003C || nextPos + 4 + nextLen > wbBytes.size) break
            segments.add((nextPos + 4) to (nextPos + 4 + nextLen))
            nextPos += 4 + nextLen
        }

        var segIdx = 0
        var segOff = segments[0].first

        fun ensureSegment(): Boolean {
            while (segIdx < segments.size && segOff >= segments[segIdx].second) {
                segIdx++
                if (segIdx < segments.size) segOff = segments[segIdx].first
            }
            return segIdx < segments.size
        }

        fun readByte(): Int {
            if (!ensureSegment()) return -1
            return wbBytes[segOff++].toInt() and 0xFF
        }

        fun readUShort(): Int {
            val b0 = readByte()
            val b1 = readByte()
            if (b0 < 0 || b1 < 0) return -1
            return b0 or (b1 shl 8)
        }

        fun readInt(): Int {
            val b0 = readByte()
            val b1 = readByte()
            val b2 = readByte()
            val b3 = readByte()
            if (b3 < 0) return -1
            return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
        }

        fun skipBytes(count: Int) {
            var remaining = count
            while (remaining > 0 && ensureSegment()) {
                val avail = segments[segIdx].second - segOff
                val step = minOf(remaining, avail)
                segOff += step
                remaining -= step
            }
        }

        val strings = ArrayList<String>(minOf(uniqueCount, 4096))
        for (i in 0 until uniqueCount) {
            val charCount = readUShort()
            val flags = readByte()
            if (charCount < 0 || flags < 0) break
            var isUtf16 = (flags and 0x01) != 0
            val hasExtended = (flags and 0x04) != 0
            val hasRichText = (flags and 0x08) != 0
            val richRuns = if (hasRichText) readUShort().coerceAtLeast(0) else 0
            val extLen = if (hasExtended) readInt().coerceAtLeast(0) else 0

            val sb = StringBuilder(charCount)
            var charsLeft = charCount
            while (charsLeft > 0 && ensureSegment()) {
                val availBytes = segments[segIdx].second - segOff
                val bytesPerChar = if (isUtf16) 2 else 1
                val availChars = availBytes / bytesPerChar
                if (availChars <= 0) {
                    segIdx++
                    if (segIdx < segments.size) {
                        segOff = segments[segIdx].first
                        // CONTINUE boundary has 1-byte compression flag for split string
                        if (segOff < segments[segIdx].second) {
                            val contFlag = wbBytes[segOff++].toInt() and 0xFF
                            isUtf16 = (contFlag and 0x01) != 0
                        }
                    }
                    continue
                }
                val take = minOf(charsLeft, availChars)
                if (isUtf16) {
                    sb.append(String(wbBytes, segOff, take * 2, Charsets.UTF_16LE))
                    segOff += take * 2
                } else {
                    sb.append(String(wbBytes, segOff, take, CP1254))
                    segOff += take
                }
                charsLeft -= take
                if (charsLeft > 0 && segOff >= segments[segIdx].second) {
                    segIdx++
                    if (segIdx < segments.size) {
                        segOff = segments[segIdx].first
                        if (segOff < segments[segIdx].second) {
                            val contFlag = wbBytes[segOff++].toInt() and 0xFF
                            isUtf16 = (contFlag and 0x01) != 0
                        }
                    }
                }
            }
            if (richRuns > 0) skipBytes(richRuns * 4)
            if (extLen > 0) skipBytes(extLen)
            strings.add(sb.toString())
        }
        return strings to nextPos
    }

    private fun decodeRk(rk: Int): Double {
        val isInt = (rk and 0x02) != 0
        val div100 = (rk and 0x01) != 0
        val raw = if (isInt) {
            (rk shr 2).toDouble()
        } else {
            val bits = (rk and 0xFFFFFFFC.toInt()).toLong() shl 32
            java.lang.Double.longBitsToDouble(bits)
        }
        return if (div100) raw / 100.0 else raw
    }

    private fun formatExcelNumber(value: Double): String {
        if (value.isNaN() || value.isInfinite()) return ""
        val asLong = value.toLong()
        return if (value == asLong.toDouble() && kotlin.math.abs(value) < 1e15) {
            asLong.toString()
        } else {
            val rounded = kotlin.math.round(value * 10000.0) / 10000.0
            rounded.toString()
        }
    }

    /**
     * Parses legacy Microsoft PowerPoint `.ppt` (OLE2) into ordered [PresentationSlide]s.
     */
    fun parsePptSlides(bytes: ByteArray): List<PresentationSlide> {
        if (bytes.isEmpty()) return emptyList()
        if (OfficeDocumentCodec.looksLikeZip(bytes)) {
            return OfficeDocumentCodec.parsePptxSlides(bytes)
        }
        if (!isOle2Header(bytes)) return emptyList()

        val streams = readStreams(bytes)
        val pptStream = streams["PowerPoint Document"]
            ?: throw IllegalArgumentException("Geçerli bir PowerPoint (.ppt) dosyası bulunamadı.")
        val bb = ByteBuffer.wrap(pptStream).order(ByteOrder.LITTLE_ENDIAN)

        val slides = mutableListOf<MutableList<String>>()
        val looseTexts = mutableListOf<String>()

        fun walkRecords(start: Int, end: Int, currentSlide: MutableList<String>?) {
            var pos = start
            while (pos + 8 <= end) {
                val verInst = bb.getShort(pos).toInt() and 0xFFFF
                val recVer = verInst and 0x000F
                val recType = bb.getShort(pos + 2).toInt() and 0xFFFF
                val recLen = bb.getInt(pos + 4)
                val bodyStart = pos + 8
                if (recLen < 0 || bodyStart + recLen > end) break

                when {
                    recType == 0x03EE && recVer == 0x000F -> { // Slide Container
                        val slideList = mutableListOf<String>()
                        walkRecords(bodyStart, bodyStart + recLen, slideList)
                        if (slideList.isNotEmpty()) {
                            slides.add(slideList)
                        }
                    }
                    recVer == 0x000F -> { // Other Container -> recurse
                        walkRecords(bodyStart, bodyStart + recLen, currentSlide)
                    }
                    recType == 0x0FA0 && recLen > 0 -> { // TextCharsAtom (UTF-16LE)
                        val text = String(pptStream, bodyStart, recLen - (recLen % 2), Charsets.UTF_16LE)
                            .replace('\r', '\n')
                            .trim()
                        if (text.isNotEmpty()) {
                            (currentSlide ?: looseTexts).add(text)
                        }
                    }
                    recType == 0x0FA8 && recLen > 0 -> { // TextBytesAtom (8-bit ANSI/CP1254)
                        val text = String(pptStream, bodyStart, recLen, CP1254)
                            .replace('\r', '\n')
                            .trim()
                        if (text.isNotEmpty()) {
                            (currentSlide ?: looseTexts).add(text)
                        }
                    }
                }
                pos = bodyStart + recLen
            }
        }

        walkRecords(0, pptStream.size, null)

        val finalSlides = if (slides.isNotEmpty()) {
            slides.mapIndexed { idx, paras ->
                PresentationSlide(number = idx + 1, paragraphs = paras)
            }
        } else if (looseTexts.isNotEmpty()) {
            listOf(PresentationSlide(number = 1, paragraphs = looseTexts))
        } else {
            emptyList()
        }
        return finalSlides
    }
}
