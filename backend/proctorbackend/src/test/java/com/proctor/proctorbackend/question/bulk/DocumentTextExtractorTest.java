package com.proctor.proctorbackend.question.bulk;

import com.proctor.proctorbackend.common.exception.BadRequestException;
import com.proctor.proctorbackend.question.bulk.dto.ExtractedDocument;
import com.proctor.proctorbackend.question.bulk.dto.ExtractedDocument.DocKind;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xwpf.usermodel.XWPFAbstractNum;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFNumbering;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.Test;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTAbstractNum;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTLvl;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STNumberFormat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DocumentTextExtractorTest {

    private final DocumentTextExtractor extractor = new DocumentTextExtractor();

    // ---------- fixtures ----------

    private static byte[] toBytes(XWPFDocument doc) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        doc.write(out);
        doc.close();
        return out.toByteArray();
    }

    private static void para(XWPFDocument doc, String text) {
        doc.createParagraph().createRun().setText(text);
    }

    private static BigInteger numbering(XWPFDocument doc, long abstractId, STNumberFormat.Enum fmt, String lvlText) {
        CTAbstractNum abs = CTAbstractNum.Factory.newInstance();
        abs.setAbstractNumId(BigInteger.valueOf(abstractId));
        CTLvl lvl = abs.addNewLvl();
        lvl.setIlvl(BigInteger.ZERO);
        lvl.addNewStart().setVal(BigInteger.ONE);
        lvl.addNewNumFmt().setVal(fmt);
        lvl.addNewLvlText().setVal(lvlText);
        XWPFNumbering numbering = doc.createNumbering();
        BigInteger absId = numbering.addAbstractNum(new XWPFAbstractNum(abs));
        return numbering.addNum(absId);
    }

    private static void numbered(XWPFDocument doc, BigInteger numId, String text) {
        XWPFParagraph p = doc.createParagraph();
        p.setNumID(numId);
        p.setNumILvl(BigInteger.ZERO);
        p.createRun().setText(text);
    }

    private static byte[] pdf(String text) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            if (text != null) {
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.beginText();
                    cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    cs.newLineAtOffset(50, 700);
                    cs.showText(text);
                    cs.endText();
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    // ---------- tests ----------

    @Test
    void docx_plainParagraphs() throws IOException {
        XWPFDocument doc = new XWPFDocument();
        para(doc, "Q1. [MCQ] Hi");
        para(doc, "A) x");
        ExtractedDocument out = extractor.extract(toBytes(doc), "paper.docx");
        assertThat(out.kind()).isEqualTo(DocKind.DOCX);
        assertThat(out.hasTextLayer()).isTrue();
        assertThat(out.text()).contains("Q1. [MCQ] Hi\nA) x");
    }

    @Test
    void docx_tableCells() throws IOException {
        XWPFDocument doc = new XWPFDocument();
        para(doc, "Before table");
        XWPFTable table = doc.createTable(2, 1);
        table.getRow(0).getCell(0).setText("Q1. [TF] Sky is blue");
        table.getRow(1).getCell(0).setText("Answer: True");
        para(doc, "After table");
        String text = extractor.extract(toBytes(doc), "paper.DOCX").text();
        assertThat(text).containsSubsequence("Before table", "Q1. [TF] Sky is blue", "Answer: True", "After table");
    }

    @Test
    void docx_autoNumberedList() throws IOException {
        XWPFDocument doc = new XWPFDocument();
        BigInteger questions = numbering(doc, 1, STNumberFormat.DECIMAL, "Q%1.");
        BigInteger options = numbering(doc, 2, STNumberFormat.UPPER_LETTER, "%1)");
        numbered(doc, questions, "Capital of France?");
        numbered(doc, options, "Paris");
        numbered(doc, options, "London");
        para(doc, "Answer: A");
        numbered(doc, questions, "Sky is blue.");
        String text = extractor.extract(toBytes(doc), "paper.docx").text();
        assertThat(text).containsSubsequence(
                "Q1. Capital of France?", "A) Paris", "B) London", "Answer: A", "Q2. Sky is blue.");
    }

    @Test
    void pdf_text() throws IOException {
        ExtractedDocument out = extractor.extract(pdf("Q1. [TRUE_FALSE] Sky is blue"), "paper.pdf");
        assertThat(out.kind()).isEqualTo(DocKind.PDF);
        assertThat(out.hasTextLayer()).isTrue();
        assertThat(out.text()).contains("Q1. [TRUE_FALSE] Sky is blue");
    }

    @Test
    void pdf_noText() throws IOException {
        ExtractedDocument out = extractor.extract(pdf(null), "scan.pdf");
        assertThat(out.hasTextLayer()).isFalse();
        assertThat(out.bytes()).isNotEmpty();
    }

    @Test
    void rejects_txtRenamedToPdf() {
        assertThatThrownBy(() -> extractor.extract("hello".getBytes(StandardCharsets.UTF_8), "a.pdf"))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("Only .docx and .pdf files are supported");
    }

    @Test
    void rejects_pdfRenamedToDocx() throws IOException {
        assertThatThrownBy(() -> extractor.extract(pdf("x"), "a.docx"))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("Only .docx and .pdf files are supported");
    }

    @Test
    void rejects_otherExtension() throws IOException {
        assertThatThrownBy(() -> extractor.extract(pdf("x"), "a.txt"))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("Only .docx and .pdf files are supported");
    }

    @Test
    void rejects_docm() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            zip.write("<w:document/>".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("word/vbaProject.bin"));
            zip.write(new byte[]{1, 2, 3});
            zip.closeEntry();
        }
        assertThatThrownBy(() -> extractor.extract(out.toByteArray(), "a.docx"))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("Files with macros are not supported");
    }

    @Test
    void rejects_zipBomb() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            zip.write("<w:document/>".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("word/media/big.bin"));
            byte[] zeros = new byte[1024 * 1024];
            for (int i = 0; i < 60; i++) zip.write(zeros); // 60 MB unpacked, a few KB packed
            zip.closeEntry();
        }
        assertThat(out.size()).isLessThan(1024 * 1024);
        assertThatThrownBy(() -> extractor.extract(out.toByteArray(), "a.docx"))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("The file is too large once unpacked");
    }

    @Test
    void rejects_pdfFlateBomb() throws IOException {
        byte[] bytes;
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            // One content stream that inflates to 200 MB: a few hundred KB on disk.
            org.apache.pdfbox.pdmodel.common.PDStream stream = new org.apache.pdfbox.pdmodel.common.PDStream(doc);
            try (java.io.OutputStream os = stream.createOutputStream(org.apache.pdfbox.cos.COSName.FLATE_DECODE)) {
                byte[] spaces = new byte[1024 * 1024];
                java.util.Arrays.fill(spaces, (byte) ' ');
                for (int i = 0; i < 200; i++) os.write(spaces);
            }
            page.setContents(stream);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            bytes = out.toByteArray();
        }
        assertThat(bytes.length).isLessThan(10 * 1024 * 1024);
        assertThatThrownBy(() -> extractor.extract(bytes, "bomb.pdf"))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("The file is too large once unpacked");
    }

    /** A one-page PDF whose content stream has the given raw bytes and /Filter value. */
    private static byte[] pdfWithRawContent(byte[] raw, org.apache.pdfbox.cos.COSBase filter) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            org.apache.pdfbox.cos.COSStream cos = doc.getDocument().createCOSStream();
            try (java.io.OutputStream os = cos.createRawOutputStream()) {
                os.write(raw);
            }
            cos.setItem(org.apache.pdfbox.cos.COSName.FILTER, filter);
            page.setContents(new org.apache.pdfbox.pdmodel.common.PDStream(cos));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    @Test
    void rejects_pdfFilterChain() throws IOException {
        org.apache.pdfbox.cos.COSArray chain = new org.apache.pdfbox.cos.COSArray();
        chain.add(org.apache.pdfbox.cos.COSName.ASCII_HEX_DECODE);
        chain.add(org.apache.pdfbox.cos.COSName.FLATE_DECODE);
        byte[] bytes = pdfWithRawContent("789C030000000001>".getBytes(StandardCharsets.US_ASCII), chain);
        assertThatThrownBy(() -> extractor.extract(bytes, "chain.pdf"))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("This PDF uses a format that can't be read. Save it again as PDF, or upload the .docx");
    }

    @Test
    void rejects_pdfLzwStream() throws IOException {
        byte[] bytes = pdfWithRawContent(new byte[]{(byte) 0x80, 0x0B, 0x60, 0x50, 0x22, 0x0C, 0x0C, (byte) 0x85, 0x01},
                org.apache.pdfbox.cos.COSName.LZW_DECODE);
        assertThatThrownBy(() -> extractor.extract(bytes, "lzw.pdf"))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("This PDF uses a format that can't be read. Save it again as PDF, or upload the .docx");
    }

    @Test
    void rejects_imageFilterOnContentStream() throws IOException {
        byte[] bytes = pdfWithRawContent(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9},
                org.apache.pdfbox.cos.COSName.DCT_DECODE);
        assertThatThrownBy(() -> extractor.extract(bytes, "fake-image.pdf"))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("This PDF uses a format that can't be read. Save it again as PDF, or upload the .docx");
    }

    @Test
    void accepts_scannedPageWithJpegImage() throws IOException {
        byte[] bytes;
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(200, 100, java.awt.image.BufferedImage.TYPE_INT_RGB);
            var jpeg = org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory.createFromImage(doc, img);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.drawImage(jpeg, 50, 500);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            bytes = out.toByteArray();
        }
        ExtractedDocument doc = extractor.extract(bytes, "scan.pdf");
        assertThat(doc.hasTextLayer()).isFalse();
    }

    @Test
    void rejects_pdfBrokenFlateStream() throws IOException {
        byte[] bytes = pdfWithRawContent("definitely not zlib".getBytes(StandardCharsets.US_ASCII),
                org.apache.pdfbox.cos.COSName.FLATE_DECODE);
        assertThatThrownBy(() -> extractor.extract(bytes, "broken.pdf"))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("Could not read this PDF file");
    }

    @Test
    void rejects_tooManyPdfPages() throws IOException {
        byte[] bytes;
        try (PDDocument doc = new PDDocument()) {
            for (int i = 0; i < 301; i++) doc.addPage(new PDPage());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            bytes = out.toByteArray();
        }
        assertThatThrownBy(() -> extractor.extract(bytes, "a.pdf"))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("The PDF has more than 300 pages");
    }

    @Test
    void rejects_tooMuchText() throws IOException {
        XWPFDocument doc = new XWPFDocument();
        // Random letters: repetitive text compresses so well that POI's own zip-bomb check fires first.
        java.util.Random random = new java.util.Random(42);
        for (int i = 0; i < 101; i++) { // just over 1,000,000 chars
            StringBuilder line = new StringBuilder(10_000);
            for (int j = 0; j < 10_000; j++) line.append((char) ('a' + random.nextInt(26)));
            para(doc, line.toString());
        }
        byte[] bytes = toBytes(doc);
        assertThatThrownBy(() -> extractor.extract(bytes, "a.docx"))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("The file has too much text");
    }

    @Test
    void rejects_empty() {
        assertThatThrownBy(() -> extractor.extract(new byte[0], "a.pdf"))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("The file is empty");
    }

    /**
     * A PDF whose cross-reference stream (read by PDFBox while loading, before any of our checks)
     * inflates to {@code inflatedBytes}: four valid entries, then zeros.
     */
    private static byte[] xrefStreamBomb(int inflatedBytes) throws IOException {
        ByteArrayOutputStream pdf = new ByteArrayOutputStream();
        java.util.function.Consumer<String> w = str -> pdf.writeBytes(str.getBytes(StandardCharsets.ISO_8859_1));
        w.accept("%PDF-1.5\n");
        int o1 = pdf.size();
        w.accept("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
        int o2 = pdf.size();
        w.accept("2 0 obj\n<< /Type /Pages /Kids [] /Count 0 >>\nendobj\n");
        int o3 = pdf.size();

        java.io.ByteArrayOutputStream packed = new java.io.ByteArrayOutputStream();
        try (java.util.zip.DeflaterOutputStream z = new java.util.zip.DeflaterOutputStream(packed,
                new java.util.zip.Deflater(java.util.zip.Deflater.BEST_COMPRESSION))) {
            java.nio.ByteBuffer entries = java.nio.ByteBuffer.allocate(24);
            entries.put((byte) 0).putInt(0).put((byte) 0xFF);
            entries.put((byte) 1).putInt(o1).put((byte) 0);
            entries.put((byte) 1).putInt(o2).put((byte) 0);
            entries.put((byte) 1).putInt(o3).put((byte) 0);
            z.write(entries.array());
            byte[] zeros = new byte[1 << 20];
            for (int left = inflatedBytes - 24; left > 0; left -= zeros.length) {
                z.write(zeros, 0, Math.min(zeros.length, left));
            }
        }
        w.accept("3 0 obj\n<< /Type /XRef /Size 4 /W [1 4 1] /Root 1 0 R /Filter /FlateDecode /Length "
                + packed.size() + " >>\nstream\n");
        pdf.writeBytes(packed.toByteArray());
        w.accept("\nendstream\nendobj\nstartxref\n" + o3 + "\n%%EOF\n");
        return pdf.toByteArray();
    }

    @Test
    void rejects_xrefStreamBomb_withoutDecodingIt() throws Exception {
        byte[] bomb = xrefStreamBomb(300 * 1024 * 1024);
        assertThat(bomb.length).isLessThan(10 * 1024 * 1024);

        com.sun.management.ThreadMXBean mx =
                (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long tid = Thread.currentThread().getId();
        long before = mx.getThreadAllocatedBytes(tid);

        assertThatThrownBy(() -> extractor.extract(bomb, "a.pdf"))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("The file is too large once unpacked");

        long allocatedMb = (mx.getThreadAllocatedBytes(tid) - before) / (1024 * 1024);
        assertThat(allocatedMb).as("MB allocated while rejecting the bomb").isLessThan(100);
    }
}
