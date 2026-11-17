package xyz.haoduoyu.verification;

import android.content.Context;
import android.content.ContextWrapper;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.io.FileOutputStream;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;
import org.robolectric.shadows.ShadowLog;
import static org.junit.Assert.assertTrue;

/** A harness environment probe, kept separate from all application regression counts. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public final class NativeEnvironmentCheck {
    private JSONObject probe(File database) throws Exception {
        File parent = database.getParentFile();
        boolean madeDirectories = parent.mkdirs();
        JSONObject result = new JSONObject()
                .put("path", database.getAbsolutePath())
                .put("canonical_path", database.getCanonicalPath())
                .put("path_length", database.getAbsolutePath().length())
                .put("parent_exists", parent.exists())
                .put("parent_is_directory", parent.isDirectory())
                .put("parent_can_write", parent.canWrite())
                .put("mkdirs_created", madeDirectories);
        try (FileOutputStream output = new FileOutputStream(new File(parent, "java-write-probe.txt"))) {
            output.write("synthetic environment probe".getBytes("UTF-8"));
            result.put("java_file_write", true);
        } catch (Exception failure) {
            result.put("java_file_write", false).put("java_file_error", failure.toString());
        }
        try (SQLiteDatabase connection = SQLiteDatabase.openOrCreateDatabase(database, null)) {
            connection.execSQL("CREATE TABLE environment_probe (value TEXT NOT NULL)");
            connection.execSQL("INSERT INTO environment_probe VALUES ('synthetic')");
            try (Cursor cursor = connection.rawQuery("SELECT value FROM environment_probe", null)) {
                result.put("native_open", cursor.moveToFirst() && "synthetic".equals(cursor.getString(0)));
            }
        } catch (Throwable failure) {
            result.put("native_open", false).put("native_error", failure.toString());
            if (failure.getCause() != null) result.put("native_cause", failure.getCause().toString());
        }
        System.out.println("NATIVE_ENVIRONMENT " + result.toString());
        return result;
    }

    @Test public void compareDefaultContextPathWithExplicitShortPrivatePath() throws Exception {
        ShadowLog.stream = System.out;
        Context application = RuntimeEnvironment.getApplication();
        JSONObject normal = probe(application.getDatabasePath("native-environment-probe.db"));
        File allowedRoot = new File(System.getProperty("java.io.tmpdir"), "native-environment-probe").getCanonicalFile();
        File privateDirectory = new File(allowedRoot, "environment-" + System.nanoTime()).getCanonicalFile();
        assertTrue("Diagnostic path must stay in its explicitly authorized private root",
                privateDirectory.toPath().startsWith(allowedRoot.toPath()));
        Context shortContext = new ContextWrapper(application) {
            @Override public File getDatabasePath(String name) { return new File(privateDirectory, name); }
        };
        JSONObject shorter = probe(shortContext.getDatabasePath("native-environment-probe.db"));
        assertTrue("Native SQLite must open the short synthetic database: " + shorter,
                shorter.getBoolean("native_open"));
        assertTrue("Native SQLite must open the ordinary Robolectric context database: " + normal,
                normal.getBoolean("native_open"));
    }
}
