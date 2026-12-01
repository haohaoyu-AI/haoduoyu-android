package xyz.haoduoyu.personal.offline;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Ideas are ordinary notes with the canonical tag. Linked todos keep their own core identity. */
public final class IdeaPool {
    public static final String LABEL = "想法池";
    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final String LINKS = "idea_todos_v1";
    private static final String NOTE_CONVERSIONS = "note_todo_receipts_v1";
    private static final int MAX_LINKS = 20, MAX_PUBLIC_IDEAS = 500;
    private static final Pattern STATUS = Pattern.compile("(?m)^\\h*状态[：:]\\h*(.*?)\\h*$");
    private static final Pattern PRIORITY = Pattern.compile("(?m)^\\h*优先级[：:]\\h*(.*?)\\h*$");
    private static final Pattern UUID_PATTERN = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    private final LocalRepository core;
    private final LabelRepository labels;

    public IdeaPool(LocalRepository core) {
        this.core = core;
        labels = new LabelRepository(core);
    }

    public static final class Item {
        public final String key, text, date, category, status, label, landedAt;
        public final int priority;
        public final List<JSONObject> todos;

        Item(String key, String text, String date, String category, String status, String label,
             String landedAt, int priority, List<JSONObject> todos) {
            this.key = key;
            this.text = text;
            this.date = date;
            this.category = category;
            this.status = status;
            this.label = label;
            this.landedAt = landedAt;
            this.priority = priority;
            this.todos = todos;
        }
    }

    public static final class PublicItems {
        public final List<Item> items;
        public final int total;
        PublicItems(List<Item> items, int total) {
            this.items = items;
            this.total = total;
        }

        public static PublicItems read(ApiClient client) throws Exception {
            if (!ApiClient.isPublicBusiness(client.me())) throw new IOException("当前会话不是网站公开工作区");
            String scope = WorkbenchScope.readId(client);
            JSONObject data = client.object("GET", ApiClient.PREFIX + "/ideas", null);
            if (!scope.equals(WorkbenchScope.readId(client)))
                throw new IOException("读取期间网站范围已变化");
            JSONArray rows = data.optJSONArray("items");
            Object rawTotal = data.opt("total"), truncated = data.opt("truncated");
            if (!Boolean.TRUE.equals(data.opt("readOnly")) || rows == null || rows.length() > MAX_PUBLIC_IDEAS
                    || !(rawTotal instanceof Number) || !(truncated instanceof Boolean)) throw invalidPublic();
            int total = data.optInt("total", -1);
            if (total < rows.length() || (total > rows.length()) != Boolean.TRUE.equals(truncated)
                    || (total > rows.length() && rows.length() != MAX_PUBLIC_IDEAS)) throw invalidPublic();
            List<Item> result = new ArrayList<>();
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.getJSONObject(i);
                String id = row.optString("id"), status = row.optString("status");
                JSONArray todos = row.optJSONArray("todos");
                if (!UUID_PATTERN.matcher(id).matches() || !seen.add(id) || !isStatus(status)
                        || !(row.opt("text") instanceof String) || !(row.opt("label") instanceof String)
                        || todos == null || todos.length() != 0) throw invalidPublic();
                LocalDate.parse(row.getString("date"));
                result.add(new Item(id, row.getString("text"), row.getString("date"), "", status,
                        row.getString("label"), row.isNull("landed_at") ? "" : row.getString("landed_at"),
                        Math.max(0, row.optInt("priority", 0)), new ArrayList<>()));
            }
            return new PublicItems(result, total);
        }

        private static IOException invalidPublic() {
            return new IOException("网站未返回可核实的公开想法池");
        }
    }

    public List<Item> localItems(JSONObject snapshot) {
        JSONObject entries = snapshot.optJSONObject("entities");
        List<JSONObject> notes = new ArrayList<>();
        List<Item> items = new ArrayList<>();
        for (String key : JsonUtil.keys(entries)) {
            JSONObject note = row(entries, key);
            if (!ideaNote(note) || !tagged(labels.labelsForNote(snapshot, key))) continue;
            notes.add(note);
        }
        notes.sort(Comparator.comparing((JSONObject note) -> note.optString("created_at"))
                .thenComparing(note -> note.optString("entity_id")).reversed());
        JSONObject namespace = snapshot.optJSONObject("native_local_features_v1");
        JSONObject links = namespace == null ? null : namespace.optJSONObject(LINKS);
        for (JSONObject note : notes) {
            String key = note.optString("entity_id");
            List<JSONObject> todos = new ArrayList<>();
            JSONArray saved = links == null ? null : links.optJSONArray(key);
            for (int i = 0; saved != null && i < saved.length(); i++) {
                JSONObject link = saved.optJSONObject(i);
                if (link == null) continue;
                String todoKey = link.optString("todo_key");
                JSONObject todo = row(entries, todoKey);
                if (todoKey.startsWith("unscheduled_todo:")) {
                    JSONObject moved = row(entries, "todo:" + todoKey.substring("unscheduled_todo:".length()));
                    if (moved != null && (live(moved) || !live(todo))) todo = moved;
                }
                if (todo != null) todos.add(todo);
            }
            items.add(localItem(note, todos));
        }
        return items;
    }

    public static boolean tagged(JSONObject info) {
        return info != null && info.optBoolean("known") && !info.optBoolean("stale")
                && containsLabel(info.optJSONArray("labels"));
    }

    private static boolean containsLabel(JSONArray values) {
        for (int i = 0; values != null && i < values.length(); i++)
            if (LABEL.equals(values.optString(i))) return true;
        return false;
    }

    /** Edit only against the exact complete tag and note version shown in the saved note card. */
    public void setMembership(String key, JSONObject shown, boolean inPool) throws Exception {
        synchronized (core) {
            core.reconcileNativeCommitOutcome();
            JSONObject latest = core.snapshot(), note = row(latest.getJSONObject("entities"), key);
            JSONObject current = labels.labelsForNote(latest, key);
            if (!ideaNote(note) || !JsonUtil.equal(note, shown))
                throw new IllegalStateException("这条碎碎念已变化，请重新查看");
            if (!current.optBoolean("known") || current.optBoolean("stale"))
                throw new IllegalStateException("请先在编辑里读取完整标签");
            JSONArray previous = current.getJSONArray("labels");
            if (containsLabel(previous) == inPool) return;
            JSONArray operations = latest.getJSONArray("operations");
            for (int i = 0; i < operations.length(); i++) {
                JSONObject operation = operations.getJSONObject(i);
                if (key.equals(operation.optString("entity_id")) && !"queued".equals(operation.optString("status")))
                    throw new IllegalStateException("请先核对这条碎碎念的同步结果");
            }
            JSONArray next = new JSONArray();
            for (int i = 0; i < previous.length(); i++) {
                String label = previous.getString(i);
                if (!LABEL.equals(label)) next.put(label);
            }
            if (inPool) next.put(LABEL);
            core.editNoteWithLabels(key, note.getString("text"), next);
        }
    }

    /** Save the todo and its replayable website association together before scheduling network I/O. */
    public String convert(String noteKey, String text, String date, String actionId) throws Exception {
        if (actionId == null || !UUID_PATTERN.matcher(actionId).matches())
            throw new IllegalArgumentException("转换标识无效");
        String title = LocalRepository.webTrim(text == null ? "" : text.replaceAll("[\\r\\n]+", " "));
        if (title.isEmpty() || title.length() > 500) throw new IllegalArgumentException("待办内容需为 1–500 字");
        if (date != null && (!date.matches("(?!0000)\\d{4}-\\d{2}-\\d{2}")
                || LocalDate.parse(date).isBefore(LocalDate.now(BEIJING))))
            throw new IllegalArgumentException("请选择今天或以后的日期");
        synchronized (core) {
            core.reconcileNativeCommitOutcome();
            JSONObject snapshot = core.snapshot();
            JSONObject state = core.nativeFeaturesState(), links = state.optJSONObject(LINKS);
            if (noteKey == null) {
                JSONObject receipts = state.optJSONObject(NOTE_CONVERSIONS);
                if (receipts != null && receipts.has(actionId)) return receipts.getString(actionId);
                return core.createTodoWithNativeFeatures(date, title, (features, todoKey) -> {
                    JSONObject records = features.optJSONObject(NOTE_CONVERSIONS);
                    if (records == null) {
                        records = new JSONObject();
                        features.put(NOTE_CONVERSIONS, records);
                    }
                    records.put(actionId, todoKey);
                });
            }
            JSONArray existing = links == null ? null : links.optJSONArray(noteKey);
            for (int i = 0; existing != null && i < existing.length(); i++) {
                JSONObject link = existing.getJSONObject(i);
                if (actionId.equals(link.getString("action_id"))) return link.getString("todo_key");
            }
            if (!ideaNote(row(snapshot.getJSONObject("entities"), noteKey))
                    || !tagged(labels.labelsForNote(snapshot, noteKey)))
                throw new IllegalStateException("这条碎碎念已不在本机想法池");
            if (existing != null && existing.length() >= MAX_LINKS)
                throw new IllegalStateException("一条想法最多关联 20 条待办");
            return core.createTodoWithNativeFeatures(date, title, (features, todoKey) -> {
                JSONObject updatedLinks = features.optJSONObject(LINKS);
                if (updatedLinks == null) {
                    updatedLinks = new JSONObject();
                    features.put(LINKS, updatedLinks);
                }
                JSONArray updated = updatedLinks.optJSONArray(noteKey);
                if (updated == null) {
                    updated = new JSONArray();
                    updatedLinks.put(noteKey, updated);
                }
                String todoId = todoKey.substring(todoKey.indexOf(':') + 1);
                updated.put(new JSONObject().put("action_id", actionId).put("todo_key", todoKey)
                        .put("todo_id", todoId).put("pending_link", true));
            });
        }
    }

    interface LinkSender { JSONObject send(String noteId, String todoId) throws Exception; }

    // The server deduplicates by (note UUID, todo UUID) and returns the linked todo list.
    // Replaying the same pair after a lost response never creates a second todo.
    public void requestLinkRetry(String key,String todoId)throws Exception {
        core.mutateNativeFeatures(features->{
            JSONArray current=features.getJSONObject(LINKS).getJSONArray(key);
            for(int j=0;j<current.length();j++){JSONObject link=current.getJSONObject(j);
                if(todoId.equals(link.optString("todo_id"))&&link.optBoolean("pending_link"))link.remove("auth_required");}
        });
    }
    void flushLinks(LinkSender sender) throws Exception {
        String scope = core.workspace().optString("scope_id");
        JSONObject links = core.nativeFeaturesState().optJSONObject(LINKS);
        if (links == null) return;
        for (java.util.Iterator<String> keys = links.keys(); keys.hasNext();) {
            String key = keys.next();
            JSONArray rows = links.getJSONArray(key);
            for (int i = 0; i < rows.length(); i++) {
                JSONObject link = rows.getJSONObject(i);
                if (!link.optBoolean("pending_link") || link.optBoolean("auth_required")) continue;
                String todoKey = link.getString("todo_key");
                JSONObject note = core.confirmed(key), todo = core.confirmed(todoKey);
                if (!live(todo) && todoKey.startsWith("unscheduled_todo:"))
                    todo = core.confirmed("todo:" + todoKey.substring("unscheduled_todo:".length()));
                if (!live(note) || !live(todo)) continue;
                String noteId = note.getString("source_id"), todoId = todo.getString("source_id");
                if (!UUID_PATTERN.matcher(noteId).matches() || !UUID_PATTERN.matcher(todoId).matches())
                    throw new IOException("关联记录标识无效");
                JSONObject receipt;
                try {
                    receipt = sender.send(noteId, todoId);
                } catch(ApiClient.ApiException denied) {
                    if(denied.status!=401)throw denied;
                    core.mutateNativeFeatures(features->{
                        if(!scope.equals(core.workspace().optString("scope_id")))throw new IOException("工作台已切换");
                        JSONArray current=features.getJSONObject(LINKS).getJSONArray(key);
                        for(int j=0;j<current.length();j++) {
                            JSONObject item=current.getJSONObject(j);
                            if(todoKey.equals(item.optString("todo_key")))item.put("auth_required",true);
                        }
                    });
                    return;
                }
                JSONArray confirmed = receipt.getJSONArray("todos");
                boolean found = false;
                for (int j = 0; j < confirmed.length(); j++)
                    if (todoId.equals(confirmed.getJSONObject(j).optString("id"))) found = true;
                if (!noteId.equals(receipt.optString("id")) || !found) throw new IOException("关联回执待核对");
                core.mutateNativeFeatures(features -> {
                    if (!scope.equals(core.workspace().optString("scope_id")))
                        throw new IOException("工作台已切换，原关联等待核对");
                    JSONArray current = features.getJSONObject(LINKS).getJSONArray(key);
                    for (int j = 0; j < current.length(); j++) {
                        JSONObject item = current.getJSONObject(j);
                        if (todoKey.equals(item.optString("todo_key"))) {
                            item.put("todo_id", todoId).put("linked_on_website", true);
                            item.remove("pending_link");
                            item.remove("auth_required");
                        }
                    }
                });
            }
        }
    }

    public static String linkStatus(JSONObject state, String ideaKey, String todoId) {
        JSONObject features = state.optJSONObject("native_local_features_v1");
        JSONObject links = features == null ? null : features.optJSONObject(LINKS);
        JSONArray rows = links == null ? null : links.optJSONArray(ideaKey);
        for (int i = 0; rows != null && i < rows.length(); i++) {
            JSONObject link = rows.optJSONObject(i);
            if (link == null || !todoId.equals(link.optString("todo_id"))) continue;
            if (link.optBoolean("auth_required")) return "本机已存 · 网站要求登录";
            if (link.optBoolean("pending_link")) return "待同步关联";
            if (link.optBoolean("linked_on_website")) return "网站已关联";
        }
        return "仅本机关联";
    }

    public static boolean live(JSONObject todo) {
        return todo != null && todo.isNull("deleted_at") && !todo.optBoolean("remote_missing");
    }

    public static boolean completed(JSONObject todo) {
        return todo.optBoolean("completed") || todo.optInt("completed") == 1;
    }

    private static JSONObject row(JSONObject entries, String key) {
        JSONObject entry = entries.optJSONObject(key);
        return entry == null || entry.has("transition_archive_source") ? null : entry.optJSONObject("local");
    }

    private static boolean ideaNote(JSONObject note) {
        return live(note) && "note_entry".equals(note.optString("source"));
    }

    private static boolean isStatus(String value) {
        return "idea".equals(value) || "todo".equals(value) || "landed".equals(value) || "dropped".equals(value);
    }

    /** Only edit the status line if both the note and its linked-task status still match the card. */
    public void mark(Item shown, String target) throws Exception {
        synchronized (core) {
            core.reconcileNativeCommitOutcome();
            Item current = null;
            for (Item item : localItems(core.snapshot())) {
                if (item.key.equals(shown.key)) { current = item; break; }
            }
            if (current == null || !current.text.equals(shown.text) || !current.status.equals(shown.status))
                throw new IllegalStateException("这条想法已变化，请重新查看");
            if (!"idea".equals(target) && !"landed".equals(target) && !"dropped".equals(target))
                throw new IllegalArgumentException("想法状态无效");
            if ("landed".equals(current.status) && current.todos.stream().anyMatch(IdeaPool::live))
                throw new IllegalStateException("这条想法的完成状态由关联待办决定");
            LocalDate today = LocalDate.now(BEIJING);
            String day = today.getMonthValue() + "/" + today.getDayOfMonth();
            String line = "状态：" + ("landed".equals(target) ? "✅ 已落地（" + day + "）" :
                    "dropped".equals(target) ? "不做了（" + day + "）" : "想法池");
            String text = current.text;
            if ("idea".equals(target)) text = text.replaceFirst("^\\s*✅[^\\n]*\\n", "");
            Matcher status = STATUS.matcher(text);
            Matcher priority = PRIORITY.matcher(text);
            if (status.find()) text = status.replaceFirst(Matcher.quoteReplacement(line));
            else if (priority.find()) text = text.substring(0, priority.start()) + line + "\n" + text.substring(priority.start());
            else text = text.replaceFirst("\\s+\\z", "") + "\n" + line;
            core.edit(shown.key, new JSONObject().put("text", text));
        }
    }

    private static Item localItem(JSONObject note, List<JSONObject> todos) {
        String text = note.optString("text"), noteStatus = line(STATUS, text), landedAt = "";
        boolean any = false, anyOpen = false;
        for (JSONObject todo : todos) {
            if (!live(todo)) continue;
            any = true;
            anyOpen |= !completed(todo);
            String updatedAt = todo.optString("updated_at");
            if (later(updatedAt, landedAt)) landedAt = updatedAt;
        }
        boolean landed = any && !anyOpen || !any && (noteStatus.startsWith("✅") || noteStatus.contains("已落地"));
        boolean dropped = noteStatus.startsWith("❌") || noteStatus.startsWith("不做了")
                || noteStatus.startsWith("已放弃") || noteStatus.startsWith("放弃");
        String status = dropped ? "dropped" : landed ? "landed" : any ? "todo" : "idea";
        String label = dropped ? "不做了" : landed ? "已落地" : any ? "已转待办" : noteStatus.isEmpty() ? "想法" : noteStatus;
        if (!any) landedAt = note.optString("updated_at");
        int stars = (int) line(PRIORITY, text).codePoints().filter(c -> c == 0x2b50).count();
        return new Item(note.optString("entity_id"), text, note.optString("date"), note.optString("category"),
                status, label, landed ? landedAt : "", stars, todos);
    }

    private static boolean later(String candidate, String previous) {
        try { return previous.isEmpty() || Instant.parse(candidate).isAfter(Instant.parse(previous)); }
        catch (RuntimeException invalid) { return false; }
    }

    private static String line(Pattern pattern, String text) {
        Matcher match = pattern.matcher(text);
        return match.find() ? match.group(1).trim() : "";
    }

    public static String title(String text) {
        String[] lines = text.split("\\R", -1);
        int index = titleIndex(lines);
        return index < 0 ? "（空）" : lines[index].trim();
    }

    public static String body(String text) {
        String[] lines = text.split("\\R", -1);
        StringBuilder result = new StringBuilder();
        for (int i = titleIndex(lines) + 1; i < lines.length; i++) {
            if (STATUS.matcher(lines[i]).matches() || PRIORITY.matcher(lines[i]).matches()) continue;
            result.append(lines[i]).append('\n');
        }
        return result.toString().trim();
    }

    public static String todoText(String text) {
        String title = title(text), stripped = title.replaceFirst("^想法\\s*[^：:]{0,4}[：:]\\s*", "");
        String result = stripped.isEmpty() ? title : stripped;
        if (result.length() <= 500) return result;
        return result.substring(0, Character.isHighSurrogate(result.charAt(499)) ? 499 : 500);
    }

    private static int titleIndex(String[] lines) {
        int first = -1;
        for (int i = 0; i < lines.length; i++) {
            String value = lines[i].trim();
            if (value.isEmpty()) continue;
            if (first < 0) first = i;
            if (!value.startsWith("✅")) return i;
        }
        return first;
    }
}
