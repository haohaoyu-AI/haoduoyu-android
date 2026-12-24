package xyz.haoduoyu.personal.pwa;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

/** What a picker result means for the page: synthetic addresses only, nothing is opened. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class FileChoiceTest {
    static Uri file(String name) { return Uri.parse("content://synthetic.files/" + name); }

    /** The way the system picker answers a multiple choice: every file in the clip, no data. */
    static Intent clip(Uri... uris) {
        ClipData data = ClipData.newRawUri(null, uris[0]);
        for (int i = 1; i < uris.length; i++) data.addItem(new ClipData.Item(uris[i]));
        Intent intent = new Intent();
        intent.setClipData(data);
        return intent;
    }

    private static void nothing(FileChoice choice) {
        assertNull(choice.uris);
        assertFalse(choice.refused);
    }

    private static void refused(FileChoice choice) {
        assertNull("a refused choice hands the page nothing, not a part", choice.uris);
        assertTrue(choice.refused);
    }

    @Test public void cancelledOrEmptyResultIsNothingAndNotAnError() {
        nothing(FileChoice.read(Activity.RESULT_CANCELED, clip(file("a"), file("b")), true));
        nothing(FileChoice.read(Activity.RESULT_CANCELED, new Intent().setData(file("a")), false));
        nothing(FileChoice.read(Activity.RESULT_OK, null, true));
        nothing(FileChoice.read(Activity.RESULT_OK, new Intent(), true));
        nothing(FileChoice.read(Activity.RESULT_FIRST_USER, new Intent().setData(file("a")), true));
    }

    @Test public void oneFileComesFromTheResultData() {
        for (boolean multiple : new boolean[]{false, true}) {
            FileChoice choice = FileChoice.read(Activity.RESULT_OK, new Intent().setData(file("a")), multiple);
            assertArrayEquals(new Uri[]{file("a")}, choice.uris);
            assertFalse(choice.refused);
        }
    }

    @Test public void severalFilesComeFromTheClipInThePickersOrder() {
        Intent result = clip(file("c"), file("a"), file("b"));
        assertNull("the system picker leaves the data empty for a multiple choice", result.getData());
        FileChoice choice = FileChoice.read(Activity.RESULT_OK, result, true);
        assertArrayEquals(new Uri[]{file("c"), file("a"), file("b")}, choice.uris);
        assertFalse(choice.refused);
    }

    @Test public void aFileNamedTwiceIsHandedOverOnce() {
        assertArrayEquals(new Uri[]{file("a"), file("b")},
                FileChoice.read(Activity.RESULT_OK, clip(file("a"), file("b")).setData(file("a")), true).uris);
        assertArrayEquals(new Uri[]{file("a"), file("b")},
                FileChoice.read(Activity.RESULT_OK, clip(file("a"), file("a"), file("b"), file("a")), true).uris);
        assertArrayEquals(new Uri[]{file("a")},
                FileChoice.read(Activity.RESULT_OK, clip(file("a")).setData(file("a")), false).uris);
    }

    @Test public void anythingThatIsNotAContentAddressRefusesTheWholeChoice() {
        refused(FileChoice.read(Activity.RESULT_OK, clip(file("a"), Uri.parse("file:///sdcard/Download/b.wav")), true));
        refused(FileChoice.read(Activity.RESULT_OK, clip(file("a"), Uri.parse("https://example.invalid/b.wav")), true));
        refused(FileChoice.read(Activity.RESULT_OK, new Intent().setData(Uri.parse("file:///data/data/other/secret")), false));
        refused(FileChoice.read(Activity.RESULT_OK, new Intent().setData(Uri.parse("content:///no-owner")), false));
        Intent text = new Intent().setData(file("a"));
        text.setClipData(ClipData.newPlainText("label", "not a file"));
        refused(FileChoice.read(Activity.RESULT_OK, text, true));
    }

    @Test public void singleFileInputNeverGetsTwoFiles() {
        refused(FileChoice.read(Activity.RESULT_OK, clip(file("a"), file("b")), false));
        refused(FileChoice.read(Activity.RESULT_OK, clip(file("b")).setData(file("a")), false));
    }

    @Test public void pickerOnlyGainsPermissionToTakeSeveral() {
        String[] types = {"audio/mpeg", "audio/wav"};
        Intent base = new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("audio/*").putExtra(Intent.EXTRA_MIME_TYPES, types);
        Intent several = FileChoice.picker(base, true);
        assertSame(base, several);
        assertEquals(Intent.ACTION_GET_CONTENT, several.getAction());
        assertEquals("audio/*", several.getType());
        assertTrue(several.hasCategory(Intent.CATEGORY_OPENABLE));
        assertArrayEquals(types, several.getStringArrayExtra(Intent.EXTRA_MIME_TYPES));
        assertTrue(several.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false));
        assertEquals("no write or lasting access is asked for", 0, several.getFlags());
        assertNull(several.getComponent());

        Intent one = FileChoice.picker(new Intent(Intent.ACTION_GET_CONTENT).setType("audio/*"), false);
        assertFalse(one.hasExtra(Intent.EXTRA_ALLOW_MULTIPLE));
        assertEquals(0, one.getFlags());
    }
}
