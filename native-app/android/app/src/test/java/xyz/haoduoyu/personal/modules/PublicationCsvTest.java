package xyz.haoduoyu.personal.modules;

import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;

import static org.junit.Assert.*;

public final class PublicationCsvTest {
    private static final String HEADER = "id,account_name,platform,title,url,published_at,started_at,duration_seconds,production_mode,summary,notes";
    private static final String QUOTED_HEADER = "\"id\",\"account_name\",\"platform\",\"title\",\"url\",\"published_at\",\"started_at\",\"duration_seconds\",\"production_mode\",\"summary\",\"notes\"";

    @Test public void actualBackendShapePreservesBomQuotingUnicodeAndExactBytes() throws Exception {
        byte[] bytes = csv(QUOTED_HEADER + "\r\n" + row("synthetic-1", "好多鱼🐟", "知乎", "逗号,与\"引号\"",
                "https://example.invalid/article", "2026-11-08T12:00:00Z", "", "60", "native", "首行\r\n次行\n末行", "备注"));
        byte[] original = bytes.clone();
        JSONObject metadata = PublicationCsv.inspect(bytes);
        assertEquals(bytes.length, metadata.getInt("byte_length"));
        assertEquals(1, metadata.getInt("row_count"));
        assertEquals(11, metadata.getInt("column_count"));
        assertEquals("haoduoyu-publications-csv-v1", metadata.getString("format"));
        assertEquals(hex(MessageDigest.getInstance("SHA-256").digest(original)), metadata.getString("sha256"));
        assertEquals(5, metadata.length());
        assertFalse(metadata.toString().contains("好多鱼"));
        assertArrayEquals(original, bytes);
    }

    @Test public void headerOnlyAndOptionalTrailingCrlfHaveZeroRows() throws Exception {
        for (String header : new String[]{HEADER, QUOTED_HEADER}) {
            assertEquals(0, PublicationCsv.inspect(csv(header)).getInt("row_count"));
            assertEquals(0, PublicationCsv.inspect(csv(header + "\r\n")).getInt("row_count"));
        }
    }

    @Test public void countsRecordsNotNewlinesAndAcceptsEmptyFields() throws Exception {
        String data = HEADER + "\r\n" + ",,,,,,,,,," + "\r\n"
                + row("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "embedded\n\r\r\nlines") + "\r\n";
        assertEquals(2, PublicationCsv.inspect(csv(data)).getInt("row_count"));
    }

    @Test public void leavesFormulaSafetyPrefixesAndWhitespaceCompletelyUntouched() throws Exception {
        byte[] bytes = csv(QUOTED_HEADER + "\r\n" + row("'=1+1", "'+1", "'-2", "'@SUM(A1)", "'\tformula", "'\rformula",
                "'  =1", "' \n +2", "already plain", "'quoted", "='not evaluated'"));
        byte[] before = bytes.clone();
        assertEquals(1, PublicationCsv.inspect(bytes).getInt("row_count"));
        assertArrayEquals(before, bytes);
    }

    @Test public void rejectsMissingRepeatedWrongAndReorderedHeaders() throws Exception {
        for (String invalid : new String[]{"", "\r\n", "id", ",,,,,,,,,,", HEADER.replace("account_name", "id"),
                HEADER.replace("notes", "extra"), HEADER.replace("id,account_name", "account_name,id"),
                HEADER + ",extra", HEADER.substring(0, HEADER.lastIndexOf(',')), "\ufeff" + HEADER}) reject(csv(invalid));
        reject(HEADER.getBytes(StandardCharsets.UTF_8));
        reject(new byte[0]);
        reject(null);
    }

    @Test public void rejectsIncompleteRowsExtraColumnsAndBlankRecords() throws Exception {
        for (String invalid : new String[]{"a,b", ",,,,,,,,,", ",,,,,,,,,,,", "", "\r\n"}) {
            // A single trailing CRLF terminates the header; a further blank record is invalid.
            reject(csv(HEADER + "\r\n" + (invalid.isEmpty() ? "\r\n" : invalid)));
        }
    }

    @Test public void rejectsBrokenQuotedFieldsAndNonRfcRecordSeparators() throws Exception {
        for (String invalid : new String[]{"\"unclosed,,,,,,,,,,", "\"closed\"x,,,,,,,,,,", "plain\"quote,,,,,,,,,,",
                "\"closed\" ,,,,,,,,,,", "\"\"\"", ",,,,,,,,,,\r", ",,,,,,,,,,\n", "\"ok\"\n,,,,,,,,,,"})
            reject(csv(HEADER + "\r\n" + invalid));
        reject(csv(HEADER + "\n" + ",,,,,,,,,,"));
    }

    @Test public void rejectsNulAndInvalidOrTruncatedUtf8() throws Exception {
        reject(csv(HEADER + "\r\n" + row("\0", "", "", "", "", "", "", "", "", "", "")));
        for (byte[] bad : new byte[][]{{(byte) 0xc0, (byte) 0x80}, {(byte) 0xc3}, {(byte) 0xed, (byte) 0xa0, (byte) 0x80}, {(byte) 0xff}}) {
            byte[] prefix = csv(HEADER + "\r\n");
            byte[] broken = Arrays.copyOf(prefix, prefix.length + bad.length);
            System.arraycopy(bad, 0, broken, prefix.length, bad.length);
            reject(broken);
        }
    }

    @Test public void enforcesFourMibBudgetWithoutChangingRejectedInput() throws Exception {
        byte[] excess = new byte[PublicationCsv.MAX_BYTES + 1];
        excess[0] = (byte) 0xef; excess[1] = (byte) 0xbb; excess[2] = (byte) 0xbf;
        reject(excess);
        byte[] prefix = csv(HEADER + "\r\n,,,,,,,,,,");
        byte[] exact = Arrays.copyOf(prefix, PublicationCsv.MAX_BYTES);
        Arrays.fill(exact, prefix.length, exact.length, (byte) 'x');
        assertEquals(PublicationCsv.MAX_BYTES, PublicationCsv.inspect(exact).getInt("byte_length"));
        assertEquals(1, PublicationCsv.inspect(exact).getInt("row_count"));
    }

    private static byte[] csv(String text) { return ("\ufeff" + text).getBytes(StandardCharsets.UTF_8); }
    private static String row(String... cells) {
        StringBuilder result = new StringBuilder();
        for (String cell : cells) {
            if (result.length() > 0) result.append(',');
            result.append('"').append(cell.replace("\"", "\"\"")).append('"');
        }
        return result.toString();
    }
    private static void reject(byte[] bytes) throws Exception {
        byte[] before = bytes == null ? null : bytes.clone();
        try { PublicationCsv.inspect(bytes); fail("Expected CSV rejection"); }
        catch (IOException expected) { assertArrayEquals(before, bytes); }
    }
    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder();
        for (byte value : bytes) result.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        return result.toString();
    }
}
