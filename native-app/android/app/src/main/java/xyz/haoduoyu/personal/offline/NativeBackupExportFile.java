package xyz.haoduoyu.personal.offline;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.*;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Iterator;
import java.util.Locale;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;

/** Private frozen main-repository copy, never an import, authorization, or upload source.
 * The sidecar digest detects cache damage only. It is NOT authentication and is not
 * added to the existing v1 exported JSON. Ordinary prose is never searched for secrets. */
public final class NativeBackupExportFile {
    public static final int MAX_BYTES = 40 * 1024 * 1024;
    private static final int MAX_DEPTH = 64, MAX_NODES = 1000000;
    private NativeBackupExportFile() { }
    public static final class TooLarge extends IOException { public TooLarge() { super("备份超过 40 MiB 或结构安全上限；未截断，原数据保留"); } }
    public static final class Credentials extends IOException { public Credentials() { super("备份含异常凭据字段；未导出，原数据保留，请先核对"); } }

    /** frozenState must be a detached, exclusively owned snapshot frozen before destination selection. */
    public static String stage(File directory, JSONObject frozenState, String exportedAt) throws Exception {
        return stage(directory, frozenState, exportedAt, null);
    }
    /** Optional module extension remains inert and byte-retainable by existing v1 archive readers. */
    public static String stage(File directory, JSONObject frozenState, String exportedAt, JSONObject independentModules) throws Exception {
        if (frozenState == null) throw new IOException("缺少冻结副本");
        JSONObject backup=new JSONObject().put("format","haoduoyu-native-backup").put("version",1).put("exported_at",exportedAt).put("state",frozenState);
        if(independentModules!=null)backup.put("independent_modules",independentModules);
        return stageDocument(directory,backup);
    }
    /** A separate root family, never an omitted or fake empty core state. */
    public static String stageModule(File directory,JSONObject document) throws Exception {
        xyz.haoduoyu.personal.modules.SelectedModuleBackup.validate(document);
        return stageDocument(directory,document);
    }
    private static String stageDocument(File directory,JSONObject backup) throws Exception {
        Instant.parse(backup.getString("exported_at"));
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("无法建立私有导出目录");
        String token = UUID.randomUUID().toString();
        File temporary = File.createTempFile("preparing-", ".tmp", directory);
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            LimitedOutput bounded;
            try (FileOutputStream file = new FileOutputStream(temporary)) {
                bounded = new LimitedOutput(file, hash);
                Writer text = new BufferedWriter(new OutputStreamWriter(bounded, StandardCharsets.UTF_8), 8192);
                new JsonWriter(text).value(backup, 0);
                text.flush(); file.getFD().sync();
            }
            if (!temporary.renameTo(path(directory, token, ".json"))) throw new IOException("冻结副本尚未保存");
            String metadata = "native-backup-cache-v1\n" + token + "\n" + bounded.count + "\n" + hex(hash.digest()) + "\n";
            try (FileOutputStream output = new FileOutputStream(path(directory, token, ".meta"))) {
                output.write(metadata.getBytes(StandardCharsets.US_ASCII)); output.flush(); output.getFD().sync();
            }
            read(directory, token); // Verify actual private bytes before offering a destination.
            return token;
        } catch (Exception failure) { discard(directory, token); throw failure; }
        catch (OutOfMemoryError exhausted) { discard(directory, token); throw exhausted; }
        finally { if (temporary.exists()) temporary.delete(); }
    }

    public static byte[] read(File directory, String token) throws Exception {
        byte[] metadata = boundedRead(path(directory, token, ".meta"), 256);
        String[] fields = new String(metadata, StandardCharsets.US_ASCII).split("\n", -1);
        if (fields.length != 5 || !"native-backup-cache-v1".equals(fields[0]) || !token.equals(fields[1])
                || !fields[2].matches("[1-9][0-9]{0,8}") || !fields[3].matches("[a-f0-9]{64}") || !fields[4].isEmpty())
            throw new IOException("冻结副本校验失败");
        int length = Integer.parseInt(fields[2]);
        if (length > MAX_BYTES) throw new TooLarge();
        byte[] bytes = boundedRead(path(directory, token, ".json"), MAX_BYTES);
        if (length != bytes.length || !fields[3].equals(hex(MessageDigest.getInstance("SHA-256").digest(bytes))))
            throw new IOException("冻结副本已损坏或被截断");
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
        ByteBuffer input = ByteBuffer.wrap(bytes); CharBuffer output = CharBuffer.allocate(8192);
        while (true) {
            CoderResult result = decoder.decode(input, output, true);
            if (result.isError()) result.throwException();
            if (result.isUnderflow()) break;
            output.clear();
        }
        return bytes;
    }

    public static void discard(File directory, String token) {
        for (String suffix : new String[]{".json", ".meta"}) {
            try { File file = path(directory, token, suffix); if (file.isFile()) file.delete(); } catch (Exception ignored) { }
        }
    }

    /** Explicit acknowledgment needs to distinguish confirmed cleanup from a failed deletion. */
    public static void discardChecked(File directory, String token) throws IOException {
        File root = directory.getCanonicalFile();
        for (String suffix : new String[]{".json", ".meta"}) {
            File file = new File(root, token + suffix);
            if (!file.equals(path(root, token, suffix))) throw new IOException("导出路径无效");
            try {
                BasicFileAttributes attributes = Files.readAttributes(file.toPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!attributes.isRegularFile()) throw new IOException("冻结缓存不是普通文件");
            } catch (NoSuchFileException missing) {
                continue;
            }
            Files.deleteIfExists(file.toPath());
        }
    }

    private static byte[] boundedRead(File source, int limit) throws IOException {
        long size = source.length();
        if (!source.isFile() || size <= 0 || size > limit) throw new IOException("冻结副本丢失或超限");
        byte[] result = new byte[(int)size];
        try (FileInputStream input = new FileInputStream(source)) {
            int offset = 0;
            while (offset < result.length) { int count = input.read(result, offset, result.length - offset); if (count < 0) throw new IOException("冻结副本被截断"); offset += count; }
            if (input.read() != -1) throw new IOException("冻结副本长度改变");
        }
        return result;
    }
    private static File path(File directory, String token, String suffix) throws IOException {
        if (token == null || !token.matches("[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}")) throw new IOException("导出请求无效");
        File root = directory.getCanonicalFile(), file = new File(root, token + suffix).getCanonicalFile();
        if (!root.equals(file.getParentFile())) throw new IOException("导出路径无效");
        return file;
    }
    private static String hex(byte[] hash) {
        StringBuilder out = new StringBuilder(64);
        for (byte value : hash) out.append(String.format(Locale.ROOT, "%02x", value & 255));
        return out.toString();
    }
    private static final class LimitedOutput extends OutputStream {
        final OutputStream output; final MessageDigest digest; int count;
        LimitedOutput(OutputStream output, MessageDigest digest) { this.output = output; this.digest = digest; }
        @Override public void write(int value) throws IOException { write(new byte[]{(byte)value}, 0, 1); }
        @Override public void write(byte[] bytes, int offset, int length) throws IOException {
            if (length > MAX_BYTES - count) throw new TooLarge();
            output.write(bytes, offset, length); digest.update(bytes, offset, length); count += length;
        }
    }
    private static final class JsonWriter {
        final Writer out; int nodes;
        JsonWriter(Writer out) { this.out = out; }
        void value(Object value, int depth) throws Exception {
            if (++nodes > MAX_NODES || depth > MAX_DEPTH) throw new TooLarge();
            if (value == null || value == JSONObject.NULL) { out.write("null"); return; }
            if (value instanceof JSONObject) {
                JSONObject object = (JSONObject)value; out.write('{'); boolean first = true;
                for (Iterator<String> keys = object.keys(); keys.hasNext();) {
                    String key = keys.next(); checkField(key);
                    Object member = object.opt(key);
                    if ("headers".equalsIgnoreCase(key)) checkHeaders(member);
                    if (!first) out.write(','); first = false; string(key); out.write(':'); value(member, depth + 1);
                }
                out.write('}');
            } else if (value instanceof JSONArray) {
                JSONArray array = (JSONArray)value; out.write('[');
                for (int i = 0; i < array.length(); i++) { if (i != 0) out.write(','); value(array.opt(i), depth + 1); }
                out.write(']');
            } else if (value instanceof String) string((String)value);
            else if (value instanceof Boolean) out.write(value.toString());
            else if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long
                    || value instanceof Float || value instanceof Double || value instanceof java.math.BigInteger || value instanceof java.math.BigDecimal) {
                String number = JSONObject.numberToString((Number)value);
                if (number.length() > MAX_BYTES) throw new TooLarge(); out.write(number);
            } else throw new IOException("备份含不支持的原值，未替换或截断");
        }
        void string(String text) throws Exception {
            if (text.length() > MAX_BYTES) throw new TooLarge(); out.write('"');
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (Character.isHighSurrogate(c)) {
                    if (i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(i + 1))) throw new IOException("备份含无效 Unicode");
                    out.write(c); out.write(text.charAt(++i));
                } else if (Character.isLowSurrogate(c)) throw new IOException("备份含无效 Unicode");
                else if (c == '"' || c == '\\') { out.write('\\'); out.write(c); }
                else if (c < 0x20) { final char[] hex = "0123456789abcdef".toCharArray(); out.write("\\u00"); out.write(hex[c >>> 4]); out.write(hex[c & 15]); }
                else out.write(c);
            }
            out.write('"');
        }
    }
    private static void checkField(String key) throws IOException {
        if (key.length() > 4096) throw new TooLarge();
        String name = key.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        if (name.endsWith("password") || name.endsWith("passwd") || name.endsWith("passphrase")
                || name.endsWith("credential") || name.endsWith("credentials") || name.endsWith("secret") || name.equals("secrets")
                || name.endsWith("secretkey") || name.endsWith("authorization") || name.endsWith("cookie") || name.endsWith("cookies")
                || name.equals("csrf") || name.endsWith("csrftoken") || name.endsWith("xsrftoken") || name.equals("token")
                || name.endsWith("accesstoken") || name.endsWith("refreshtoken") || name.endsWith("sessiontoken") || name.endsWith("authtoken")
                || name.endsWith("idtoken") || name.endsWith("bearertoken") || name.endsWith("apitoken") || name.endsWith("recoverytoken")
                || name.endsWith("recoverycode") || name.endsWith("recoverycodes") || name.endsWith("authenticationpin")
                || name.endsWith("apikey") || name.endsWith("privatekey") || name.equals("session") || name.equals("sessionid")
                || name.equals("auth") || name.equals("authentication")) throw new Credentials();
    }
    private static void checkHeaders(Object value) throws IOException {
        if (!(value instanceof JSONObject)) throw new Credentials();
        JSONObject headers = (JSONObject)value;
        for (Iterator<String> keys = headers.keys(); keys.hasNext();) {
            String name = keys.next(); Object header = headers.opt(name);
            if (!("X-Note-Labels-Version".equals(name) && "3".equals(header)
                    || "X-Note-Labels-Archive".equals(name) && "1".equals(header))) throw new Credentials();
        }
    }
}
