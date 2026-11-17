package xyz.haoduoyu.personal.offline;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/** Test-only loopback transport. Production ApiClient.ORIGIN is never changed. */
public final class Preview3BuiltinIntegration {
    private static final class FileStore implements LocalRepository.Store {
        private final Path file;
        FileStore(Path directory) throws Exception {
            file = directory.toRealPath().resolve("synthetic-local-state.json");
        }
        public JSONObject read() throws Exception {
            return Files.exists(file) ? new JSONObject(Files.readString(file, StandardCharsets.UTF_8)) : null;
        }
        public void write(JSONObject state) throws Exception {
            Path pending = file.resolveSibling("synthetic-local-state.pending");
            byte[] bytes = state.toString().getBytes(StandardCharsets.UTF_8);
            try (FileChannel channel = FileChannel.open(pending, StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            try { Files.move(pending, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(pending, file, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private static final class LoopbackTransport implements ApiClient.Transport {
        private final URI bridge;
        private final HttpClient client;
        int requests, writes, notePuts, receiptReads, injectedAfterWorkerCommit;
        boolean dropNextNoteReply, dropNextFutureMoveReply, dropNextLabelReply;
        int futureMoves, labelWrites;
        LoopbackTransport(String address) {
            bridge = URI.create(address);
            check("http".equals(bridge.getScheme()) && "127.0.0.1".equals(bridge.getHost())
                    && bridge.getPort() > 0 && bridge.getUserInfo() == null
                    && bridge.getQuery() == null && bridge.getFragment() == null,
                    "Test bridge must be an explicit 127.0.0.1 HTTP origin");
            client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .proxy(new ProxySelector() {
                        public List<Proxy> select(URI uri) { return List.of(Proxy.NO_PROXY); }
                        public void connectFailed(URI uri, SocketAddress address, IOException failure) { }
                    }).build();
        }
        public ApiClient.Response send(String method, String path, JSONObject body) throws Exception {
            return send(method,path,body,new JSONObject());
        }
        public ApiClient.Response send(String method, String path, JSONObject body, JSONObject headers) throws Exception {
            check(path.startsWith("/api/v1/") && !path.contains("\\") && !path.contains("#")
                    && !path.contains("/../") && !path.contains("\r") && !path.contains("\n"), "Invalid test API path");
            URI target = bridge.resolve(path);
            check(bridge.getScheme().equals(target.getScheme()) && bridge.getHost().equals(target.getHost())
                    && bridge.getPort() == target.getPort(), "Test request escaped loopback bridge");
            boolean writing = !"GET".equals(method) && !"HEAD".equals(method);
            HttpRequest.Builder builder = HttpRequest.newBuilder(target).timeout(Duration.ofSeconds(20))
                    .header("Accept", "application/json");
            for(String name:JsonUtil.keys(headers)) {
                check(("X-Note-Labels-Version".equals(name)&&"3".equals(headers.getString(name)))
                        ||("X-Note-Labels-Archive".equals(name)&&"1".equals(headers.getString(name))),"Unexpected protocol header");
                builder.header(name,headers.getString(name));
            }
            if (writing) {
                writes++;
                builder.header("Origin", ApiClient.ORIGIN).header("X-Public-Business", "1")
                        .header("Content-Type", "application/json; charset=utf-8");
            }
            if (path.contains("/operations/")) receiptReads++;
            boolean notePut = "PUT".equals(method) && path.matches("/api/v1/note-entries/[a-f0-9-]{36}");
            if (notePut) notePuts++;
            requests++;
            HttpRequest request = builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8)).build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JSONObject value = new JSONObject(response.body());
            if (dropNextNoteReply && notePut && response.statusCode() >= 200 && response.statusCode() < 300) {
                dropNextNoteReply = false;
                injectedAfterWorkerCommit++;
                throw new IOException("Synthetic application transport reply loss after actual Worker commit");
            }
            boolean futureMove="POST".equals(method)&&path.matches("/api/v1/unscheduled-todos/[a-f0-9-]{36}/(?:move|complete-today)");
            boolean labelWrite="POST".equals(method)&&path.equals("/api/v1/note-entries/labels");
            if(futureMove)futureMoves++;if(labelWrite)labelWrites++;
            if(response.statusCode()>=200&&response.statusCode()<300&&((dropNextFutureMoveReply&&futureMove)||(dropNextLabelReply&&labelWrite))){
                if(futureMove)dropNextFutureMoveReply=false;if(labelWrite)dropNextLabelReply=false;
                injectedAfterWorkerCommit++;throw new IOException("Synthetic reply loss after real future/label commit");
            }
            long retryAfter = response.headers().firstValue("Retry-After").map(text -> {
                try { return Math.max(0L, Long.parseLong(text) * 1000L); }
                catch (NumberFormatException unsupported) { return 0L; }
            }).orElse(0L);
            return new ApiClient.Response(response.statusCode(), value, retryAfter);
        }
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    private static JSONObject text(String value) { return new JSONObject().put("text", value); }
    private static JSONObject local(LocalRepository repository, String key) {
        return repository.snapshot().getJSONObject("entities").getJSONObject(key).getJSONObject("local");
    }
    private static int queued(LocalRepository repository) { return repository.snapshot().getJSONArray("operations").length(); }
    private static void clean(LocalRepository repository) {
        check(queued(repository) == 0, "Expected the native outbox to be fully acknowledged");
        JSONArray conflicts = repository.snapshot().getJSONArray("conflicts");
        for (int i = 0; i < conflicts.length(); i++) {
            check(conflicts.getJSONObject(i).optBoolean("resolved"), "Unexpected unresolved native conflict");
        }
    }
    private static void sync(LocalRepository repository, LoopbackTransport transport) throws Exception {
        new SyncEngine(repository, new ApiClient(transport)).run();
        clean(repository);
    }
    private static void consent(LocalRepository repository) throws Exception {
        repository.consentPublicUpload(ApiClient.ORIGIN, repository.snapshot().getString("scope_id"));
    }
    private static LocalRepository discover(FileStore store, LoopbackTransport transport) throws Exception {
        LocalRepository repository = new LocalRepository(store);
        new SyncEngine(repository, new ApiClient(transport)).run();
        check("public_consent_required".equals(repository.snapshot().getJSONObject("status").getString("code")),
                "Discovery must require explicit consent before uploads");
        check(transport.writes == 0, "Discovery performed a business write without consent");
        return repository;
    }
    private static void active(LocalRepository repository, String key, long version) {
        JSONObject row = repository.confirmed(key);
        check(row != null && row.getLong("version") == version && row.isNull("deleted_at"), "Confirmed active version is wrong");
        check(!repository.snapshot().getJSONObject("entities").getJSONObject(key).getBoolean("dirty"), "Confirmed row remains dirty");
    }
    private static void deleted(LocalRepository repository, String key, long version) {
        JSONObject row = repository.confirmed(key);
        check(row != null && row.getLong("version") == version && !row.isNull("deleted_at"), "Confirmed tombstone version is wrong");
    }

    public static void main(String[] args) throws Exception {
        check(args.length == 3, "Expected case, loopback bridge and private synthetic state directory");
        check("https://haoduoyu.xyz".equals(ApiClient.ORIGIN), "Production ApiClient.ORIGIN must remain unchanged");
        String scenario = args[0];
        FileStore store = new FileStore(Path.of(args[2]));
        LoopbackTransport transport = new LoopbackTransport(args[1]);
        LocalRepository repository;
        String date = LocalDate.now(ZoneId.of("Asia/Shanghai")).toString();

        if ("todo".equals(scenario)) {
            repository = new LocalRepository(store);
            String key = repository.create("todo", null, date, text("synthetic offline native todo"));
            repository.editTodoText(key, "synthetic edited unsent todo");
            new SyncEngine(repository, new ApiClient(transport)).run();
            check(transport.writes == 0 && queued(repository) == 1, "Unconsented local todo escaped or was lost");
            check("public_consent_required".equals(repository.snapshot().getJSONObject("status").getString("code")), "Missing consent status");
            consent(repository);
            sync(repository, transport);
            active(repository, key, 1);
            check("synthetic edited unsent todo".equals(local(repository, key).getString("text")), "Unsent title edit was lost");
            repository.setComplete(key, true);
            sync(repository, transport);
            active(repository, key, 2);
            check(local(repository, key).optInt("completed") == 1 || local(repository, key).optBoolean("completed"), "Completion did not round-trip");
            repository.remove(key);
            sync(repository, transport);
            deleted(repository, key, 3);
            repository.restore(key);
            sync(repository, transport);
            active(repository, key, 4);
            check("synthetic edited unsent todo".equals(local(repository, key).getString("text")), "Todo restore lost retained text");
        } else if ("note".equals(scenario)) {
            repository = discover(store, transport);
            consent(repository);
            String key = repository.create("note_entry", "life", date, text("synthetic native note 中文 😀"));
            sync(repository, transport);
            active(repository, key, 1);
            repository.edit(key, text("synthetic edited native note\nretained line"));
            sync(repository, transport);
            active(repository, key, 2);
            repository.remove(key);
            sync(repository, transport);
            deleted(repository, key, 3);
            repository.restore(key);
            sync(repository, transport);
            active(repository, key, 4);
            check("synthetic edited native note\nretained line".equals(local(repository, key).getString("text")), "Note restore lost retained text");
        } else if ("memo".equals(scenario)) {
            repository = discover(store, transport);
            consent(repository);
            String group = repository.create("memo_group", null, null, new JSONObject().put("title", "synthetic native group").put("position", 0));
            String groupId = local(repository, group).getString("source_id");
            String key = repository.create("memo_note", null, null, new JSONObject().put("title", "synthetic native memo")
                    .put("body", "synthetic native memo body 中文 😀").put("group_id", groupId).put("position", 0));
            sync(repository, transport);
            active(repository, group, 1);
            active(repository, key, 1);
            repository.edit(key, new JSONObject().put("title", "synthetic edited memo title").put("body", "synthetic edited memo body"));
            sync(repository, transport);
            active(repository, key, 2);
            repository.remove(key);
            sync(repository, transport);
            deleted(repository, key, 3);
            repository.restore(key);
            sync(repository, transport);
            active(repository, key, 4);
            check("synthetic edited memo body".equals(local(repository, key).getString("body")), "Memo restore lost retained body");
            check(groupId.equals(local(repository, key).getString("group_id")), "Memo restore changed group identity");
        } else if ("lost-note-reply".equals(scenario)) {
            repository = discover(store, transport);
            consent(repository);
            String key = repository.create("note_entry", "work", date, text("synthetic committed reply loss note"));
            transport.dropNextNoteReply = true;
            new SyncEngine(repository, new ApiClient(transport)).run();
            check(transport.injectedAfterWorkerCommit == 1 && queued(repository) == 1, "Committed response loss was not injected");
            JSONObject original = repository.snapshot().getJSONArray("operations").getJSONObject(0);
            check("frozen".equals(original.getString("status")) && original.has("wire"), "Original native request was not durable and frozen");
            String frozen = original.getJSONObject("wire").toString();
            String saveId = original.getJSONObject("wire").getJSONObject("body").getString("save_id");
            repository = new LocalRepository(new FileStore(Path.of(args[2])));
            JSONObject persisted = repository.snapshot().getJSONArray("operations").getJSONObject(0);
            check(frozen.equals(persisted.getJSONObject("wire").toString()), "Restart rewrote the original frozen request");
            check(saveId.equals(persisted.getJSONObject("wire").getJSONObject("body").getString("save_id")), "Restart changed save_id");
            sync(repository, transport);
            active(repository, key, 1);
            check(transport.notePuts == 1, "Native recovery resent the committed note mutation");
            check(transport.receiptReads >= 1, "Native recovery did not fetch the actual operation receipt");
            check("synthetic committed reply loss note".equals(local(repository, key).getString("text")), "Recovery lost committed note text");
        } else if("future-move-reply-loss".equals(scenario)) {
            repository=discover(store,transport);consent(repository);
            String key=repository.create("unscheduled_todo",null,null,text("native future retained intent"));
            sync(repository,transport);active(repository,key,1);
            String target=repository.moveFutureTodo(key,date);
            transport.dropNextFutureMoveReply=true;
            new SyncEngine(repository,new ApiClient(transport)).run();
            check(transport.injectedAfterWorkerCommit==1&&queued(repository)==1,"Actual future commit fault was not injected");
            String frozen=repository.snapshot().getJSONArray("operations").getJSONObject(0).getJSONObject("wire").toString();
            repository=new LocalRepository(new FileStore(Path.of(args[2])));
            check(frozen.equals(repository.snapshot().getJSONArray("operations").getJSONObject(0).getJSONObject("wire").toString()),"Restart changed future transition wire");
            sync(repository,transport);deleted(repository,key,2);active(repository,target,1);
            check(date.equals(local(repository,target).getString("date")),"Moved target date changed");
            check("native future retained intent".equals(local(repository,target).getString("text")),"Moved target lost text");
        } else if("labels-v3-reply-loss".equals(scenario)) {
            repository=discover(store,transport);consent(repository);
            String key=repository.create("note_entry","life",date,text("native labels preserved body").put("labels",new JSONArray().put("\u5de5\u4f5c")));
            transport.dropNextNoteReply=true;
            new SyncEngine(repository,new ApiClient(transport)).run();
            check(queued(repository)==1,"Expected durable v3 note request after lost committed reply");
            JSONObject frozen=repository.snapshot().getJSONArray("operations").getJSONObject(0).getJSONObject("wire");
            check("3".equals(frozen.getJSONObject("headers").getString("X-Note-Labels-Version")),"v3 protocol header was not frozen");
            String wire=frozen.toString();repository=new LocalRepository(new FileStore(Path.of(args[2])));
            check(wire.equals(repository.snapshot().getJSONArray("operations").getJSONObject(0).getJSONObject("wire").toString()),"Restart changed original v3 request");
            sync(repository,transport);active(repository,key,1);check(transport.notePuts==1,"Committed v3 note was blindly resent");
            LabelRepository labels=new LabelRepository(repository);
            new LabelSyncEngine(repository,new ApiClient(transport)).run();
            check(labels.labelsForNote(key).getBoolean("known"),"Full v3 labels were not hydrated");
            check(labels.labelsForNote(key).getJSONArray("labels").length()==1&&"\u5de5\u4f5c".equals(labels.labelsForNote(key).getJSONArray("labels").getString(0)),"Cross-category builtin-only set was lost through the legacy projection");
            String create=labels.enqueueCreate("native-registry-temp");transport.dropNextLabelReply=true;
            try{new LabelSyncEngine(repository,new ApiClient(transport)).run();throw new AssertionError("Missing committed label-create reply fault");}catch(IOException expected){}
            JSONObject original=labels.snapshot().getJSONArray("operations").getJSONObject(0).getJSONObject("wire");
            String saveId=original.getJSONObject("body").getString("save_id");
            repository=new LocalRepository(new FileStore(Path.of(args[2])));labels=new LabelRepository(repository);
            check(saveId.equals(labels.snapshot().getJSONArray("operations").getJSONObject(0).getJSONObject("wire").getJSONObject("body").getString("save_id")),"Label restart changed save_id");
            new LabelSyncEngine(repository,new ApiClient(transport)).run();check(labels.snapshot().getJSONArray("operations").length()==0,"Idempotent create did not recover");
            labels.enqueueConfirmed("delete","native-registry-temp",System.currentTimeMillis());transport.dropNextLabelReply=true;
            try{new LabelSyncEngine(repository,new ApiClient(transport)).run();throw new AssertionError("Missing committed delete reply fault");}catch(IOException expected){}
            int writes=transport.labelWrites;
            new LabelSyncEngine(repository,new ApiClient(transport)).run();
            check(transport.labelWrites==writes,"Uncertain destructive operation was automatically resent");
            check(labels.snapshot().getJSONArray("operations").length()==1,"Unknown destructive intent was discarded");
            check("native labels preserved body".equals(local(repository,key).getString("text")),"Label operation altered note body");
            clean(repository);
        } else {
            throw new IllegalArgumentException("Unknown synthetic integration case");
        }

        System.out.println(new JSONObject().put("status", "passed").put("case", scenario)
                .put("requests", transport.requests).put("business_writes", transport.writes)
                .put("note_puts", transport.notePuts).put("receipt_reads", transport.receiptReads)
                .put("injected_after_worker_commit", transport.injectedAfterWorkerCommit)
                .put("future_move_requests",transport.futureMoves).put("label_write_requests",transport.labelWrites)
                .put("operations_remaining", queued(repository))
                .put("store", "test-only atomic JSON file; not Android SQLite")
                .put("transport", "test-only java.net.http.HttpClient to 127.0.0.1; not AndroidApiTransport"));
    }
}
