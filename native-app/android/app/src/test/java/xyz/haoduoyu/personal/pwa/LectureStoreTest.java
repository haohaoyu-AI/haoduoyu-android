package xyz.haoduoyu.personal.pwa;

import java.io.IOException;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class LectureStoreTest {
    private static String uuid() { return UUID.randomUUID().toString(); }

    @Test public void noBlindOfflineStartAndOnlyOneActiveLecturePerOwner() throws Exception {
        LectureStore first = new LectureStore(RuntimeEnvironment.getApplication());
        String id = uuid(), scope = uuid();
        assertFalse(first.bind("one", scope, true));
        assertTrue(first.bind("one", scope, false));
        first.create(id, "第一堂课");
        assertThrows(IOException.class, () -> first.create(uuid(), "第二堂课"));
        LectureStore restart = new LectureStore(RuntimeEnvironment.getApplication());
        assertTrue(restart.bind("one", scope, true));
        assertEquals(id, restart.current().getString("id"));
        assertFalse(restart.bind("two", scope, true));
        assertTrue(restart.bind("two", scope, false));
        assertNull(restart.current());
        restart.requestDelete(id, 0);
        assertTrue(restart.bind("one", scope, false));
        assertEquals("第一堂课", restart.current().getString("title"));
        restart.update(id, "ended", true);
        restart.requestDelete(id, 0);
        assertNull(restart.read(id));
    }

    @Test public void independentUpdatesPreserveFinishIntentAndUploadReceipts() throws Exception {
        LectureStore recorder = new LectureStore(RuntimeEnvironment.getApplication());
        String id = uuid();
        recorder.bind("one", uuid(), false);
        recorder.create(id, "");
        LectureStore network = new LectureStore(RuntimeEnvironment.getApplication());
        recorder.update(id, "finishing", true);
        network.update(id, "sent", 1, "part", 4);
        recorder.update(id, "ended", true);
        JSONObject restored = network.read(id);
        assertTrue(restored.getBoolean("finishing"));
        assertTrue(restored.getBoolean("ended"));
        assertEquals(4, restored.getInt("part"));
        assertEquals(1, restored.getInt("sent"));
        assertNull(network.current());
        network.clear(id);
    }

    @Test public void samePublicIdDifferentLoginCannotClassifyOrDiscardAnUnsentTake() throws Exception {
        LectureStore store = new LectureStore(RuntimeEnvironment.getApplication());
        String id = uuid(), grant = uuid();
        store.bind("public-business/first", grant, false);
        store.create(id, "");
        assertTrue(LectureStore.pending(store.read(id)));
        assertFalse(store.choose(id, "long"));
        store.update(id, "ended", true, "saved", 1000, "files", new JSONArray().put(1));
        store.bind("public-business/second", grant, false);
        assertTrue(store.mine().isEmpty());
        assertFalse(store.choose(id, "note"));
        store.requestDelete(id, 0);
        assertNotNull(store.read(id));
        store.bind("public-business/first", grant, false);
        assertTrue(store.choose(id, "diary"));
        assertFalse(store.choose(id, "long"));
        assertEquals("diary", new LectureStore(RuntimeEnvironment.getApplication()).read(id).getString("mode"));
        store.clear(id);
    }

    @Test public void rejectedTakeSurvivesLogoutAndOnlyOriginalOwnerCanRetryOnce() throws Exception {
        LectureStore store = new LectureStore(RuntimeEnvironment.getApplication());
        String id = uuid(), grant = uuid();
        store.bind("public-business/first", grant, false);
        store.create(id, "");
        store.update(id, "ended", true, "saved", 1500, "files", new JSONArray().put(1));
        assertFalse(store.choose(id, "note"));
        store.update(id, "mode", "note"); // Existing pre-upgrade upload.
        store.update(id, "blocked", true, "error", "网站未接收", "attempted", true);
        store.session.edit().remove("owner").commit();
        LectureStore restart = new LectureStore(RuntimeEnvironment.getApplication());
        assertFalse(restart.requestRetry(id));
        restart.bind("public-business/second", grant, false);
        assertTrue(restart.mine().isEmpty());
        assertFalse(restart.requestRetry(id));
        restart.bind("public-business/first", grant, false);
        assertTrue(restart.read(id).getBoolean("blocked"));
        assertTrue(restart.requestRetry(id));
        assertFalse(restart.requestRetry(id));
        JSONObject retry = restart.read(id);
        assertFalse(retry.getBoolean("blocked"));
        assertTrue(retry.getBoolean("attempted"));
        assertEquals(1500, retry.getLong("saved"));
        assertEquals(id, retry.getString("id"));
        restart.clear(id);
    }

    @Test public void overLimitChoiceKeepsTheUnclassifiedTakeAndLongRemainsAvailable() throws Exception {
        LectureStore store = new LectureStore(RuntimeEnvironment.getApplication());
        store.bind("public-business/first", uuid(), false);
        for (int parts : new int[]{2, 24, 25}) {
            JSONArray files = new JSONArray();
            for (int seq = 1; seq <= parts; seq++) files.put(seq);
            for (String mode : new String[]{"diary", "long"}) {
                String id = uuid();
                store.create(id, "");
                store.update(id, "ended", true, "files", files, "saved", parts * 1000);
                assertFalse(store.choose(id, "note"));
                if (parts > 24) assertFalse(store.choose(id, "diary"));
                assertTrue(LectureStore.pending(store.read(id)));
                String chosen = parts > 24 ? "long" : mode;
                assertTrue(store.choose(id, chosen));
                assertEquals(chosen, store.read(id).getString("mode"));
                assertEquals(parts, store.read(id).getJSONArray("files").length());
                assertFalse(store.choose(id, "long"));
                store.clear(id);
            }
        }
    }

    @Test public void threeHoursOfAacAndInterruptedFileLimit() throws Exception {
        long ms = 0;
        for (int i = 0; i < 36; i++) {
            ms += LectureCapture.framesFor(i) * LectureCapture.FRAME_MS;
            assertTrue(Math.abs(ms - (i + 1L) * 300000L) <= 32);
        }
        assertEquals(LectureStore.LIMIT, ms);
        JSONArray files = new JSONArray();
        for (int i = 0; i < 63; i++) files.put(i);
        JSONObject row = LectureStore.obj("saved", ms - 1, "files", files);
        assertFalse(LectureStore.full(row));
        assertTrue(LectureStore.full(row.put("saved", ms)));
        files.put(63);
        assertTrue(LectureStore.full(row.put("saved", 1000)));
        assertFalse(LectureStore.valid("../state.json"));
        assertTrue(AppUpdate.newer("5.3.3", "5.3.1"));
        assertTrue(AppUpdate.newer("5.3.3", "5.3.2"));
    }
}
