package xyz.haoduoyu.personal.pwa;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;

import java.util.LinkedHashSet;

/**
 * What the system picker handed back for a page's {@code <input type=file>}.
 *
 * <p>{@code WebChromeClient.FileChooserParams.parseResult} only reads {@link Intent#getData()}.
 * A picker returns several files in {@link Intent#getClipData()} and leaves the data empty, so the
 * system helper answers "nothing chosen" and the page never hears about the files.
 */
public final class FileChoice {
    /** The chosen files in the picker's order, or null when the page gets nothing. */
    public final Uri[] uris;
    /** Something was chosen, but it cannot be handed to the page as it is. The user is told. */
    public final boolean refused;

    private FileChoice(Uri[] uris, boolean refused) {
        this.uris = uris;
        this.refused = refused;
    }

    /** Older system WebViews leave this out of createIntent(), so the picker would only take one file. */
    public static Intent picker(Intent base, boolean multiple) {
        if (multiple) base.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        return base;
    }

    /**
     * Reads a picker result. Only {@code content:} addresses are passed on, each file once.
     * A result that also holds anything else, or more than one file for a single-file input, is
     * refused as a whole: handing over a part of it would silently lose the rest.
     */
    public static FileChoice read(int resultCode, Intent data, boolean multiple) {
        if (resultCode != Activity.RESULT_OK || data == null) return new FileChoice(null, false);
        LinkedHashSet<Uri> chosen = new LinkedHashSet<>();
        boolean odd = false;
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                ClipData.Item item = clip.getItemAt(i);
                Uri uri = item == null ? null : item.getUri();
                if (usable(uri)) chosen.add(uri); else odd = true;
            }
        }
        Uri single = data.getData();
        if (single != null) {
            if (usable(single)) chosen.add(single); else odd = true;
        }
        if (chosen.isEmpty() && !odd) return new FileChoice(null, false);
        if (odd || !multiple && chosen.size() > 1) return new FileChoice(null, true);
        return new FileChoice(chosen.toArray(new Uri[0]), false);
    }

    private static boolean usable(Uri uri) {
        return uri != null && "content".equals(uri.getScheme()) && uri.getAuthority() != null && !uri.getAuthority().isEmpty();
    }

    /** For the emulator log only: how the picker answered, without any file name. */
    static String shape(int resultCode, Intent data) {
        ClipData clip = data == null ? null : data.getClipData();
        return "code=" + resultCode + " data=" + (data != null && data.getData() != null)
                + " clip=" + (clip == null ? -1 : clip.getItemCount());
    }
}
