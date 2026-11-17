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
public final class Preview3TodoIntegration {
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

    private static JSONObject template(TodoFeatures features,String date,String id) throws Exception {
        JSONArray rows=features.view(date).optJSONArray("templates");
        for(int i=0;rows!=null&&i<rows.length();i++)if(id.equals(rows.getJSONObject(i).optString("id")))return rows.getJSONObject(i);
        return null;
    }
    public static void main(String[] args) throws Exception {
        check(args.length==3 && "templates-preferences".equals(args[0]),"Expected the single template/preferences scenario");
        check("https://haoduoyu.xyz".equals(ApiClient.ORIGIN),"Production origin must remain unchanged");
        FileStore store=new FileStore(Path.of(args[2]));LoopbackTransport transport=new LoopbackTransport(args[1]);
        LocalRepository repository=discover(store,transport);consent(repository);
        TodoFeatures features=new TodoFeatures(repository);String date=LocalDate.now(ZoneId.of("Asia/Shanghai")).toString();
        features.refresh(new ApiClient(transport),date);
        check(features.view(date).getJSONArray("templates").length()==0,"Synthetic template fixture must start empty");
        String created=features.createTemplate(new ApiClient(transport),"synthetic template initial");
        JSONArray catalog=features.view(date).getJSONArray("templates");check(catalog.length()==1,"Template create did not round trip");
        String id=catalog.getJSONObject(0).getString("id");check(catalog.getJSONObject(0).getLong("version")==1,"Wrong created template version");
        String renamed=features.renameTemplate(new ApiClient(transport),id,"synthetic template renamed",1);
        JSONObject updated=template(features,date,id);check(updated!=null && updated.getLong("version")==2,"Rename did not preserve expected CAS");
        check("synthetic template renamed".equals(updated.getString("text")),"Rename lost the requested text");
        String used=features.useTemplate(new ApiClient(transport),id,date);
        JSONArray items=features.view(date).getJSONObject("day").getJSONArray("items");check(items.length()==1,"Template use did not create exactly one dated todo");
        String todoId=items.getJSONObject(0).getString("id");check(id.equals(items.getJSONObject(0).getString("template_id")),"Original template link missing");
        check(features.useTemplate(new ApiClient(transport),id,date).equals(used),"Active same-day repeat changed the original intent");
        String preference=features.changeCompletedMode(new ApiClient(transport),"hide");
        check("hide".equals(TodoFeatures.completedMode(repository.snapshot())),"Confirmed display preference did not apply");
        String deleted=features.deleteTemplate(new ApiClient(transport),id,2);
        check(template(features,date,id)==null,"Soft deleted template remains in active catalog");
        items=features.view(date).getJSONObject("day").getJSONArray("items");check(items.length()==1,"Deleting template removed an existing dated todo");
        JSONObject retained=items.getJSONObject(0);check(todoId.equals(retained.getString("id")) && "synthetic template renamed".equals(retained.getString("text")),"Template delete changed todo identity or text");
        check(retained.isNull("deleted_at") && id.equals(retained.getString("template_id")) && !retained.getBoolean("template_active"),"Soft-delete/link semantics are wrong");
        check("hide".equals(features.view(date).getJSONObject("preferences").getString("completed_mode")),"Preference was lost while deleting template");
        JSONArray operations=features.view(date).getJSONArray("operations");check(operations.length()==5,"Expected five durable feature intents");
        for(int i=0;i<operations.length();i++)check("applied".equals(operations.getJSONObject(i).getString("status")),"A confirmed feature intent remains unresolved");
        clean(repository);check(transport.writes==5 && transport.requests<60,"Unexpected writes or public-request budget exceeded");
        check(transport.injectedAfterWorkerCommit==0,"This scenario must not inject faults");
        System.out.println(new JSONObject().put("status","passed").put("case",args[0]).put("requests",transport.requests).put("business_writes",transport.writes)
            .put("operations_remaining",queued(repository)).put("feature_intents",operations.length()).put("date",date).put("template_id",id).put("todo_id",todoId)
            .put("store","test-only atomic JSON file; not Android SQLite").put("transport","test-only java.net.http.HttpClient to 127.0.0.1; not AndroidApiTransport"));
    }
}
