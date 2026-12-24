package com.example.data.documents

import com.example.data.model.DocumentKind
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class SpreadsheetSheet(
    val name: String,
    val rows: List<List<String>>
)

data class PresentationSlide(
    val number: Int,
    val paragraphs: List<String>
)

/**
 * Pure-Kotlin built-in document codec supporting:
 * - OOXML: Word (.docx/.docm/.dotx), Excel (.xlsx/.xlsm), PowerPoint (.pptx)
 * - Legacy MS Office OLE2: Word (.doc), Excel (.xls), PowerPoint (.ppt) via [Ole2CompoundFileReader]
 * - Rich Text Format (.rtf) with Turkish Windows-1254 & Unicode escapes
 * - OpenDocument: Writer (.odt), Calc (.ods), Impress (.odp)
 * - E-Book: EPUB (.epub)
 * - CSV / TSV structured tables, HTML clean reading view, and smart UTF-8/UTF-16/Turkish charset detection.
 */
object OfficeDocumentCodec {

    private val CP1254: Charset = runCatching { Charset.forName("windows-1254") }
        .getOrElse { Charsets.ISO_8859_1 }

    private fun newXmlParser(): XmlPullParser {
        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = true
        return factory.newPullParser()
    }

    fun looksLikeZip(bytes: ByteArray): Boolean {
        return bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            (bytes[2] == 0x03.toByte() || bytes[2] == 0x05.toByte())
    }

    fun looksLikePdf(bytes: ByteArray): Boolean {
        if (bytes.size < 5) return false
        val scanLimit = minOf(bytes.size - 5, 1024)
        for (i in 0..scanLimit) {
            if (bytes[i] == '%'.code.toByte() &&
                bytes[i + 1] == 'P'.code.toByte() &&
                bytes[i + 2] == 'D'.code.toByte() &&
                bytes[i + 3] == 'F'.code.toByte() &&
                bytes[i + 4] == '-'.code.toByte()
            ) {
                return true
            }
        }
        return false
    }

    /**
     * Sniffs file magic bytes when extension/MIME was missing or ambiguous (e.g., encrypted vault files).
     */
    fun sniffDocumentKind(bytes: ByteArray, fallback: DocumentKind): DocumentKind {
        if (bytes.isEmpty()) return fallback
        val probe = String(bytes, 0, minOf(bytes.size, 64), Charsets.ISO_8859_1).trimStart()
        if (fallback == DocumentKind.DOC) {
            if (probe.startsWith("{\\rtf", ignoreCase = true)) return DocumentKind.RTF
            if (looksLikePdf(bytes)) return DocumentKind.PDF
            if (looksLikeZip(bytes)) {
                val entries = runCatching { unzipEntries(bytes) }.getOrDefault(emptyMap())
                if (entries.containsKey("word/document.xml")) return DocumentKind.DOCX
            }
            return fallback
        }
        if (fallback != DocumentKind.OTHER) return fallback
        if (looksLikePdf(bytes)) return DocumentKind.PDF
        if (probe.startsWith("{\\rtf", ignoreCase = true)) return DocumentKind.RTF
        if (Ole2CompoundFileReader.isOle2Header(bytes)) {
            val streams = runCatching { Ole2CompoundFileReader.readStreams(bytes) }.getOrDefault(emptyMap())
            return when {
                streams.containsKey("WordDocument") -> DocumentKind.DOC
                streams.containsKey("Workbook") || streams.containsKey("Book") -> DocumentKind.XLSX
                streams.containsKey("PowerPoint Document") -> DocumentKind.PPTX
                else -> fallback
            }
        }
        if (looksLikeZip(bytes)) {
            val entries = runCatching { unzipEntries(bytes) }.getOrDefault(emptyMap())
            return when {
                entries.containsKey("word/document.xml") -> DocumentKind.DOCX
                entries.containsKey("xl/workbook.xml") -> DocumentKind.XLSX
                entries.keys.any { it.startsWith("ppt/slides/slide") } -> DocumentKind.PPTX
                entries.containsKey("META-INF/container.xml") -> DocumentKind.EPUB
                entries.containsKey("content.xml") -> {
                    val mime = entries["mimetype"]?.let { String(it, Charsets.UTF_8).trim() }.orEmpty()
                    when {
                        mime.contains("spreadsheet") -> DocumentKind.XLSX
                        mime.contains("presentation") -> DocumentKind.PPTX
                        else -> DocumentKind.ODT
                    }
                }
                else -> fallback
            }
        }
        // Check if mostly printable UTF-8/Turkish text
        val sampleLen = minOf(bytes.size, 1024)
        var nonTextCount = 0
        for (i in 0 until sampleLen) {
            val b = bytes[i].toInt() and 0xFF
            if (b == 0) return fallback
            if (b < 0x09 || (b in 0x0E..0x1F && b != 0x1B)) nonTextCount++
        }
        if (nonTextCount == 0) return DocumentKind.TEXT
        return fallback
    }

    /**
     * Decodes plain text smartly: handles UTF-8 BOM, UTF-16LE/BE BOM, strict UTF-8,
     * and falls back automatically to Turkish Windows-1254 if invalid UTF-8 bytes are found.
     */
    fun decodeTextSmart(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        return try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: Exception) {
            String(bytes, CP1254)
        }
    }

    /**
     * Extracts readable plain text (paragraph & table separated) from a `.docx` file.
     * Gracefully falls back if a `.docx` file actually contains legacy OLE2 `.doc` or RTF.
     */
    fun extractDocxText(docxBytes: ByteArray): String {
        if (Ole2CompoundFileReader.isOle2Header(docxBytes)) {
            return Ole2CompoundFileReader.extractDocText(docxBytes)
        }
        val entries = unzipEntries(docxBytes)
        val docXml = entries["word/document.xml"]
            ?: throw IllegalArgumentException("Geçerli bir Word (.docx) dosyası değil.")
        return parseWordDocumentXml(String(docXml, Charsets.UTF_8))
    }

    /**
     * Extracts readable text from a legacy Microsoft Word `.doc` file.
     */
    fun extractDocText(docBytes: ByteArray): String = Ole2CompoundFileReader.extractDocText(docBytes)

    /**
     * Extracts readable text from a Rich Text Format (`.rtf`) file, handling Turkish Windows-1254
     * and Unicode escapes while skipping metadata/font/color/image groups.
     */
    fun extractRtfText(rtfBytes: ByteArray): String {
        val raw = String(rtfBytes, Charsets.ISO_8859_1)
        if (!raw.trimStart().startsWith("{\\rtf", ignoreCase = true)) {
            return decodeTextSmart(rtfBytes)
        }
        var activeCharset = CP1254
        var ucSkip = 1
        val out = StringBuilder(raw.length / 2)

        data class GroupState(val skip: Boolean, val uc: Int)
        val stack = ArrayDeque<GroupState>()
        var skipCurrent = false

        val ignorableDestinations = setOf(
            "fonttbl", "colortbl", "stylesheet", "info", "pict", "object",
            "header", "footer", "headerl", "headerr", "headerf", "footerl", "footerr", "footerf",
            "listtable", "listoverridetable", "revtbl", "rsidtbl", "generator",
            "themedata", "colorschememapping", "latentstyles", "datastore", "xmlnstbl"
        )

        var i = 0
        val n = raw.length
        while (i < n) {
            val ch = raw[i]
            when (ch) {
                '{' -> {
                    stack.addLast(GroupState(skipCurrent, ucSkip))
                    i++
                }
                '}' -> {
                    val prev = stack.removeLastOrNull()
                    if (prev != null) {
                        skipCurrent = prev.skip
                        ucSkip = prev.uc
                    }
                    i++
                }
                '\\' -> {
                    i++
                    if (i >= n) break
                    val next = raw[i]
                    when {
                        next == '\\' || next == '{' || next == '}' -> {
                            if (!skipCurrent) out.append(next)
                            i++
                        }
                        next == '~' -> {
                            if (!skipCurrent) out.append(' ')
                            i++
                        }
                        next == '_' -> {
                            if (!skipCurrent) out.append('-')
                            i++
                        }
                        next == '-' -> i++
                        next == '\r' || next == '\n' -> {
                            if (!skipCurrent) out.append('\n')
                            i++
                        }
                        next == '*' -> {
                            skipCurrent = true
                            i++
                        }
                        next == '\'' -> {
                            // Hex escape \'xx (may be chained for multibyte or single byte in activeCharset)
                            if (i + 2 < n) {
                                val hexBytes = ByteArrayOutputStream()
                                var p = i
                                while (p + 2 < n && raw[p] == '\'' &&
                                    raw[p + 1].digitToIntOrNull(16) != null &&
                                    raw[p + 2].digitToIntOrNull(16) != null
                                ) {
                                    val bVal = (raw[p + 1].digitToInt(16) shl 4) or raw[p + 2].digitToInt(16)
                                    hexBytes.write(bVal)
                                    p += 3
                                    if (p < n && raw[p] == '\\' && p + 1 < n && raw[p + 1] == '\'') {
                                        p++ // continue contiguous \'xx chain
                                    } else {
                                        break
                                    }
                                }
                                if (!skipCurrent && hexBytes.size() > 0) {
                                    out.append(String(hexBytes.toByteArray(), activeCharset))
                                }
                                i = p
                            } else {
                                i++
                            }
                        }
                        next.isLetter() -> {
                            val wordStart = i
                            while (i < n && raw[i].isLetter()) i++
                            val word = raw.substring(wordStart, i)
                            var sign = 1
                            var hasParam = false
                            var param = 0
                            if (i < n && raw[i] == '-') {
                                sign = -1
                                i++
                            }
                            val numStart = i
                            while (i < n && raw[i].isDigit()) {
                                param = param * 10 + (raw[i] - '0')
                                i++
                            }
                            if (i > numStart) {
                                hasParam = true
                                param *= sign
                            }
                            if (i < n && raw[i] == ' ') i++ // delimiter space

                            when (word) {
                                in ignorableDestinations -> skipCurrent = true
                                "ansicpg" -> if (hasParam) {
                                    activeCharset = runCatching { Charset.forName("windows-$param") }
                                        .getOrDefault(CP1254)
                                }
                                "uc" -> if (hasParam) ucSkip = param.coerceAtLeast(0)
                                "u" -> if (hasParam) {
                                    val codePoint = if (param < 0) param + 65536 else param
                                    if (!skipCurrent && codePoint in 1..0xFFFF) {
                                        out.append(codePoint.toChar())
                                    }
                                    // Skip ucSkip fallback characters (or \'xx hex escapes)
                                    var skipped = 0
                                    while (skipped < ucSkip && i < n) {
                                        if (raw[i] == '\\' && i + 3 < n && raw[i + 1] == '\'') {
                                            i += 4
                                        } else if (raw[i] == '{' || raw[i] == '}') {
                                            break
                                        } else {
                                            i++
                                        }
                                        skipped++
                                    }
                                }
                                "par", "line" -> if (!skipCurrent) out.append('\n')
                                "tab" -> if (!skipCurrent) out.append('\t')
                                "cell" -> if (!skipCurrent) out.append("  |  ")
                                "row" -> if (!skipCurrent) out.append('\n')
                                "emdash" -> if (!skipCurrent) out.append('—')
                                "endash" -> if (!skipCurrent) out.append('–')
                                "lquote" -> if (!skipCurrent) out.append('‘')
                                "rquote" -> if (!skipCurrent) out.append('’')
                                "ldblquote" -> if (!skipCurrent) out.append('“')
                                "rdblquote" -> if (!skipCurrent) out.append('”')
                                "bullet" -> if (!skipCurrent) out.append("• ")
                            }
                        }
                        else -> i++
                    }
                }
                '\r', '\n' -> i++
                else -> {
                    if (!skipCurrent) out.append(ch)
                    i++
                }
            }
        }
        return out.toString().replace(Regex("\\n{3,}"), "\n\n").trim()
    }

    /**
     * Extracts readable text from an OpenDocument Writer (`.odt`) file.
     */
    fun extractOdtText(odtBytes: ByteArray): String {
        val entries = unzipEntries(odtBytes)
        val contentXml = entries["content.xml"]
            ?: throw IllegalArgumentException("Geçerli bir OpenDocument (.odt) dosyası değil.")
        val parser = newXmlParser()
        parser.setInput(StringReader(String(contentXml, Charsets.UTF_8)))
        val paragraphs = mutableListOf<String>()
        var current: StringBuilder? = null
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "p", "h" -> current = StringBuilder()
                        "tab" -> current?.append('\t')
                        "line-break" -> current?.append('\n')
                        "s" -> {
                            val count = parser.getAttributeValue(null, "c")?.toIntOrNull()?.coerceIn(1, 16) ?: 1
                            repeat(count) { current?.append(' ') }
                        }
                    }
                }
                XmlPullParser.TEXT -> {
                    current?.append(parser.text.orEmpty())
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "p" || parser.name == "h") {
                        current?.let { paragraphs.add(it.toString()) }
                        current = null
                    }
                }
            }
            event = parser.next()
        }
        return paragraphs.joinToString("\n").trim()
    }

    /**
     * Parses an OpenDocument Spreadsheet (`.ods`) file into [SpreadsheetSheet]s.
     */
    fun parseOdsSheets(odsBytes: ByteArray, maxRowsPerSheet: Int = 500): List<SpreadsheetSheet> {
        val entries = unzipEntries(odsBytes)
        val contentXml = entries["content.xml"]
            ?: throw IllegalArgumentException("Geçerli bir OpenDocument Tablo (.ods) dosyası değil.")
        val parser = newXmlParser()
        parser.setInput(StringReader(String(contentXml, Charsets.UTF_8)))

        val sheets = mutableListOf<SpreadsheetSheet>()
        var sheetName: String? = null
        var sheetRows: MutableList<List<String>>? = null
        var currentRow: MutableList<String>? = null
        var cellText: StringBuilder? = null
        var cellRepeat = 1

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "table" -> {
                        sheetName = parser.getAttributeValue(null, "name") ?: "Sayfa ${sheets.size + 1}"
                        sheetRows = mutableListOf()
                    }
                    "table-row" -> {
                        if ((sheetRows?.size ?: 0) < maxRowsPerSheet) {
                            currentRow = mutableListOf()
                        }
                    }
                    "table-cell" -> {
                        cellRepeat = parser.getAttributeValue(null, "number-columns-repeated")
                            ?.toIntOrNull()?.coerceIn(1, 32) ?: 1
                        cellText = StringBuilder()
                    }
                }
                XmlPullParser.TEXT -> {
                    cellText?.append(parser.text.orEmpty())
                }
                XmlPullParser.END_TAG -> when (parser.name) {
                    "table-cell" -> {
                        val row = currentRow
                        val txt = cellText?.toString()?.trim().orEmpty()
                        if (row != null) {
                            repeat(cellRepeat) {
                                if (row.size < 64) row.add(txt)
                            }
                        }
                        cellText = null
                    }
                    "table-row" -> {
                        currentRow?.let { row ->
                            if (row.any { it.isNotBlank() }) {
                                sheetRows?.add(row)
                            }
                        }
                        currentRow = null
                    }
                    "table" -> {
                        val rows = sheetRows.orEmpty()
                        sheets.add(SpreadsheetSheet(name = sheetName ?: "Sayfa ${sheets.size + 1}", rows = rows))
                        sheetName = null
                        sheetRows = null
                    }
                }
            }
            event = parser.next()
        }
        return sheets
    }

    /**
     * Parses an OpenDocument Presentation (`.odp`) file into ordered [PresentationSlide]s.
     */
    fun parseOdpSlides(odpBytes: ByteArray): List<PresentationSlide> {
        val entries = unzipEntries(odpBytes)
        val contentXml = entries["content.xml"]
            ?: throw IllegalArgumentException("Geçerli bir OpenDocument Sunum (.odp) dosyası değil.")
        val parser = newXmlParser()
        parser.setInput(StringReader(String(contentXml, Charsets.UTF_8)))

        val slides = mutableListOf<PresentationSlide>()
        var currentParas: MutableList<String>? = null
        var currentText: StringBuilder? = null

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "page" -> currentParas = mutableListOf()
                    "p", "h" -> if (currentParas != null) currentText = StringBuilder()
                }
                XmlPullParser.TEXT -> currentText?.append(parser.text.orEmpty())
                XmlPullParser.END_TAG -> when (parser.name) {
                    "p", "h" -> {
                        val t = currentText?.toString()?.trim().orEmpty()
                        if (t.isNotEmpty()) currentParas?.add(t)
                        currentText = null
                    }
                    "page" -> {
                        currentParas?.let {
                            slides.add(PresentationSlide(number = slides.size + 1, paragraphs = it))
                        }
                        currentParas = null
                    }
                }
            }
            event = parser.next()
        }
        return slides
    }

    /**
     * Extracts readable chapter text from an EPUB (`.epub`) e-book ZIP archive.
     */
    fun extractEpubText(epubBytes: ByteArray): String {
        val entries = unzipEntries(epubBytes)
        val containerXml = entries["META-INF/container.xml"]?.let { String(it, Charsets.UTF_8) }
        val opfPath = containerXml?.let {
            Regex("""full-path\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(it)?.groupValues?.getOrNull(1)
        }
        val opfBaseDir = opfPath?.substringBeforeLast('/', "")?.let {
            if (it.isBlank()) "" else "$it/"
        }.orEmpty()

        val chapterPaths = mutableListOf<String>()
        val opfXml = opfPath?.let { entries[it] }?.let { String(it, Charsets.UTF_8) }
        if (opfXml != null) {
            val manifest = mutableMapOf<String, String>()
            val itemRegex = Regex("""<item\b[^>]*>""", RegexOption.IGNORE_CASE)
            val idRegex = Regex("""\bid\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            val hrefRegex = Regex("""\bhref\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            itemRegex.findAll(opfXml).forEach { m ->
                val tag = m.value
                val id = idRegex.find(tag)?.groupValues?.getOrNull(1)
                val href = hrefRegex.find(tag)?.groupValues?.getOrNull(1)
                if (!id.isNullOrBlank() && !href.isNullOrBlank()) {
                    manifest[id] = opfBaseDir + href.substringBefore('#')
                }
            }
            val spineRegex = Regex("""<itemref\b[^>]*idref\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            spineRegex.findAll(opfXml).forEach { m ->
                val idref = m.groupValues[1]
                manifest[idref]?.let { chapterPaths.add(it) }
            }
        }

        val orderedKeys = if (chapterPaths.isNotEmpty()) {
            chapterPaths.filter { entries.containsKey(it) }
        } else {
            entries.keys.filter {
                it.endsWith(".xhtml", ignoreCase = true) ||
                    it.endsWith(".html", ignoreCase = true) ||
                    it.endsWith(".htm", ignoreCase = true)
            }.sorted()
        }

        val sections = orderedKeys.mapNotNull { key ->
            val html = entries[key]?.let { decodeTextSmart(it) } ?: return@mapNotNull null
            extractHtmlReadableText(html).takeIf { it.isNotBlank() }
        }
        if (sections.isEmpty()) {
            throw IllegalArgumentException("EPUB kitabında okunabilir bölüm bulunamadı.")
        }
        return sections.joinToString("\n\n━━━━━━━━━━━━━━━━━━━━\n\n")
    }

    /**
     * Converts HTML/XHTML content into clean, structured plain reading text (stripping scripts & styles).
     */
    fun extractHtmlReadableText(html: String): String {
        var cleaned = html
            .replace(Regex("<script\\b[^>]*>[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<style\\b[^>]*>[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<head\\b[^>]*>[\\s\\S]*?</head>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<!--[\\s\\S]*?-->"), "")
            .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("</?(p|div|h[1-6]|tr|section|article|blockquote|hr)\\b[^>]*>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("<li\\b[^>]*>", RegexOption.IGNORE_CASE), "\n• ")
            .replace(Regex("</(td|th)>", RegexOption.IGNORE_CASE), "  |  ")
            .replace(Regex("<[^>]+>"), "")

        cleaned = decodeHtmlEntities(cleaned)
        return cleaned
            .lines()
            .map { it.trimEnd() }
            .joinToString("\n")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }

    private fun decodeHtmlEntities(text: String): String {
        val named = text
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
            .replace("&hellip;", "…")
        return Regex("&#(x?[0-9a-fA-F]+);").replace(named) { m ->
            val raw = m.groupValues[1]
            val code = if (raw.startsWith("x", ignoreCase = true)) {
                raw.substring(1).toIntOrNull(16)
            } else {
                raw.toIntOrNull(10)
            }
            if (code != null && code in 1..0xFFFF) code.toChar().toString() else m.value
        }
    }

    /**
     * Parses a CSV or TSV text document into a [SpreadsheetSheet] with automatic delimiter detection.
     */
    fun parseDelimitedTable(text: String, sheetName: String = "Tablo", maxRows: Int = 500): SpreadsheetSheet {
        val lines = text.replace("\r\n", "\n").replace("\r", "\n").split('\n')
        val sampleLine = lines.firstOrNull { it.isNotBlank() } ?: return SpreadsheetSheet(sheetName, emptyList())
        val tabCount = sampleLine.count { it == '\t' }
        val semiCount = sampleLine.count { it == ';' }
        val commaCount = sampleLine.count { it == ',' }
        val delimiter = when {
            tabCount >= semiCount && tabCount >= commaCount && tabCount > 0 -> '\t'
            semiCount > commaCount -> ';'
            else -> ','
        }

        val rows = mutableListOf<List<String>>()
        for (line in lines) {
            if (rows.size >= maxRows) break
            if (line.isBlank()) continue
            rows.add(parseCsvLine(line, delimiter))
        }
        return SpreadsheetSheet(name = sheetName, rows = rows)
    }

    private fun parseCsvLine(line: String, delimiter: Char): List<String> {
        val cells = mutableListOf<String>()
        val cur = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                c == '"' -> {
                    if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                        cur.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                c == delimiter && !inQuotes -> {
                    cells.add(cur.toString().trim())
                    cur.setLength(0)
                }
                else -> cur.append(c)
            }
            i++
        }
        cells.add(cur.toString().trim())
        return cells
    }

    /**
     * Updates an existing `.docx` ZIP package with edited text (preserving styles/relationships)
     * or builds a brand-new valid `.docx` file from scratch when [originalDocxBytes] is null.
     */
    fun writeDocxBytes(plainText: String, originalDocxBytes: ByteArray? = null): ByteArray {
        val newDocumentXml = buildWordDocumentXml(plainText).toByteArray(Charsets.UTF_8)
        if (originalDocxBytes != null && originalDocxBytes.isNotEmpty() && looksLikeZip(originalDocxBytes)) {
            val entries = unzipEntries(originalDocxBytes)
            if (entries.containsKey("word/document.xml")) {
                val updated = LinkedHashMap(entries)
                updated["word/document.xml"] = newDocumentXml
                return zipEntries(updated)
            }
        }
        val freshEntries = linkedMapOf(
            "[Content_Types].xml" to MINIMAL_CONTENT_TYPES_XML.toByteArray(Charsets.UTF_8),
            "_rels/.rels" to MINIMAL_RELS_XML.toByteArray(Charsets.UTF_8),
            "word/_rels/document.xml.rels" to MINIMAL_DOC_RELS_XML.toByteArray(Charsets.UTF_8),
            "word/document.xml" to newDocumentXml
        )
        return zipEntries(freshEntries)
    }

    /**
     * Parses an Excel `.xlsx` / `.xlsm` (or legacy `.xls` / `.ods`) workbook into named sheets with grid rows.
     */
    fun parseXlsxSheets(xlsxBytes: ByteArray, maxRowsPerSheet: Int = 500): List<SpreadsheetSheet> {
        if (Ole2CompoundFileReader.isOle2Header(xlsxBytes)) {
            return Ole2CompoundFileReader.parseXlsSheets(xlsxBytes, maxRowsPerSheet)
        }
        val entries = unzipEntries(xlsxBytes)
        if (entries.containsKey("content.xml") && !entries.containsKey("xl/workbook.xml")) {
            return parseOdsSheets(xlsxBytes, maxRowsPerSheet)
        }
        val sharedStrings = entries["xl/sharedStrings.xml"]?.let {
            parseSharedStrings(String(it, Charsets.UTF_8))
        } ?: emptyList()

        val sheetNames = entries["xl/workbook.xml"]?.let {
            parseWorkbookSheetNames(String(it, Charsets.UTF_8))
        } ?: emptyList()

        val sheetKeys = entries.keys
            .filter { it.startsWith("xl/worksheets/sheet") && it.endsWith(".xml") }
            .sortedBy { key ->
                key.removePrefix("xl/worksheets/sheet").removeSuffix(".xml").toIntOrNull() ?: Int.MAX_VALUE
            }

        return sheetKeys.mapIndexed { idx, key ->
            val xml = String(entries[key] ?: ByteArray(0), Charsets.UTF_8)
            val rows = parseWorksheetRows(xml, sharedStrings, maxRowsPerSheet)
            val name = sheetNames.getOrNull(idx)?.takeIf { it.isNotBlank() } ?: "Sayfa ${idx + 1}"
            SpreadsheetSheet(name = name, rows = rows)
        }
    }

    /**
     * Parses a PowerPoint `.pptx` (or legacy `.ppt` / `.odp`) file into ordered slides with extracted paragraph text.
     */
    fun parsePptxSlides(pptxBytes: ByteArray): List<PresentationSlide> {
        if (Ole2CompoundFileReader.isOle2Header(pptxBytes)) {
            return Ole2CompoundFileReader.parsePptSlides(pptxBytes)
        }
        val entries = unzipEntries(pptxBytes)
        if (entries.containsKey("content.xml") && entries.keys.none { it.startsWith("ppt/slides/slide") }) {
            return parseOdpSlides(pptxBytes)
        }
        val slideKeys = entries.keys
            .filter { it.startsWith("ppt/slides/slide") && it.endsWith(".xml") }
            .sortedBy { key ->
                key.removePrefix("ppt/slides/slide").removeSuffix(".xml").toIntOrNull() ?: Int.MAX_VALUE
            }

        return slideKeys.mapIndexed { idx, key ->
            val xml = String(entries[key] ?: ByteArray(0), Charsets.UTF_8)
            val paragraphs = parseSlideParagraphs(xml)
            PresentationSlide(number = idx + 1, paragraphs = paragraphs)
        }
    }

    private fun parseWordDocumentXml(xml: String): String {
        val parser = newXmlParser()
        parser.setInput(StringReader(xml))
        val lines = mutableListOf<String>()
        var currentParagraph: StringBuilder? = null
        var insideText = false
        var insideTable = false
        var currentRowCells: MutableList<String>? = null
        var currentCellParagraphs: MutableList<String>? = null

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "tbl" -> insideTable = true
                        "tr" -> if (insideTable) currentRowCells = mutableListOf()
                        "tc" -> if (insideTable) currentCellParagraphs = mutableListOf()
                        "p" -> currentParagraph = StringBuilder()
                        "t" -> insideText = true
                        "tab" -> currentParagraph?.append('\t')
                        "br", "cr" -> currentParagraph?.append('\n')
                    }
                }
                XmlPullParser.TEXT -> {
                    if (insideText) {
                        currentParagraph?.append(parser.text.orEmpty())
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "t" -> insideText = false
                        "p" -> {
                            currentParagraph?.let { p ->
                                if (currentCellParagraphs != null) {
                                    val txt = p.toString().trim()
                                    if (txt.isNotEmpty()) currentCellParagraphs?.add(txt)
                                } else {
                                    lines.add(p.toString())
                                }
                            }
                            currentParagraph = null
                        }
                        "tc" -> {
                            currentCellParagraphs?.let { cellParas ->
                                currentRowCells?.add(cellParas.joinToString(" "))
                            }
                            currentCellParagraphs = null
                        }
                        "tr" -> {
                            currentRowCells?.let { cells ->
                                if (cells.any { it.isNotBlank() }) {
                                    lines.add(cells.joinToString("  |  "))
                                }
                            }
                            currentRowCells = null
                        }
                        "tbl" -> insideTable = false
                    }
                }
            }
            event = parser.next()
        }
        return lines.joinToString("\n")
    }

    private fun buildWordDocumentXml(plainText: String): String {
        val lines = plainText.replace("\r\n", "\n").replace("\r", "\n").split("\n")
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        sb.append(
            """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>"""
        )
        for (line in lines) {
            sb.append("<w:p>")
            if (line.isNotEmpty()) {
                sb.append("""<w:r><w:t xml:space="preserve">""")
                sb.append(escapeXml(line))
                sb.append("</w:t></w:r>")
            }
            sb.append("</w:p>")
        }
        sb.append("<w:sectPr/></w:body></w:document>")
        return sb.toString()
    }

    private fun parseSharedStrings(xml: String): List<String> {
        val parser = newXmlParser()
        parser.setInput(StringReader(xml))
        val results = mutableListOf<String>()
        var current: StringBuilder? = null
        var insideT = false

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "si" -> current = StringBuilder()
                        "t" -> insideT = true
                    }
                }
                XmlPullParser.TEXT -> {
                    if (insideT) current?.append(parser.text.orEmpty())
                }
                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "t" -> insideT = false
                        "si" -> {
                            results.add(current?.toString().orEmpty())
                            current = null
                        }
                    }
                }
            }
            event = parser.next()
        }
        return results
    }

    private fun parseWorkbookSheetNames(xml: String): List<String> {
        val parser = newXmlParser()
        parser.setInput(StringReader(xml))
        val names = mutableListOf<String>()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "sheet") {
                val n = parser.getAttributeValue(null, "name")
                if (!n.isNullOrBlank()) names.add(n)
            }
            event = parser.next()
        }
        return names
    }

    private fun parseWorksheetRows(
        xml: String,
        sharedStrings: List<String>,
        maxRows: Int
    ): List<List<String>> {
        val parser = newXmlParser()
        parser.setInput(StringReader(xml))
        val rows = mutableListOf<List<String>>()
        var currentRow: MutableList<String>? = null
        var cellType: String? = null
        var cellColIndex = 0
        var insideV = false
        var insideInlineT = false
        val valueBuf = StringBuilder()

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT && rows.size < maxRows) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "row" -> currentRow = mutableListOf()
                        "c" -> {
                            cellType = parser.getAttributeValue(null, "t")
                            val ref = parser.getAttributeValue(null, "r")
                            cellColIndex = if (!ref.isNullOrBlank()) {
                                columnRefToIndex(ref)
                            } else {
                                currentRow?.size ?: 0
                            }
                            valueBuf.setLength(0)
                        }
                        "v" -> insideV = true
                        "t" -> if (cellType == "inlineStr") insideInlineT = true
                    }
                }
                XmlPullParser.TEXT -> {
                    if (insideV || insideInlineT) {
                        valueBuf.append(parser.text.orEmpty())
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "v" -> insideV = false
                        "t" -> insideInlineT = false
                        "c" -> {
                            val raw = valueBuf.toString()
                            val resolved = when (cellType) {
                                "s" -> raw.toIntOrNull()?.let { sharedStrings.getOrNull(it) } ?: raw
                                "b" -> if (raw == "1") "TRUE" else "FALSE"
                                else -> raw
                            }
                            val row = currentRow
                            if (row != null) {
                                while (row.size < cellColIndex && row.size < 64) {
                                    row.add("")
                                }
                                if (cellColIndex < 64) {
                                    if (cellColIndex < row.size) {
                                        row[cellColIndex] = resolved
                                    } else {
                                        row.add(resolved)
                                    }
                                }
                            }
                            cellType = null
                        }
                        "row" -> {
                            currentRow?.let { row ->
                                if (row.any { it.isNotBlank() }) {
                                    rows.add(row)
                                }
                            }
                            currentRow = null
                        }
                    }
                }
            }
            event = parser.next()
        }
        return rows
    }

    private fun parseSlideParagraphs(xml: String): List<String> {
        val parser = newXmlParser()
        parser.setInput(StringReader(xml))
        val paragraphs = mutableListOf<String>()
        var current: StringBuilder? = null
        var insideT = false

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "p" -> current = StringBuilder()
                        "t" -> insideT = true
                        "br" -> current?.append('\n')
                    }
                }
                XmlPullParser.TEXT -> {
                    if (insideT) current?.append(parser.text.orEmpty())
                }
                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "t" -> insideT = false
                        "p" -> {
                            val text = current?.toString()?.trim().orEmpty()
                            if (text.isNotEmpty()) paragraphs.add(text)
                            current = null
                        }
                    }
                }
            }
            event = parser.next()
        }
        return paragraphs
    }

    private fun columnRefToIndex(ref: String): Int {
        var col = 0
        for (ch in ref) {
            if (ch in 'A'..'Z') {
                col = col * 26 + (ch - 'A' + 1)
            } else if (ch in 'a'..'z') {
                col = col * 26 + (ch - 'a' + 1)
            } else {
                break
            }
        }
        return (col - 1).coerceAtLeast(0)
    }

    private fun escapeXml(text: String): String {
        val out = StringBuilder(text.length + 16)
        for (c in text) {
            when (c) {
                '&' -> out.append("&amp;")
                '<' -> out.append("&lt;")
                '>' -> out.append("&gt;")
                '"' -> out.append("&quot;")
                '\'' -> out.append("&apos;")
                else -> out.append(c)
            }
        }
        return out.toString()
    }

    private fun unzipEntries(bytes: ByteArray): Map<String, ByteArray> {
        val map = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            var totalBytes = 0
            while (entry != null) {
                if (!entry.isDirectory && !entry.name.contains("..")) {
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var n = zis.read(buf)
                    while (n > 0) {
                        totalBytes += n
                        if (totalBytes > MAX_UNCOMPRESSED_BYTES) {
                            throw IllegalArgumentException("Belge dosyası çok büyük (en fazla 48 MB).")
                        }
                        out.write(buf, 0, n)
                        n = zis.read(buf)
                    }
                    map[entry.name] = out.toByteArray()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return map
    }

    private fun zipEntries(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            entries.forEach { (name, data) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private const val MAX_UNCOMPRESSED_BYTES = 48 * 1024 * 1024

    private const val MINIMAL_CONTENT_TYPES_XML =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
</Types>"""

    private const val MINIMAL_RELS_XML =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>"""

    private const val MINIMAL_DOC_RELS_XML =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"/>"""
}
