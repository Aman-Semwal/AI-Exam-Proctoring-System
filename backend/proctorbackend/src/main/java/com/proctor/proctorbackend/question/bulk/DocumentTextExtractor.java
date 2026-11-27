package com.proctor.proctorbackend.question.bulk;

import com.proctor.proctorbackend.common.exception.BadRequestException;
import com.proctor.proctorbackend.question.bulk.dto.ExtractedDocument;
import com.proctor.proctorbackend.question.bulk.dto.ExtractedDocument.DocKind;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDocument;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSObject;
import org.apache.pdfbox.cos.COSObjectKey;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Pulls plain text out of an uploaded .docx or .pdf, in reading order.
 * The file type is checked by content, not only by extension.
 */
@Component
public class DocumentTextExtractor {

    static final String UNSUPPORTED = "Only .docx and .pdf files are supported";
    private static final int MIN_PDF_TEXT_CHARS = 20;
    /** Caps that keep a small upload from unpacking into a memory-sized one. */
    static final long MAX_UNPACKED_BYTES = 50L * 1024 * 1024;
    static final int MAX_PDF_PAGES = 300;
    static final int MAX_TEXT_CHARS = 1_000_000;

    static final String UNREADABLE_PDF =
            "This PDF uses a format that can't be read. Save it again as PDF, or upload the .docx";
    private static final java.util.Set<COSName> FLATE = java.util.Set.of(COSName.FLATE_DECODE, COSName.FLATE_DECODE_ABBREVIATION);
    private static final java.util.Set<COSName> IMAGE_FILTERS = java.util.Set.of(
            COSName.DCT_DECODE, COSName.DCT_DECODE_ABBREVIATION, COSName.JPX_DECODE,
            COSName.CCITTFAX_DECODE, COSName.CCITTFAX_DECODE_ABBREVIATION, COSName.JBIG2_DECODE);

    public ExtractedDocument extract(byte[] bytes, String filename) {
        if (bytes == null || bytes.length == 0) {
            throw new BadRequestException("The file is empty");
        }
        String name = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        if (name.endsWith(".pdf") && isPdf(bytes)) {
            return extractPdf(bytes);
        }
        if (name.endsWith(".docx") && isZip(bytes)) {
            checkDocxEntries(bytes);
            return extractDocx(bytes);
        }
        throw new BadRequestException(UNSUPPORTED);
    }

    // ---------------------------------------------------------------- type checks

    private static boolean isPdf(byte[] b) {
        return startsWith(b, "%PDF-".getBytes(StandardCharsets.US_ASCII));
    }

    private static boolean isZip(byte[] b) {
        return startsWith(b, new byte[]{0x50, 0x4B, 0x03, 0x04});
    }

    private static boolean startsWith(byte[] b, byte[] prefix) {
        return b.length >= prefix.length && Arrays.equals(b, 0, prefix.length, prefix, 0, prefix.length);
    }

    private static void checkDocxEntries(byte[] bytes) {
        boolean hasDocument = false;
        long unpacked = 0;
        byte[] buffer = new byte[64 * 1024];
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                String entry = e.getName();
                if (entry.equalsIgnoreCase("word/vbaProject.bin")) {
                    throw new BadRequestException("Files with macros are not supported");
                }
                if (entry.equals("word/document.xml")) hasDocument = true;
                // Count what each entry really inflates to; the sizes in the zip header can lie.
                int n;
                while ((n = zip.read(buffer)) > 0) {
                    unpacked += n;
                    if (unpacked > MAX_UNPACKED_BYTES) {
                        throw new BadRequestException("The file is too large once unpacked");
                    }
                }
            }
        } catch (IOException ex) {
            throw new BadRequestException(UNSUPPORTED);
        }
        if (!hasDocument) throw new BadRequestException(UNSUPPORTED);
    }

    // ---------------------------------------------------------------- PDF

    private ExtractedDocument extractPdf(byte[] bytes) {
        checkRawFlateSize(bytes);
        try (PDDocument doc = Loader.loadPDF(bytes)) {
            if (doc.getNumberOfPages() > MAX_PDF_PAGES) {
                throw new BadRequestException("The PDF has more than 300 pages");
            }
            checkPdfUnpackedSize(doc);
            String text = capText(new PDFTextStripper().getText(doc));
            return new ExtractedDocument(DocKind.PDF, text, visibleChars(text) >= MIN_PDF_TEXT_CHARS, bytes);
        } catch (IOException ex) {
            throw new BadRequestException("Could not read this PDF file");
        }
    }

    private static final byte[] STREAM_KEYWORD = "stream".getBytes(StandardCharsets.US_ASCII);

    /**
     * PDFBox decodes cross-reference and object streams while loading, before
     * {@link #checkPdfUnpackedSize} can run. So first walk the raw bytes: after every
     * {@code stream} keyword, inflate whatever zlib data starts there, counting bytes and
     * throwing them away. Data that isn't zlib fails at once and counts as nothing.
     */
    private static void checkRawFlateSize(byte[] bytes) {
        long total = 0;
        byte[] buffer = new byte[64 * 1024];
        Inflater inflater = new Inflater();
        try {
            int i = 0;
            while ((i = indexOf(bytes, STREAM_KEYWORD, i)) >= 0) {
                boolean isEndstream = i >= 3 && bytes[i - 3] == 'e' && bytes[i - 2] == 'n' && bytes[i - 1] == 'd';
                int start = i + STREAM_KEYWORD.length;
                i = start;
                if (isEndstream) continue;
                if (start < bytes.length && bytes[start] == '\r') start++;
                if (start < bytes.length && bytes[start] == '\n') start++;

                inflater.reset();
                inflater.setInput(bytes, start, bytes.length - start);
                try {
                    while (!inflater.finished()) {
                        int n = inflater.inflate(buffer);
                        if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break;
                        total += n;
                        if (total > MAX_UNPACKED_BYTES) {
                            throw new BadRequestException("The file is too large once unpacked");
                        }
                    }
                } catch (DataFormatException notZlib) {
                    // not Flate data (or damaged): what was inflated so far is already counted
                }
            }
        } finally {
            inflater.end();
        }
    }

    private static int indexOf(byte[] haystack, byte[] needle, int from) {
        outer:
        for (int i = Math.max(from, 0); i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    /**
     * A small PDF can hold streams that inflate to gigabytes. Inflate every Flate stream
     * ourselves, counting bytes and throwing them away, before PDFBox decodes anything.
     */
    private static void checkPdfUnpackedSize(PDDocument doc) throws IOException {
        COSDocument cos = doc.getDocument();
        long total = 0;
        byte[] buffer = new byte[64 * 1024];
        for (COSObjectKey key : new ArrayList<>(cos.getXrefTable().keySet())) {
            COSObject obj = cos.getObjectFromPool(key);
            if (obj == null || !(obj.getObject() instanceof COSStream stream)) continue;
            COSName filter = singleFilter(stream.getFilters());
            if (filter == null) {
                total += stream.getLength();
            } else if (FLATE.contains(filter)) {
                try (InputStream raw = stream.createRawInputStream();
                     InflaterInputStream in = new InflaterInputStream(raw)) {
                    int n;
                    while ((n = in.read(buffer)) > 0) {
                        total += n;
                        if (total > MAX_UNPACKED_BYTES) break;
                    }
                } catch (java.util.zip.ZipException e) {
                    // fail closed: a stream we can't measure is a stream we don't decode
                    throw new IOException("damaged Flate stream", e);
                }
            } else if (IMAGE_FILTERS.contains(filter)
                    && COSName.IMAGE.equals(stream.getCOSName(COSName.SUBTYPE))) {
                // Image XObjects are never decoded by the text stripper; count them as stored.
                // An image filter on anything else (a content stream, a form) falls through to reject.
                total += stream.getLength();
            } else {
                throw new BadRequestException(UNREADABLE_PDF);
            }
            if (total > MAX_UNPACKED_BYTES) throw new BadRequestException("The file is too large once unpacked");
        }
    }

    /**
     * @return the stream's only filter, or null when it has none
     * @throws BadRequestException for filter chains, whose decoded size we can't bound cheaply
     */
    private static COSName singleFilter(COSBase filters) {
        if (filters == null) return null;
        if (filters instanceof COSName name) return name;
        if (filters instanceof COSArray arr) {
            if (arr.size() == 0) return null;
            if (arr.size() == 1 && arr.getObject(0) instanceof COSName name) return name;
        }
        throw new BadRequestException(UNREADABLE_PDF);
    }

    // ---------------------------------------------------------------- DOCX

    private ExtractedDocument extractDocx(byte[] bytes) {
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            StringBuilder out = new StringBuilder();
            ListCounters counters = new ListCounters();
            for (IBodyElement el : doc.getBodyElements()) {
                if (el instanceof XWPFParagraph p) {
                    appendParagraph(out, p, counters);
                } else if (el instanceof XWPFTable t) {
                    for (XWPFTableRow row : t.getRows()) {
                        for (XWPFTableCell cell : row.getTableCells()) {
                            for (XWPFParagraph p : cell.getParagraphs()) appendParagraph(out, p, counters);
                        }
                    }
                }
            }
            String text = capText(out.toString());
            return new ExtractedDocument(DocKind.DOCX, text, visibleChars(text) > 0, bytes);
        } catch (BadRequestException ex) {
            throw ex;
        } catch (IOException | RuntimeException ex) {
            throw new BadRequestException("Could not read this Word file");
        }
    }

    private static String capText(String text) {
        if (text.length() > MAX_TEXT_CHARS) throw new BadRequestException("The file has too much text");
        return text;
    }

    private static long visibleChars(String text) {
        return text.chars().filter(c -> !Character.isWhitespace(c)).count();
    }

    private static void appendParagraph(StringBuilder out, XWPFParagraph p, ListCounters counters) {
        String text = p.getText();
        String label = counters.labelFor(p);
        if (label != null) text = label + " " + text;
        out.append(text).append('\n');
    }

    /**
     * Word stores list labels ("1.", "A)") as numbering properties, not as text.
     * Rebuild them so the template parser sees what the examiner sees.
     */
    private static final class ListCounters {
        private final Map<BigInteger, int[]> counters = new HashMap<>();

        String labelFor(XWPFParagraph p) {
            BigInteger numId = p.getNumID();
            if (numId == null) return null;
            int lvl = p.getNumIlvl() == null ? 0 : p.getNumIlvl().intValue();
            if (lvl < 0 || lvl > 8) return null;
            String fmt = p.getNumFmt();
            if ("bullet".equals(fmt) || "none".equals(fmt)) return null;

            int[] c = counters.computeIfAbsent(numId, k -> new int[9]);
            c[lvl]++;
            for (int i = lvl + 1; i < c.length; i++) c[i] = 0;

            String label = p.getNumLevelText();
            if (label == null || label.isBlank()) label = "%" + (lvl + 1) + ".";
            for (int i = 0; i <= lvl; i++) {
                String value = i == lvl ? format(c[i], fmt) : String.valueOf(Math.max(c[i], 1));
                label = label.replace("%" + (i + 1), value);
            }
            return label;
        }

        private static String format(int n, String fmt) {
            if (fmt == null) return String.valueOf(n);
            return switch (fmt) {
                case "upperLetter" -> letters(n);
                case "lowerLetter" -> letters(n).toLowerCase(Locale.ROOT);
                case "upperRoman" -> roman(n);
                case "lowerRoman" -> roman(n).toLowerCase(Locale.ROOT);
                default -> String.valueOf(n);
            };
        }

        private static String letters(int n) {
            StringBuilder s = new StringBuilder();
            while (n > 0) {
                n--;
                s.insert(0, (char) ('A' + n % 26));
                n /= 26;
            }
            return s.toString();
        }

        private static String roman(int n) {
            int[] v = {1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1};
            String[] r = {"M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I"};
            StringBuilder s = new StringBuilder();
            for (int i = 0; i < v.length; i++) {
                while (n >= v[i]) {
                    s.append(r[i]);
                    n -= v[i];
                }
            }
            return s.toString();
        }
    }
}
