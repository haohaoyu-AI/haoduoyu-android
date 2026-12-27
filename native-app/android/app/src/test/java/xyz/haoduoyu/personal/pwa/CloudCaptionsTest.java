package xyz.haoduoyu.personal.pwa;

import android.app.ActivityManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** A synthetic page on one side, the real caption composer on the other. No network and no provider. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class CloudCaptionsTest {
    private static final int BLOCK = CaptionSignalTest.BLOCK;
    private static final String OWNER = "synthetic-owner";

    private final List<JSONObject> takes = new ArrayList<>(), chunks = new ArrayList<>(), stops = new ArrayList<>();
    private final ArrayDeque<Consumer<String>> unanswered = new ArrayDeque<>();
    private final LectureCaptions captions = new LectureCaptions();
    private final Handler main = new Handler(Looper.getMainLooper());
    private LectureCaptionsTest.FakeService phone;
    private LectureCapture capture;
    private CloudCaptions cloud;
    private String owner = OWNER, state = "recording", answer = "true";
    private boolean frozen;
    private int block;
    private long lent = -1;
    private final ByteArrayOutputStream sound = new ByteArrayOutputStream();

    @Before public void record() throws Exception {
        phone = new LectureCaptionsTest.FakeService();
        capture = phone.capture();
        cloud = new CloudCaptions(main, new CloudCaptions.Page() {
            @Override public String owner() { return owner; }
            @Override public void send(JSONObject event, Consumer<String> reply) {
                assertEquals(1, event.optInt("v"));
                String type = event.optString("event");
                if ("take".equals(type)) takes.add(event);
                else if ("stopped".equals(type)) stops.add(event);
                else {
                    assertEquals("chunk", type);
                    chunks.add(event);
                    // A page answers later, never inside the call.
                    if (frozen) unanswered.add(reply); else main.post(() -> reply.accept(answer));
                }
            }
        }, new CloudCaptions.Recorder() {
            @Override public JSONObject take() { return LectureStore.obj("id", capture.id, "state", state); }
            @Override public boolean open(CloudTap tap) {
                if (!tap.id.equals(capture.id) || !"recording".equals(state)) return false;
                captions.startCloud(capture, tap);
                return true;
            }
            @Override public void words(CloudTap tap, int first, List<String> lines, String tail, long covered) {
                captions.cloudWords(tap, first, lines, tail, covered);
            }
            @Override public void close(CloudTap tap, long covered) { captions.endCloud(tap, covered); }
        });
        captions.attach(capture, main);
    }

    @After public void clean() throws Exception {
        captions.detach();
        capture.store.clear(capture.id);
        assertFalse("Captions never stop a recording", capture.stop);
    }

    /** What the capture thread does with one buffer of 64 ms, in real time. */
    private void speak(int blocks) {
        for (int i = 0; i < blocks; i++) {
            byte[] pcm = CaptionSignalTest.speech(block);
            long at = (long) block++ * BLOCK;
            if (capture.cloud != null) {
                if (lent < 0) lent = at;
                sound.write(pcm, 0, pcm.length);
                capture.cloud.offer(capture.id, pcm, pcm.length, at);
            }
            if (capture.preview != null) capture.preview.offer(capture.id, pcm, pcm.length, at);
            shadowOf(Looper.getMainLooper()).idleFor(BLOCK * 1000L / LectureCapture.RATE, TimeUnit.MILLISECONDS);
        }
    }

    private void hear(String words, boolean complete) {
        phone.words = words;
        phone.complete = complete;
        speak(1);
        phone.complete = false;
    }

    private void tell(String action, Object... fields) {
        JSONObject message = LectureStore.obj("type", "cloud-captions", "v", 1, "action", action, "pageOwner", OWNER, "id", capture.id);
        try { for (int i = 0; i < fields.length; i += 2) message.put((String) fields[i], fields[i + 1]); }
        catch (org.json.JSONException bad) { throw new AssertionError(bad); }
        cloud.command(message);
    }

    private String start() {
        String stream = UUID.randomUUID().toString();
        tell("start", "stream", stream, "sampleRate", 16000);
        return stream;
    }

    private void words(String stream, int from, String partial, long covered, String... lines) {
        tell("text", "stream", stream, "from", from, "final", new JSONArray(Arrays.asList(lines)), "partial", partial, "covered", covered);
    }

    @Test public void withoutAPageThatAsksNothingRuns() {
        start();
        tell("showing");
        cloud.changed();
        cloud.returned();
        cloud.command(LectureStore.obj("type", "cloud-captions", "v", 2, "action", "watch"));
        speak(20);
        assertNull(capture.cloud);
        assertTrue(takes.isEmpty() && chunks.isEmpty() && stops.isEmpty());
    }

    @Test public void aTakeIsToldOnceForEachChangeAndAgainWhenAsked() {
        owner = "";
        tell("watch");
        assertTrue("Not before the owner is bound", takes.isEmpty());
        owner = OWNER;
        cloud.changed();
        cloud.changed();
        assertEquals(1, takes.size());
        assertEquals(capture.id, takes.get(0).optString("id"));
        assertEquals(OWNER, takes.get(0).optString("owner"));
        assertEquals("recording", takes.get(0).optString("state"));
        state = "paused";
        cloud.changed();
        assertEquals("paused", takes.get(1).optString("state"));
        cloud.returned();
        tell("showing");
        assertEquals(4, takes.size());
        start();
        assertEquals("refused", stops.get(0).optString("reason"));
        assertNull(capture.cloud);
        state = "recording";
        tell("start", "stream", UUID.randomUUID().toString(), "sampleRate", 48000);
        assertEquals(2, stops.size());
        tell("start", "stream", UUID.randomUUID().toString(), "sampleRate", 16000, "pageOwner", "someone-else");
        assertNull(capture.cloud);
        cloud.forget();
        cloud.returned();
        start();
        assertNull("A new document has to ask again", capture.cloud);
        assertEquals(4, takes.size());
    }

    @Test public void theSameSoundArrivesInOrderAndWithoutGaps() throws Exception {
        tell("watch");
        speak(5);
        String stream = start();
        speak(100); // 6.4 s
        assertTrue("" + chunks.size(), chunks.size() >= 30);
        ByteArrayOutputStream received = new ByteArrayOutputStream();
        for (int i = 0; i < chunks.size(); i++) {
            JSONObject chunk = chunks.get(i);
            assertEquals(stream, chunk.optString("stream"));
            assertEquals(capture.id, chunk.optString("id"));
            assertEquals(i, chunk.optLong("seq"));
            assertEquals(i * 3200L, chunk.optLong("at"));
            assertEquals(16000, chunk.optInt("sampleRate"));
            assertFalse(chunk.optString("pcm16").contains("\n"));
            byte[] pcm = Base64.decode(chunk.optString("pcm16"), Base64.DEFAULT);
            assertEquals(6400, pcm.length);
            received.write(pcm);
        }
        assertArrayEquals(Arrays.copyOf(sound.toByteArray(), received.size()), received.toByteArray());
        assertEquals("It begins with the next sound, not with older sound", 5L * BLOCK, lent);
        tell("stop", "stream", stream, "covered", 0, "reason", "test");
        assertNull(capture.cloud);
        assertTrue("The page asked for it, so it is not told", stops.isEmpty());
        int sent = chunks.size();
        speak(20);
        assertEquals(sent, chunks.size());
    }

    @Test public void onlyOneSideIsShownAndSaved() {
        tell("watch");
        hear("开头的话", false);
        String stream = start();
        assertEquals("开头的话", captions.text());
        hear("本机", false);
        assertEquals("This phone starts a new sentence with the stream", 1, phone.resets);
        assertEquals("开头的话\n本机", captions.text());
        hear("本机一句", true);
        hear("本机又", false);
        assertEquals("The owner sees no change yet", "开头的话\n本机一句\n本机又", captions.text());
        assertEquals("Not saved while it is undecided", "开头的话", captions.draftText());
        words(stream, 0, "云端还在", BLOCK, "云端一句。");
        assertEquals("开头的话\n云端一句。\n云端还在", captions.text());
        assertEquals("开头的话\n云端一句。", captions.draftText());
        words(stream, 0, "", BLOCK, "云端一句。", "云端第二句。");
        assertEquals("A line sent twice is written once", "开头的话\n云端一句。\n云端第二句。", captions.text());
        words("another-stream", 2, "不要", BLOCK, "不要");
        hear("本机又一句", true);
        assertEquals("开头的话\n云端一句。\n云端第二句。", captions.text());
        assertEquals(captions.text(), captions.draftText());
        captions.detach();
        assertEquals("What the website missed comes from this phone", "开头的话\n云端一句。\n云端第二句。\n本机又一句", captions.draftText());
    }

    @Test public void anEndBeforeAnyWordsKeepsThisPhonesWords() {
        tell("watch");
        String stream = start();
        hear("本机一句", true);
        hear("还没说完", false);
        int resets = phone.resets;
        tell("stop", "stream", stream, "covered", 0, "reason", "no-audio");
        assertEquals("本机一句\n还没说完", captions.text());
        assertEquals("本机一句", captions.draftText());
        words(stream, 0, "太晚了", 0, "太晚了");
        hear("还没说完的话", true);
        assertEquals("本机一句\n还没说完的话", captions.text());
        assertEquals("The sentence was not interrupted", resets, phone.resets);
    }

    @Test public void cumulativeFinalCanCarryANewerTailButOldPacketsCannotRollItBack() {
        tell("watch");
        String stream = start();
        speak(5);
        words(stream, 0, "乙", BLOCK, "甲");
        words(stream, 0, "乙丙", 2 * BLOCK, "甲");
        assertEquals("甲\n乙丙", captions.text());
        words(stream, 0, "乙", BLOCK, "甲");
        words(stream, 0, "乙", 2 * BLOCK, "甲");
        words(stream, 1, "乙", 2 * BLOCK);
        words(stream, 0, "更早", 3 * BLOCK);
        assertEquals("甲\n乙丙", captions.text());
        assertEquals("甲", captions.draftText());
        tell("stop", "stream", stream, "covered", 2 * BLOCK);
        assertEquals("甲\n乙丙", captions.draftText());
        assertEquals(captions.draftText(), captions.text());
    }

    @Test public void repeatedFinalAtTheSameCoverageCanOnlyExtendItsPartial() {
        tell("watch");
        String stream = start();
        speak(5);
        words(stream, 0, "乙", BLOCK, "甲");
        // Several text packets can arrive before the next audio chunk.
        words(stream, 0, "乙丙", BLOCK, "甲");
        assertEquals("甲\n乙丙", captions.text());
        words(stream, 0, "乙", BLOCK, "甲");
        words(stream, 0, "乙旧消息", BLOCK, "甲");
        words(stream, 0, "乙丙丁", 0, "甲");
        assertEquals("甲\n乙丙", captions.text());
        assertEquals("甲", captions.draftText());
        tell("stop", "stream", stream, "covered", BLOCK);
        assertEquals("甲\n乙丙", captions.draftText());
    }

    @Test public void acknowledgedAudioWithoutAFirstWordFallsBackOnlyAfterLocalWords() {
        tell("watch");
        String stream = start();
        speak(500); // 32 s of acknowledged audio, neither side has words.
        assertTrue(stops.isEmpty());
        assertFalse(chunks.isEmpty());
        hear("本机单独听到的一句", true);
        phone.words = "";
        speak(500); // No further word is required to release the spare sentence.
        assertEquals(1, stops.size());
        assertEquals("stalled", stops.get(0).optString("reason"));
        assertNull(capture.cloud);
        assertNotNull(capture.preview);
        words(stream, 0, "过期", BLOCK);
        assertEquals("本机单独听到的一句", captions.draftText());
        assertEquals(captions.draftText(), captions.text());
    }

    @Test public void noFirstCloudWordCannotAccumulateLocalSentencesIndefinitely() {
        tell("watch");
        String stream = start();
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 40 && capture.cloud != null; i++) {
            expected.add("本机" + i);
            hear("本机" + i, true);
            phone.words = "";
            speak(15);
            words(stream, 0, "", (long) block * BLOCK);
        }
        assertTrue(expected.size() >= 28 && expected.size() <= 32);
        assertNull(capture.cloud);
        assertEquals(String.join("\n", expected), captions.draftText());
        assertEquals(captions.draftText(), captions.text());
    }

    @Test public void lateFirstCutCannotReplayCoveredAudioAcrossStopAndRestart() throws Exception {
        tell("watch");
        hear("开头", false);
        String first = start();
        phone.hold = true;
        speak(3); // The first cut is in flight, two covered blocks are queued.
        assertEquals(1, phone.resets);
        words(first, 0, "", 3 * BLOCK, "甲");
        tell("stop", "stream", first, "covered", 3 * BLOCK);
        assertEquals("开头\n甲", captions.draftText());
        String next = start();
        tell("stop", "stream", next, "covered", 0);
        phone.words = "甲";
        phone.complete = true;
        phone.release();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals("开头\n甲", captions.text());
        hear("乙", true);
        assertEquals("开头\n甲\n乙", captions.draftText());
    }

    @Test public void localPartialBetweenStreamsSurvivesADelayedResumeReply() throws Exception {
        tell("watch");
        String first = start();
        speak(25);
        words(first, 0, "", 25 * BLOCK, "甲");
        tell("stop", "stream", first, "covered", 25 * BLOCK);

        phone.hold = true;
        speak(20); // Block 25 is in flight, blocks 26 through 44 are queued.
        assertEquals(26, phone.frames);
        String second = start();
        phone.words = "乙";
        phone.complete = false;
        phone.release();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(45, phone.frames);
        assertEquals("甲\n乙", captions.text());
        assertEquals("甲", captions.draftText());

        phone.words = "";
        speak(1); // Only block 45 belongs to the second stream.
        assertEquals("甲\n乙", captions.draftText());
        words(second, 0, "", BLOCK, "丙");
        tell("stop", "stream", second, "covered", BLOCK);
        assertEquals("甲\n乙\n丙", captions.text());
        assertEquals(captions.text(), captions.draftText());
    }

    @Test public void coveredBlocksThenLocalGapThenNewStreamAreDecodedInOrder() throws Exception {
        tell("watch");
        String first = start();
        phone.hold = true;
        speak(3);
        words(first, 0, "", 3 * BLOCK, "甲");
        tell("stop", "stream", first, "covered", 3 * BLOCK);
        speak(1); // The only local-only block is still queued behind covered audio.
        String second = start();
        speak(1);
        words(second, 0, "", BLOCK, "丙");
        phone.words = "乙";
        phone.complete = true;
        phone.release();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals("Start, resume locally, then start the second stream", 3, phone.resets);
        tell("stop", "stream", second, "covered", BLOCK);
        assertEquals("甲\n乙\n丙", captions.draftText());
        assertEquals(captions.draftText(), captions.text());
    }

    @Test public void aCutAlreadySentBeforeAnEmptyStreamEndsSealsTheEarlierPartial() throws Exception {
        tell("watch");
        hear("之前", false);
        String stream = start();
        phone.hold = true;
        speak(1);
        tell("stop", "stream", stream, "covered", 0);
        phone.words = "之后";
        phone.complete = true;
        phone.release();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals("之前\n之后", captions.draftText());
        assertEquals(captions.draftText(), captions.text());
    }

    @Test public void whatTheWebsiteHeardIsNotWrittenTwice() {
        for (boolean heardAll : new boolean[]{false, true}) {
            tell("watch");
            String stream = start();
            hear("", false);
            hear("本机第一句", true);
            hear("本机第二", false); // It begins two blocks into the stream.
            int resets = phone.resets;
            String before = captions.draftText();
            words(stream, 0, "云端第一句", 2 * BLOCK - 1);
            tell("stop", "stream", stream, "covered", heardAll ? 3 * BLOCK : 2 * BLOCK, "reason", "test");
            String common = (before.isEmpty() ? "" : before + "\n") + "云端第一句";
            assertEquals(heardAll ? common : common + "\n本机第二", captions.text());
            hear("本机第二", false); // The same unfinished words again.
            assertEquals(heardAll ? resets + 1 : resets, phone.resets);
            hear("以后的话", true);
            assertEquals(common + "\n以后的话", captions.text());
            assertEquals(captions.text(), captions.draftText());
        }
    }

    @Test public void aLongSentenceKeepsOnlyWhatTheWebsiteMissed() {
        for (boolean finished : new boolean[]{false, true}) {
            tell("watch");
            String stream = start();
            hear("", false);
            String before = captions.draftText();
            for (int i = 1; i <= 6; i++) { // One more character every 16 blocks, about a second.
                hear("一二三四五六".substring(0, i), false);
                speak(15);
            }
            if (finished) hear("一二三四五六", true);
            words(stream, 0, "云端听到一二", 32000); // Two seconds. Then the network dies.
            assertEquals((before.isEmpty() ? "" : before + "\n") + "云端听到一二", captions.text());
            tell("stop", "stream", stream, "covered", 32000, "reason", "P1");
            String common = (before.isEmpty() ? "" : before + "\n") + "云端听到一二\n四五六";
            assertEquals(common, captions.text());
            assertEquals(common, captions.draftText());
            hear("以后的话", true);
            assertEquals(common + "\n以后的话", captions.text());
            assertEquals(captions.text(), captions.draftText());
        }
    }

    @Test public void aWebsiteThatWentSilentGivesTheScreenBack() {
        tell("watch");
        String stream = start();
        hear("", false);
        for (int i = 0; i < 45; i++) { // It keeps up, so nothing happens.
            speak(15);
            hear("本机听的" + i, true);
            words(stream, i, "", (i + 1) * 16L * BLOCK, "云端" + i);
        }
        assertTrue(stops.isEmpty());
        assertEquals("云端0", captions.draftText().split("\n")[0]);
        assertFalse(captions.text().contains("本机"));
        int after = 0; // It still takes the sound, but there are no more words.
        while (stops.isEmpty() && after < 60) {
            speak(15);
            hear("后来说的" + ++after, true);
        }
        assertEquals("stalled", stops.get(0).optString("reason"));
        assertTrue("After about 30 s: " + after, after >= 28 && after <= 34);
        assertNull(capture.cloud);
        assertNotNull(capture.preview);
        assertTrue(captions.draftText(), captions.draftText().contains("云端44\n"));
        for (int i = 1; i <= after; i++) assertEquals(1, captions.draftText().split("后来说的" + i + "(?!\\d)", -1).length - 1);
        assertTrue(captions.text().endsWith("后来说的" + after));
    }

    @Test public void repeatedCloudPartialCannotHideOneLongGrowingLocalSentence() {
        tell("watch");
        String stream = start();
        hear("", true);
        words(stream, 0, "开头。", BLOCK);
        String sentence = "接下来";
        for (int i = 0; i < 35 && stops.isEmpty(); i++) {
            sentence += " go";
            hear(sentence, false);
            speak(15);
            // No new words. A duplicate must not advance coverage or restart the wait.
            words(stream, 0, "开头。", (long) block * BLOCK);
        }
        assertEquals(1, stops.size());
        assertEquals("stalled", stops.get(0).optString("reason"));
        assertNull(capture.cloud);
        assertNotNull(capture.preview);
        assertEquals("开头。\n" + sentence, captions.text());
        captions.detach();
        assertEquals(captions.text(), captions.draftText());
    }

    @Test public void losingNetworkMidWordPreservesTheWholeUncoveredWordAndPunctuation() {
        tell("watch");
        String stream = start();
        hear("先说 par", false);
        words(stream, 0, "先说。", BLOCK);
        speak(45);
        hear("先说 party, go go!", true);
        tell("stop", "stream", stream, "covered", BLOCK, "reason", "P1");
        assertEquals("先说。\nparty, go go!", captions.draftText());
        words(stream, 0, "迟到的文字", BLOCK);
        assertEquals(captions.draftText(), captions.text());
    }

    @Test public void aSlowPhoneStillPutsItsEarlierWordsFirst() throws Exception {
        tell("watch");
        phone.hold = true;
        speak(3); // One block with the decoder, two in the queue.
        String stream = start();
        speak(2);
        words(stream, 0, "云端第二", BLOCK, "云端第一句。");
        assertEquals("云端第一句。\n云端第二", captions.text());
        phone.words = "开场白";
        phone.release();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals("开场白\n云端第一句。\n云端第二", captions.text());
        assertEquals("开场白\n云端第一句。", captions.draftText());
        assertEquals(1, phone.resets);
    }

    @Test public void aFrozenPageLosesOnlyItsOwnSound() {
        tell("watch");
        frozen = true;
        phone.words = "本机还在听";
        start();
        speak(60);
        assertEquals(CloudCaptions.WAITING, chunks.size());
        assertTrue(stops.isEmpty());
        speak(120);
        assertEquals(CloudCaptions.WAITING, chunks.size());
        assertEquals(1, stops.size());
        assertEquals("stalled", stops.get(0).optString("reason"));
        assertNull(capture.cloud);
        assertNotNull(capture.preview);
        assertEquals("本机还在听", captions.text());
        // It wakes up. Old answers mean nothing for a new stream, which begins at zero again.
        frozen = false;
        String stream = start();
        while (!unanswered.isEmpty()) unanswered.remove().accept("false");
        speak(20);
        assertEquals(1, stops.size());
        assertNotNull(capture.cloud);
        assertEquals(stream, chunks.get(CloudCaptions.WAITING).optString("stream"));
        assertEquals(0, chunks.get(CloudCaptions.WAITING).optLong("seq"));
    }

    @Test public void aRefusedPieceEndsQuietlyAfterTheLastWords() {
        tell("watch");
        String stream = start();
        speak(10);
        answer = "false";
        speak(5);
        assertNotNull(capture.cloud);
        int sent = chunks.size();
        words(stream, 0, "最后几个字", 0);
        speak(10);
        assertNull(capture.cloud);
        assertEquals(sent, chunks.size());
        assertTrue(stops.isEmpty());
        assertEquals("最后几个字", captions.draftText());
    }

    @Test public void leavingTheScreenHandsBackToThisPhone() {
        tell("watch");
        String stream = start();
        hear("本机", false);
        words(stream, 0, "云端听到一半", BLOCK);
        cloud.end("background");
        owner = "";
        assertEquals("background", stops.get(0).optString("reason"));
        assertEquals(stream, stops.get(0).optString("stream"));
        assertNull(capture.cloud);
        assertEquals("云端听到一半", captions.draftText());
        words(stream, 0, "太晚了", BLOCK, "太晚了");
        hear("", false);
        hear("锁屏后说的", true);
        assertEquals("云端听到一半\n锁屏后说的", captions.draftText());
        cloud.changed();
        assertEquals(1, takes.size());
        owner = OWNER;
        cloud.returned();
        assertEquals("recording", takes.get(1).optString("state"));
    }

    @Test public void aNewStreamClosesTheOneBefore() {
        tell("watch");
        String first = start();
        speak(2);
        words(first, 0, "第一段", BLOCK);
        CloudTap old = (CloudTap) capture.cloud;
        String second = start();
        assertTrue(old.closed());
        assertNotSame(old, capture.cloud);
        words(first, 0, "不要", BLOCK, "不要");
        speak(2);
        words(second, 0, "", BLOCK, "第二段");
        assertEquals("第一段\n第二段", captions.text());
        assertTrue(stops.isEmpty());
    }

    @Test public void aPhoneWithoutItsOwnRecognizerCanStillUseTheWebsite() {
        captions.retry();
        shadowOf(phone.getSystemService(ActivityManager.class)).setIsLowRamDevice(true);
        captions.attach(capture, main);
        assertNull(capture.preview);
        assertTrue(captions.snapshot().optBoolean("unavailable"));
        int[] changed = {0};
        tell("watch");
        String stream = start();
        captions.watch(() -> changed[0]++);
        speak(4);
        words(stream, 0, "还在说", BLOCK, "云端一句。");
        assertEquals(1, changed[0]);
        assertEquals("云端一句。\n还在说", captions.snapshot().optString("text"));
        assertFalse(captions.snapshot().optBoolean("unavailable"));
        cloud.end("paused");
        assertTrue(captions.snapshot().optBoolean("unavailable"));
        assertEquals("云端一句。\n还在说", captions.draftText());
    }

    @Test public void fiveSecondsAreKeptAndTheOldestIsGivenUp() {
        CloudTap tap = new CloudTap("take", "stream");
        assertEquals(-1, tap.base());
        byte[] pcm = new byte[2 * 700]; // Never a whole number of pieces.
        int pieces = 40, offers = (pieces * CloudTap.SAMPLES + 699) / 700;
        for (int i = 0; i < offers; i++) {
            for (int j = 0; j < 700; j++) {
                int value = (i * 700 + j) / CloudTap.SAMPLES;
                pcm[2 * j] = (byte) value;
            }
            tap.offer("take", pcm, pcm.length, 5000 + i * 700L);
        }
        assertEquals(5000, tap.base());
        assertEquals(offers * 700L, tap.taken());
        for (int i = pieces - CloudTap.RING; i < pieces; i++) {
            CloudTap.Chunk chunk = tap.poll();
            assertEquals(i, chunk.seq);
            for (int j = 0; j < chunk.pcm.length; j += 2) assertEquals(i, chunk.pcm[j]);
            tap.release(chunk);
        }
        assertNull(tap.poll());
        tap.close();
        tap.offer("take", pcm, pcm.length, 0);
        assertEquals(offers * 700L, tap.taken());
    }
}
