package xyz.haoduoyu.personal.modules;

import android.content.Context;
import android.util.AtomicFile;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;
import xyz.haoduoyu.personal.offline.JsonUtil;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.Set;

/** Re-fetchable module snapshots, independent of the core database and drafts. */
public final class ModuleCache {
    public static final long MAX_ENTRY_BYTES = 16L * 1024 * 1024;
    public static final long MAX_CACHE_BYTES = 64L * 1024 * 1024;
    private static final int FORMAT_VERSION = 1;
    private static final int MAX_META_BYTES = 4096;
    private static final int MAX_NOTE_BYTES = 16384;
    private static final Object FILES_LOCK = new Object();
    private final File ownerDirectory;
    private final long entryBudget, cacheBudget;
    private final AtomicFactory atomicFiles;

    interface AtomicFactory { AtomicFile create(File file); }

    public static final class Entry {
        public final String scope, key;
        public final ModuleData data;
        public final long fetchedAt;
        private Entry(String scope, String key, ModuleData data, long fetchedAt) {
            this.scope = scope; this.key = key; this.data = data; this.fetchedAt = fetchedAt;
        }
    }

    public ModuleCache(Context context) {
        this(context, MAX_ENTRY_BYTES, MAX_CACHE_BYTES, AtomicFile::new);
    }

    /** Small budgets and a deterministic AtomicFile fault seam for synthetic tests. */
    ModuleCache(Context context, long entryBudget, long cacheBudget, AtomicFactory atomicFiles) {
        if (context == null || entryBudget < 1 || cacheBudget < entryBudget || atomicFiles == null)
            throw new IllegalArgumentException("Invalid module cache configuration");
        ownerDirectory = context.getApplicationContext().getNoBackupFilesDir();
        this.entryBudget = entryBudget; this.cacheBudget = cacheBudget; this.atomicFiles = atomicFiles;
    }

    /** Missing snapshots return null. Invalid snapshots throw and remain available for inspection. */
    public Entry read(String scope, String key) throws IOException {
        validateMeta(scope, "scope"); validateMeta(key, "key");
        synchronized (FILES_LOCK) {
            File directory = keyDirectory(key, false);
            if (directory == null) return null;
            return readFile(new File(directory, digest(utf8(scope)) + ".json"), scope, key);
        }
    }

    /** Offline fallback only: the caller must enforce whether a previous identity may be shown. */
    public Entry readLast(String key) throws IOException {
        validateMeta(key, "key");
        synchronized (FILES_LOCK) {
            File directory = keyDirectory(key, false);
            if (directory == null) return null;
            File[] children = directory.listFiles();
            if (children == null) throw failure("Cannot inspect module cache");
            Set<String> bases = new HashSet<>();
            for (File child : children) {
                String name = child.getName();
                if (name.matches("[a-f0-9]{64}\\.json(?:\\.bak)?"))
                    bases.add(name.endsWith(".bak") ? name.substring(0, name.length() - 4) : name);
            }
            Entry latest = null;
            for (String name : bases) {
                Entry entry = readFile(new File(directory, name), null, key);
                if (entry != null && (latest == null || entry.fetchedAt > latest.fetchedAt
                        || (entry.fetchedAt == latest.fetchedAt && entry.scope.compareTo(latest.scope) < 0))) latest = entry;
            }
            return latest;
        }
    }

    /** Partial responses never replace a complete snapshot. No cache eviction touches user data. */
    public void write(String scope, String key, ModuleData data, long fetchedAt) throws IOException {
        validateMeta(scope, "scope"); validateMeta(key, "key");
        if (data == null || data.payload == null || !data.complete)
            throw failure("Only complete module responses can be cached; previous snapshot retained");
        if (fetchedAt < 0) throw failure("Invalid module fetch timestamp");
        String note = data.note == null ? "" : data.note;
        if (utf8(note).length > MAX_NOTE_BYTES) throw failure("Module cache note is too large");
        final byte[] encoded;
        try {
            // Normalize numbers before hashing, and detach mutable caller JSON.
            byte[] payloadBytes = jsonBytes(data.payload);
            if (payloadBytes.length > entryBudget) throw failure("Module snapshot exceeds the per-entry cache budget");
            JSONObject payload = parseObject(payloadBytes);
            JSONObject record = new JSONObject().put("formatVersion", FORMAT_VERSION).put("scope", scope)
                    .put("key", key).put("fetchedAt", fetchedAt).put("complete", true)
                    .put("note", note).put("payload", payload);
            record.put("sha256", digest(jsonBytes(record)));
            encoded = jsonBytes(record);
        } catch (JSONException | IllegalArgumentException invalid) {
            throw new IOException("Invalid module cache JSON; previous snapshot retained", invalid);
        }
        if (encoded.length > entryBudget) throw failure("Module snapshot exceeds the per-entry cache budget");
        synchronized (FILES_LOCK) {
            File directory = keyDirectory(key, true);
            File target = new File(directory, digest(utf8(scope)) + ".json");
            checkAtomicPaths(target);
            // Count old/base/backup/new files too: reserve space for the complete atomic replacement.
            // A full budget rejects the write rather than deleting a last complete snapshot.
            long occupied = occupiedBytes(directory.getParentFile());
            if (occupied > cacheBudget - encoded.length)
                throw failure("Module cache budget is full; new snapshot was not saved and previous snapshots remain");
            AtomicFile atomic = atomicFiles.create(target);
            FileOutputStream stream = null;
            try {
                stream = atomic.startWrite();
                stream.write(encoded);
                stream.getFD().sync();
                atomic.finishWrite(stream);
                stream = null;
                // AtomicFile can log a failed rename without throwing. Never report an old or
                // incomplete file as the successfully saved new snapshot.
                verifyWritten(atomic, encoded);
            } catch (IOException | RuntimeException error) {
                try { atomic.failWrite(stream); } catch (RuntimeException restore) { error.addSuppressed(restore); }
                throw new IOException("Module cache write failed; previous snapshot retained", error);
            }
        }
    }

    private static void verifyWritten(AtomicFile atomic, byte[] expected) throws IOException {
        try (FileInputStream input = atomic.openRead()) {
            byte[] block = new byte[8192]; int offset = 0, count;
            while ((count = input.read(block)) != -1) {
                if (offset > expected.length - count) throw failure("Module cache commit verification failed");
                for (int i = 0; i < count; i++)
                    if (block[i] != expected[offset + i]) throw failure("Module cache commit verification failed");
                offset += count;
            }
            if (offset != expected.length) throw failure("Module cache commit verification failed");
        }
    }

    private Entry readFile(File file, String expectedScope, String expectedKey) throws IOException {
        checkAtomicPaths(file);
        if (!file.exists() && !new File(file.getPath() + ".bak").exists()) return null;
        byte[] bytes;
        try (FileInputStream stream = atomicFiles.create(file).openRead()) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] block = new byte[8192]; int count;
            while ((count = stream.read(block)) != -1) {
                if (buffer.size() > entryBudget - count) throw failure("Module snapshot exceeds the per-entry cache budget");
                buffer.write(block, 0, count);
            }
            bytes = buffer.toByteArray();
        }
        try {
            JSONObject record = parseObject(bytes);
            if (record.length() != 8 || !integer(record.opt("formatVersion"))
                    || record.getLong("formatVersion") != FORMAT_VERSION
                    || !(record.opt("scope") instanceof String) || !(record.opt("key") instanceof String)
                    || !integer(record.opt("fetchedAt")) || record.getLong("fetchedAt") < 0
                    || !Boolean.TRUE.equals(record.opt("complete")) || !(record.opt("note") instanceof String)
                    || record.optJSONObject("payload") == null || !(record.opt("sha256") instanceof String))
                throw failure("Invalid module cache envelope");
            String scope = record.getString("scope"), key = record.getString("key");
            validateMeta(scope, "scope"); validateMeta(key, "key");
            if (!key.equals(expectedKey) || (expectedScope != null && !scope.equals(expectedScope))
                    || !file.getName().equals(digest(utf8(scope)) + ".json"))
                throw failure("Module cache namespace does not match");
            String note = record.getString("note"), expectedHash = record.getString("sha256");
            if (utf8(note).length > MAX_NOTE_BYTES || !expectedHash.matches("[a-f0-9]{64}"))
                throw failure("Invalid module cache metadata");
            record.remove("sha256");
            if (!digest(jsonBytes(record)).equals(expectedHash)) throw failure("Module cache checksum does not match");
            return new Entry(scope, key, new ModuleData(record.getJSONObject("payload"), true, note), record.getLong("fetchedAt"));
        } catch (JSONException | IllegalArgumentException invalid) {
            throw new IOException("Module cache is damaged; core data is unchanged", invalid);
        }
    }

    private File keyDirectory(String key, boolean create) throws IOException {
        // Context may legitimately use an Android /data/user/0 alias; trust its canonical app-owned base only.
        File base = ownerDirectory.getCanonicalFile();
        File root = new File(base, "module-cache-v1");
        checkPath(root);
        if (!root.exists()) {
            if (!create) return null;
            if (!root.mkdir() && !root.isDirectory()) throw failure("Cannot create module cache directory");
        }
        if (!root.isDirectory()) throw failure("Module cache directory is unavailable");
        File directory = new File(root, digest(utf8(key)));
        checkPath(directory);
        if (!directory.exists()) {
            if (!create) return null;
            if (!directory.mkdir() && !directory.isDirectory()) throw failure("Cannot create module cache namespace");
        }
        if (!directory.isDirectory()) throw failure("Module cache namespace is unavailable");
        return directory;
    }

    private static void checkPath(File file) throws IOException {
        if (!file.getCanonicalFile().equals(file.getAbsoluteFile())) throw failure("Module cache path is redirected");
    }
    private static void checkAtomicPaths(File file) throws IOException {
        for (String suffix : new String[]{"", ".bak", ".new"}) {
            File candidate = new File(file.getPath() + suffix);
            checkPath(candidate);
            if (candidate.exists() && !candidate.isFile()) throw failure("Module cache file is unavailable");
        }
    }
    private static long occupiedBytes(File directory) throws IOException {
        checkPath(directory);
        File[] files = directory.listFiles();
        if (files == null) throw failure("Cannot measure module cache budget");
        long total = 0;
        for (File file : files) {
            checkPath(file);
            long size = file.isDirectory() ? occupiedBytes(file) : file.length();
            if (size < 0 || total > Long.MAX_VALUE - size) throw failure("Invalid module cache budget");
            total += size;
        }
        return total;
    }
    private static boolean integer(Object value) { return value instanceof Integer || value instanceof Long; }
    private static void validateMeta(String value, String name) throws IOException {
        if (value == null || value.isEmpty() || utf8(value).length > MAX_META_BYTES || value.indexOf('\0') >= 0)
            throw failure("Invalid module cache " + name);
        // Reject unpaired UTF-16 rather than mapping different identities to UTF-8 replacement characters.
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i >= value.length() || !Character.isLowSurrogate(value.charAt(i))) throw failure("Invalid module cache " + name);
            } else if (Character.isLowSurrogate(c)) throw failure("Invalid module cache " + name);
        }
    }
    private static JSONObject parseObject(byte[] bytes) throws IOException, JSONException {
        String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        JSONTokener parser = new JSONTokener(text);
        Object value = parser.nextValue();
        if (!(value instanceof JSONObject) || parser.nextClean() != 0) throw failure("Invalid module cache JSON document");
        return (JSONObject) value;
    }
    private static byte[] jsonBytes(JSONObject value) {
        String source = JsonUtil.canonical(value); StringBuilder safe = new StringBuilder(source.length());
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            if (Character.isHighSurrogate(c) && i + 1 < source.length() && Character.isLowSurrogate(source.charAt(i + 1)))
                safe.append(c).append(source.charAt(++i));
            else if (Character.isSurrogate(c)) safe.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
            else safe.append(c);
        }
        return utf8(safe.toString());
    }
    private static byte[] utf8(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    private static String digest(byte[] value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value); StringBuilder hex = new StringBuilder(64);
            for (byte item : digest) hex.append(String.format(java.util.Locale.ROOT, "%02x", item & 255));
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    private static IOException failure(String message) { return new IOException(message); }
}
