package xyz.haoduoyu.personal.offline;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.UUID;
import org.json.JSONObject;

/** A private, immutable export copy. Never a source of edits or queued uploads. */
public final class DraftExportFile {
    private static final int LIMIT = 8 * 1024 * 1024;
    private DraftExportFile() { }

    public static String stage(File directory, String mime, String filename, String content) throws Exception {
        if (!("application/json".equals(mime) || "text/plain".equals(mime))) throw new IOException("不支持的草稿格式");
        if (filename == null || filename.isEmpty() || filename.contains("/") || filename.contains("\\") || filename.contains("\n") || filename.contains("\r") || filename.indexOf(0) >= 0) throw new IOException("文件名无效");
        if (content == null || !wellFormed(content)) throw new IOException("草稿包含无法完整导出的字符，请保留原文并核对");
        if (content.getBytes(StandardCharsets.UTF_8).length > LIMIT) throw new IOException("草稿副本超过 8 MiB，请先分段保留");
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("无法建立私有导出目录");
        String token = UUID.randomUUID().toString();
        JSONObject record = new JSONObject().put("version", 1).put("mime", mime).put("filename", filename)
                .put("content", content).put("sha256", digest(content));
        byte[] bytes = record.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > LIMIT * 2) throw new IOException("草稿副本过大");
        File temporary = File.createTempFile("preparing-", ".tmp", directory);
        try {
            try (FileOutputStream output = new FileOutputStream(temporary)) {
                output.write(bytes); output.flush(); output.getFD().sync();
            }
            if (!temporary.renameTo(path(directory, token))) throw new IOException("导出副本尚未保存");
        } finally { if (temporary.exists()) temporary.delete(); }
        return token;
    }

    public static JSONObject read(File directory, String token) throws Exception {
        File source = path(directory, token);
        if (!source.isFile() || source.length() > LIMIT * 2) throw new IOException("导出副本已失效，请重新选择草稿");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (FileInputStream input = new FileInputStream(source)) {
            byte[] buffer = new byte[8192]; int count;
            while ((count = input.read(buffer)) != -1) {
                if (bytes.size() + count > LIMIT * 2) throw new IOException("导出副本过大");
                bytes.write(buffer, 0, count);
            }
        }
        JSONObject record = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
        String content = record.getString("content"), mime = record.getString("mime");
        if (record.getInt("version") != 1 || !("text/plain".equals(mime) || "application/json".equals(mime))
                || !digest(content).equals(record.getString("sha256"))) throw new IOException("导出副本校验失败，原草稿仍保留");
        return record;
    }

    public static void discard(File directory, String token) {
        try { File file = path(directory, token); if (file.isFile()) file.delete(); } catch (Exception ignored) { }
    }

    public static void discardChecked(File directory, String token) throws IOException {
        // An invalid token cannot identify a staged draft file.
        if (!validToken(token)) return;
        File root = directory.getCanonicalFile(), file = path(root, token);
        if (!file.equals(new File(root, token + ".json"))) throw new IOException("导出路径无效");
        try {
            BasicFileAttributes attributes = Files.readAttributes(file.toPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile()) throw new IOException("冻结缓存不是普通文件");
        } catch (NoSuchFileException missing) {
            return;
        }
        Files.deleteIfExists(file.toPath());
    }

    private static boolean validToken(String token) {
        return token != null && token.matches("[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}");
    }

    private static File path(File directory, String token) throws IOException {
        if (!validToken(token)) throw new IOException("导出请求无效");
        File root = directory.getCanonicalFile(), file = new File(root, token + ".json").getCanonicalFile();
        if (!root.equals(file.getParentFile())) throw new IOException("导出路径无效");
        return file;
    }

    private static boolean wellFormed(String text) {
        for (int i=0;i<text.length();i++) {
            char value=text.charAt(i);
            if (Character.isHighSurrogate(value)) { if (++i>=text.length() || !Character.isLowSurrogate(text.charAt(i))) return false; }
            else if (Character.isLowSurrogate(value)) return false;
        }
        return true;
    }

    private static String digest(String text) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        StringBuilder result = new StringBuilder();
        for (byte value : hash) result.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        return result.toString();
    }
}
