package com.example.data.documents

import com.example.data.model.DocumentKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OfficeDocumentCodecTest {

    @Test
    fun docxCreateAndExtractRoundTripPreservesSpecialXmlCharacters() {
        val originalText = "Merhaba DriveDoc!\nSatır 2: A < B & C > D \"tırnak\"\n\nSon paragraf"
        val docxBytes = OfficeDocumentCodec.writeDocxBytes(originalText)
        val extracted = OfficeDocumentCodec.extractDocxText(docxBytes)
        assertEquals(originalText, extracted)
    }

    @Test
    fun docxEditPreservesExistingZipEntriesSuchAsStyles() {
        val baseZip = ByteArrayOutputStream().use { out ->
            ZipOutputStream(out).use { zos ->
                zos.putNextEntry(ZipEntry("word/document.xml"))
                zos.write("<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body><w:p><w:r><w:t>Eski metin</w:t></w:r></w:p></w:body></w:document>".toByteArray())
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("word/styles.xml"))
                zos.write("<w:styles><w:style w:styleId=\"CustomHeading\"/></w:styles>".toByteArray())
                zos.closeEntry()
            }
            out.toByteArray()
        }

        val updatedBytes = OfficeDocumentCodec.writeDocxBytes("Yeni içerik satırı", baseZip)
        assertEquals("Yeni içerik satırı", OfficeDocumentCodec.extractDocxText(updatedBytes))

        val entryNames = mutableSetOf<String>()
        ZipInputStream(ByteArrayInputStream(updatedBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                entryNames.add(entry.name)
                entry = zis.nextEntry
            }
        }
        assertTrue("word/styles.xml should be preserved", entryNames.contains("word/styles.xml"))
        assertTrue("word/document.xml should exist", entryNames.contains("word/document.xml"))
    }

    @Test
    fun docxExtractsTablesAlongsideParagraphs() {
        val docxBytes = buildZip(
            "word/document.xml" to """<?xml version="1.0" encoding="UTF-8"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body>
                    <w:p><w:r><w:t>Rapor Özeti</w:t></w:r></w:p>
                    <w:tbl>
                      <w:tr>
                        <w:tc><w:p><w:r><w:t>Ad</w:t></w:r></w:p></w:tc>
                        <w:tc><w:p><w:r><w:t>Tutar</w:t></w:r></w:p></w:tc>
                      </w:tr>
                      <w:tr>
                        <w:tc><w:p><w:r><w:t>Defter</w:t></w:r></w:p></w:tc>
                        <w:tc><w:p><w:r><w:t>120 TL</w:t></w:r></w:p></w:tc>
                      </w:tr>
                    </w:tbl>
                  </w:body>
                </w:document>"""
        )
        val extracted = OfficeDocumentCodec.extractDocxText(docxBytes)
        assertTrue(extracted.contains("Rapor Özeti"))
        assertTrue(extracted.contains("Ad  |  Tutar"))
        assertTrue(extracted.contains("Defter  |  120 TL"))
    }

    @Test
    fun xlsxParsesSharedStringsWorkbookSheetNamesAndCellGrid() {
        val xlsxBytes = buildZip(
            "xl/sharedStrings.xml" to """<?xml version="1.0" encoding="UTF-8"?>
                <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <si><t>Ürün</t></si>
                  <si><t>Fiyat</t></si>
                  <si><t>Kalem</t></si>
                </sst>""",
            "xl/workbook.xml" to """<?xml version="1.0" encoding="UTF-8"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheets>
                    <sheet name="Bütçe" sheetId="1" r:id="rId1" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"/>
                  </sheets>
                </workbook>""",
            "xl/worksheets/sheet1.xml" to """<?xml version="1.0" encoding="UTF-8"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1">
                      <c r="A1" t="s"><v>0</v></c>
                      <c r="B1" t="s"><v>1</v></c>
                    </row>
                    <row r="2">
                      <c r="A2" t="s"><v>2</v></c>
                      <c r="B2"><v>45</v></c>
                    </row>
                  </sheetData>
                </worksheet>"""
        )

        val sheets = OfficeDocumentCodec.parseXlsxSheets(xlsxBytes)
        assertEquals(1, sheets.size)
        assertEquals("Bütçe", sheets[0].name)
        assertEquals(2, sheets[0].rows.size)
        assertEquals(listOf("Ürün", "Fiyat"), sheets[0].rows[0])
        assertEquals(listOf("Kalem", "45"), sheets[0].rows[1])
    }

    @Test
    fun pptxParsesOrderedSlidesText() {
        val pptxBytes = buildZip(
            "ppt/slides/slide2.xml" to """<p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
              <p:cSld><p:spTree><p:sp><p:txBody><a:p><a:r><a:t>İkinci Slayt</a:t></a:r></a:p></p:txBody></p:sp></p:spTree></p:cSld>
            </p:sld>""",
            "ppt/slides/slide1.xml" to """<p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
              <p:cSld><p:spTree><p:sp><p:txBody>
                <a:p><a:r><a:t>Başlık</a:t></a:r></a:p>
                <a:p><a:r><a:t>Alt metin</a:t></a:r></a:p>
              </p:txBody></p:sp></p:spTree></p:cSld>
            </p:sld>"""
        )

        val slides = OfficeDocumentCodec.parsePptxSlides(pptxBytes)
        assertEquals(2, slides.size)
        assertEquals(1, slides[0].number)
        assertEquals(listOf("Başlık", "Alt metin"), slides[0].paragraphs)
        assertEquals(2, slides[1].number)
        assertEquals(listOf("İkinci Slayt"), slides[1].paragraphs)
    }

    @Test
    fun rtfDecodesTurkishHexEscapesUnicodeAndSkipsHeaderGroups() {
        val rtf = """{\rtf1\ansi\ansicpg1254{\fonttbl{\f0 Calibri;}}{\colortbl;\red0\green0\blue0;}
            \pard\sa200 Merhaba \'deehir! Ya\'f0mur ve g\'fcne\'fe.\par
            \u304?stanbul \u286?a\u351?a!}""".trimIndent()
        val text = OfficeDocumentCodec.extractRtfText(rtf.toByteArray(Charsets.US_ASCII))
        assertTrue("Expected Turkish words in: $text", text.contains("Merhaba Şehir! Yağmur ve güneş."))
        assertTrue("Expected Unicode escape in: $text", text.contains("İstanbul Ğaşa!"))
        assertTrue("Font table should be stripped: $text", !text.contains("Calibri"))
    }

    @Test
    fun odtOdsOdpAndEpubExtractStructuredContent() {
        val odt = buildZip(
            "content.xml" to """<?xml version="1.0" encoding="UTF-8"?>
                <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                    xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0">
                  <office:body><office:text>
                    <text:h>ODT Başlık</text:h>
                    <text:p>İlk paragraf<text:s text:c="2"/>metni.</text:p>
                  </office:text></office:body>
                </office:document-content>"""
        )
        val odtText = OfficeDocumentCodec.extractOdtText(odt)
        assertTrue(odtText.contains("ODT Başlık"))
        assertTrue(odtText.contains("İlk paragraf  metni."))

        val ods = buildZip(
            "content.xml" to """<?xml version="1.0" encoding="UTF-8"?>
                <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                    xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0"
                    xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0">
                  <office:body><office:spreadsheet>
                    <table:table table:name="Stok">
                      <table:table-row>
                        <table:table-cell><text:p>Kod</text:p></table:table-cell>
                        <table:table-cell><text:p>Adet</text:p></table:table-cell>
                      </table:table-row>
                      <table:table-row>
                        <table:table-cell><text:p>A-1</text:p></table:table-cell>
                        <table:table-cell><text:p>9</text:p></table:table-cell>
                      </table:table-row>
                    </table:table>
                  </office:spreadsheet></office:body>
                </office:document-content>"""
        )
        val odsSheets = OfficeDocumentCodec.parseXlsxSheets(ods)
        assertEquals(1, odsSheets.size)
        assertEquals("Stok", odsSheets[0].name)
        assertEquals(listOf("Kod", "Adet"), odsSheets[0].rows[0])
        assertEquals(listOf("A-1", "9"), odsSheets[0].rows[1])

        val odp = buildZip(
            "content.xml" to """<?xml version="1.0" encoding="UTF-8"?>
                <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                    xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
                    xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0">
                  <office:body><office:presentation>
                    <draw:page draw:name="Sayfa 1">
                      <draw:frame><draw:text-box><text:p>ODP Slayt Metni</text:p></draw:text-box></draw:frame>
                    </draw:page>
                  </office:presentation></office:body>
                </office:document-content>"""
        )
        val odpSlides = OfficeDocumentCodec.parsePptxSlides(odp)
        assertEquals(1, odpSlides.size)
        assertEquals(listOf("ODP Slayt Metni"), odpSlides[0].paragraphs)

        val epub = buildZip(
            "META-INF/container.xml" to """<container><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""",
            "OEBPS/content.opf" to """<package>
                <manifest>
                  <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                </manifest>
                <spine><itemref idref="ch1"/></spine>
              </package>""",
            "OEBPS/ch1.xhtml" to """<html><body><h1>Bölüm 1</h1><p>Kitap içeriği burada.</p></body></html>"""
        )
        val epubText = OfficeDocumentCodec.extractEpubText(epub)
        assertTrue(epubText.contains("Bölüm 1"))
        assertTrue(epubText.contains("Kitap içeriği burada."))
    }

    @Test
    fun csvHtmlSmartTextDecodingAndMagicByteSniffingWork() {
        val csv = "Ad;Açıklama;Fiyat\n\"Kitap, Özel\";\"Not;1\";85\n"
        val csvSheet = OfficeDocumentCodec.parseDelimitedTable(csv, "fiyatlar.csv")
        assertEquals(2, csvSheet.rows.size)
        assertEquals(listOf("Ad", "Açıklama", "Fiyat"), csvSheet.rows[0])
        assertEquals(listOf("Kitap, Özel", "Not;1", "85"), csvSheet.rows[1])

        val html = "<html><head><style>body{color:red}</style></head><body><h2>Başlık</h2><script>alert(1)</script><p>Paragraf &amp; metin</p></body></html>"
        val readableHtml = OfficeDocumentCodec.extractHtmlReadableText(html)
        assertTrue(readableHtml.contains("Başlık"))
        assertTrue(readableHtml.contains("Paragraf & metin"))
        assertTrue(!readableHtml.contains("alert(1)"))
        assertTrue(!readableHtml.contains("color:red"))

        val turkish1254Bytes = "Şifreli klasör açıldı: ığüşöç".toByteArray(Charset.forName("windows-1254"))
        assertEquals("Şifreli klasör açıldı: ığüşöç", OfficeDocumentCodec.decodeTextSmart(turkish1254Bytes))

        val pdfMagic = "%PDF-1.7\n1 0 obj\n".toByteArray(Charsets.US_ASCII)
        assertTrue(OfficeDocumentCodec.looksLikePdf(pdfMagic))
        assertEquals(DocumentKind.PDF, OfficeDocumentCodec.sniffDocumentKind(pdfMagic, DocumentKind.OTHER))
        assertEquals(DocumentKind.RTF, OfficeDocumentCodec.sniffDocumentKind("{\\rtf1 merhaba}".toByteArray(), DocumentKind.DOC))
    }

    @Test
    fun legacyOle2DocExtractorReadsUtf16AndFallbackFormats() {
        // 1. Misnamed RTF saved with .doc extension
        val rtfAsDoc = "{\\rtf1\\ansi\\ansicpg1254 Eski Word RTF belgesi.}".toByteArray(Charsets.US_ASCII)
        assertTrue(OfficeDocumentCodec.extractDocText(rtfAsDoc).contains("Eski Word RTF belgesi."))

        // 2. Real minimal OLE2 MS-CFB container with WordDocument + 1Table CLX Piece Table (UTF-16LE)
        val ole2Doc = buildMinimalOle2WordDoc("Merhaba Eski Word!\rİkinci satır şğiüöç")
        val extracted = Ole2CompoundFileReader.extractDocText(ole2Doc)
        assertTrue("Extracted text was: $extracted", extracted.contains("Merhaba Eski Word!"))
        assertTrue("Extracted Turkish chars missing: $extracted", extracted.contains("İkinci satır şğiüöç"))
    }

    private fun buildZip(vararg entries: Pair<String, String>): ByteArray {
        return ByteArrayOutputStream().use { out ->
            ZipOutputStream(out).use { zos ->
                for ((name, content) in entries) {
                    zos.putNextEntry(ZipEntry(name))
                    zos.write(content.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
            }
            out.toByteArray()
        }
    }

    /**
     * Synthesizes a valid minimal MS-CFB (OLE2) v3 512-byte-sector `.doc` file containing
     * a `WordDocument` stream (FIB with wIdent=0xA5EC, fWhichTblStm=1, fcClx/lcbClx, ccpText)
     * and a `1Table` stream holding a single UTF-16LE piece descriptor in a CLX structure.
     */
    private fun buildMinimalOle2WordDoc(text: String): ByteArray {
        val textOffset = 0x200 // 512 bytes into WordDocument stream
        val textBytes = text.toByteArray(Charsets.UTF_16LE)
        val wordDocSize = maxOf(4096, textOffset + textBytes.size) // >= 4096 so it uses regular FAT (not MiniStream)
        val wordDoc = ByteArray(wordDocSize)
        val wBuf = ByteBuffer.wrap(wordDoc).order(ByteOrder.LITTLE_ENDIAN)
        wBuf.putShort(0x0000, 0xA5EC.toShort()) // FIB wIdent
        wBuf.putShort(0x000A, 0x0200.toShort()) // flags: fWhichTblStm = 1 -> "1Table"
        wBuf.putInt(0x004C, text.length) // ccpText
        // CLX in 1Table: [0x02 (Pcdt), lcb(4), cp0(4)=0, cp1(4)=len, pcd(8): attr(2), fc(4), prm(2)]
        val pcdtLen = 4 + 4 + 8 // 16 bytes
        val clxLen = 1 + 4 + pcdtLen
        wBuf.putInt(0x01A2, 0) // fcClx = 0
        wBuf.putInt(0x01A6, clxLen) // lcbClx
        System.arraycopy(textBytes, 0, wordDoc, textOffset, textBytes.size)

        val tableStream = ByteArray(4096)
        val tBuf = ByteBuffer.wrap(tableStream).order(ByteOrder.LITTLE_ENDIAN)
        tBuf.put(0, 0x02) // Pcdt marker
        tBuf.putInt(1, pcdtLen)
        tBuf.putInt(5, 0) // cp[0]
        tBuf.putInt(9, text.length) // cp[1]
        tBuf.putShort(13, 0) // pcd attr
        tBuf.putInt(15, textOffset) // fc (bit 30 = 0 => UTF-16LE at exact byte offset)
        tBuf.putShort(19, 0) // prm

        val sectorSize = 512
        val wordSectors = (wordDoc.size + sectorSize - 1) / sectorSize // 8 sectors
        val tableSectors = (tableStream.size + sectorSize - 1) / sectorSize // 8 sectors
        // Sector layout:
        // 0: FAT
        // 1: Directory
        // 2 .. 2+wordSectors-1: WordDocument
        // 2+wordSectors .. 2+wordSectors+tableSectors-1: 1Table
        val dirSector = 1
        val wordStart = 2
        val tableStart = wordStart + wordSectors
        val totalSectors = tableStart + tableSectors

        val fileBytes = ByteArray((1 + totalSectors) * sectorSize)
        val hdr = ByteBuffer.wrap(fileBytes, 0, sectorSize).order(ByteOrder.LITTLE_ENDIAN)
        // Signature D0 CF 11 E0 A1 B1 1A E1
        val sig = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte())
        System.arraycopy(sig, 0, fileBytes, 0, 8)
        hdr.putShort(24, 0x003E) // minor version
        hdr.putShort(26, 0x0003) // major version 3 (512B sectors)
        hdr.putShort(28, 0xFFFE.toShort()) // byte order
        hdr.putShort(30, 9) // sectorShift = 512
        hdr.putShort(32, 6) // miniSectorShift = 64
        hdr.putInt(44, 1) // numFatSectors
        hdr.putInt(48, dirSector) // firstDirSector
        hdr.putInt(56, 4096) // miniStreamCutoff
        hdr.putInt(60, -2) // firstMiniFatSector = ENDOFCHAIN
        hdr.putInt(64, 0) // numMiniFatSectors
        hdr.putInt(68, -2) // firstDifatSector = ENDOFCHAIN
        hdr.putInt(72, 0) // numDifatSectors
        hdr.putInt(76, 0) // difat[0] = sector 0 (FAT)
        for (i in 1 until 109) hdr.putInt(76 + i * 4, -1) // FREESECT

        // Sector 0: FAT
        val fat = ByteBuffer.wrap(fileBytes, sectorSize, sectorSize).slice().order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 128) fat.putInt(i * 4, -1)
        fat.putInt(0 * 4, -3) // FATSECT
        fat.putInt(dirSector * 4, -2) // ENDOFCHAIN
        for (i in 0 until wordSectors) {
            fat.putInt((wordStart + i) * 4, if (i == wordSectors - 1) -2 else wordStart + i + 1)
        }
        for (i in 0 until tableSectors) {
            fat.putInt((tableStart + i) * 4, if (i == tableSectors - 1) -2 else tableStart + i + 1)
        }

        // Sector 1: Directory entries (Root Entry, WordDocument, 1Table)
        fun writeDirEntry(index: Int, name: String, objType: Byte, startSect: Int, size: Int) {
            val base = (1 + dirSector) * sectorSize + index * 128
            val nameChars = (name + "\u0000").toByteArray(Charsets.UTF_16LE)
            System.arraycopy(nameChars, 0, fileBytes, base, nameChars.size)
            val d = ByteBuffer.wrap(fileBytes, base, 128).slice().order(ByteOrder.LITTLE_ENDIAN)
            d.putShort(64, nameChars.size.toShort())
            d.put(66, objType)
            d.putInt(68, -1)
            d.putInt(72, -1)
            d.putInt(76, if (index == 0) 1 else -1)
            d.putInt(116, startSect)
            d.putInt(120, size)
        }
        writeDirEntry(0, "Root Entry", 5, -2, 0)
        writeDirEntry(1, "WordDocument", 2, wordStart, wordDoc.size)
        writeDirEntry(2, "1Table", 2, tableStart, tableStream.size)

        // Copy WordDocument and 1Table stream payloads
        System.arraycopy(wordDoc, 0, fileBytes, (1 + wordStart) * sectorSize, wordDoc.size)
        System.arraycopy(tableStream, 0, fileBytes, (1 + tableStart) * sectorSize, tableStream.size)
        return fileBytes
    }
}
