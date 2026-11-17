package xyz.haoduoyu.personal.modules;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Validates the existing publication export without changing or returning its cell contents. */
public final class PublicationCsv {
    public static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final String[] COLUMNS = {"id", "account_name", "platform", "title", "url",
            "published_at", "started_at", "duration_seconds", "production_mode", "summary", "notes"};
    private PublicationCsv() {}

    /**
     * Returns metadata only. row_count excludes the header. The caller's original bytes,
     * including BOM, quoting and server-provided spreadsheet formula protections, remain
     * untouched. Records use RFC 4180 CRLF separators; quoted cells may contain CR or LF.
     */
    public static JSONObject inspect(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length < 3 || bytes.length > MAX_BYTES)
            throw new IOException("CSV 文件为空或超出 4 MiB 上限");
        if ((bytes[0] & 255) != 0xef || (bytes[1] & 255) != 0xbb || (bytes[2] & 255) != 0xbf)
            throw new IOException("CSV 缺少 UTF-8 BOM 标记");
        final String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, 3, bytes.length - 3)).toString();
        } catch (CharacterCodingException invalid) {
            throw new IOException("CSV 不是完整 UTF-8 文本", invalid);
        }
        if (text.isEmpty() || text.indexOf('\0') >= 0) throw new IOException("CSV 内容无效");
        int records = validateRecords(text);
        try {
            return new JSONObject().put("byte_length", bytes.length).put("row_count", records - 1)
                    .put("sha256", sha256(bytes)).put("column_count", COLUMNS.length)
                    .put("format", "haoduoyu-publications-csv-v1");
        } catch (JSONException invalid) {
            throw new IOException("无法生成 CSV 文件信息", invalid);
        }
    }

    private static int validateRecords(String text) throws IOException {
        int position = 0, records = 0;
        while (position < text.length()) {
            int columns = 0;
            boolean finishedRecord = false;
            while (!finishedRecord) {
                if (columns >= COLUMNS.length) throw invalid();
                StringBuilder header = records == 0 ? new StringBuilder() : null;
                if (position < text.length() && text.charAt(position) == '"') {
                    position++;
                    boolean closed = false;
                    while (position < text.length()) {
                        char current = text.charAt(position++);
                        if (current == '"') {
                            if (position < text.length() && text.charAt(position) == '"') {
                                position++;
                            } else {
                                closed = true;
                                break;
                            }
                        }
                        appendHeader(header, columns, current);
                    }
                    if (!closed) throw invalid();
                    // A closing quote must be followed by delimiter, record end, or EOF.
                    if (position < text.length() && text.charAt(position) != ','
                            && text.charAt(position) != '\r') throw invalid();
                } else {
                    while (position < text.length()) {
                        char current = text.charAt(position);
                        if (current == ',' || current == '\r') break;
                        if (current == '"' || current == '\n') throw invalid();
                        appendHeader(header, columns, current);
                        position++;
                    }
                }
                if (header != null && !COLUMNS[columns].contentEquals(header)) throw invalid();
                columns++;
                if (position == text.length()) {
                    finishedRecord = true;
                } else if (text.charAt(position) == ',') {
                    position++;
                    // Even a final comma represents an empty final field.
                } else if (text.charAt(position) == '\r') {
                    if (position + 1 >= text.length() || text.charAt(position + 1) != '\n') throw invalid();
                    position += 2;
                    finishedRecord = true;
                } else {
                    throw invalid();
                }
            }
            if (columns != COLUMNS.length) throw invalid();
            records++;
        }
        return records;
    }

    private static void appendHeader(StringBuilder header, int column, char current) throws IOException {
        if (header == null) return;
        if (header.length() >= COLUMNS[column].length()) throw invalid();
        header.append(current);
    }

    private static IOException invalid() {
        return new IOException("CSV 表头、列数或引号结构不完整，未接受此文件");
    }

    private static String sha256(byte[] bytes) throws IOException {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            char[] hex = new char[digest.length * 2];
            char[] alphabet = "0123456789abcdef".toCharArray();
            for (int i = 0; i < digest.length; i++) {
                hex[i * 2] = alphabet[(digest[i] & 255) >>> 4];
                hex[i * 2 + 1] = alphabet[digest[i] & 15];
            }
            return new String(hex);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IOException("无法校验 CSV 文件摘要", unavailable);
        }
    }
}
