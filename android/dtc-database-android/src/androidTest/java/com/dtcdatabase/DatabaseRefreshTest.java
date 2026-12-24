package com.dtcdatabase;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.*;

/**
 * Instrumented test: a stale or broken copy of the database on the device is
 * replaced from the bundled asset the next time the app starts.
 */
@RunWith(AndroidJUnit4.class)
public class DatabaseRefreshTest {

    private Context appContext;
    private File dbFile;
    private File stampFile;

    @Before
    public void setUp() throws Exception {
        appContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        dbFile = appContext.getDatabasePath("dtc_codes.db");
        stampFile = new File(dbFile.getPath() + DatabaseInstaller.STAMP_SUFFIX);
        forgetInstance();
    }

    @After
    public void tearDown() throws Exception {
        // Leave a good database behind for the other test classes.
        forgetInstance();
        DTCDatabase.getInstance(appContext);
    }

    @Test
    public void freshStartInstallsAWorkingDatabase() {
        dbFile.delete();
        stampFile.delete();

        DTCDatabase database = DTCDatabase.getInstance(appContext);

        assertNotNull(database.getDescription("P0420"));
        assertTrue("stamp should be written after the copy", stampFile.isFile());
    }

    @Test
    public void cutShortCopyWithoutStampIsReplaced() throws Exception {
        // What an interrupted first copy of an older library version left.
        stampFile.delete();
        write(dbFile, "SQLite format 3");

        DTCDatabase database = DTCDatabase.getInstance(appContext);

        assertNotNull(database.getDescription("P0420"));
    }

    @Test
    public void copyFromAnOlderInstallIsReplaced() throws Exception {
        // The stamp of an earlier install of the app, beside old content.
        DTCDatabase.getInstance(appContext).close();
        forgetInstance();
        write(stampFile, "1");
        write(dbFile, "old data");

        DTCDatabase database = DTCDatabase.getInstance(appContext);

        assertNotNull(database.getDescription("P0420"));
        assertNotEquals("1", new String(readAll(stampFile), StandardCharsets.UTF_8));
    }

    @Test
    public void currentCopyIsKeptOnTheNextStart() throws Exception {
        DTCDatabase.getInstance(appContext).getDescription("P0420");
        forgetInstance();
        long stampedAt = stampFile.lastModified();
        Thread.sleep(1100);

        DTCDatabase database = DTCDatabase.getInstance(appContext);

        assertNotNull(database.getDescription("P0420"));
        assertEquals("database must not be copied again", stampedAt, stampFile.lastModified());
    }

    /** Close the singleton and drop it, as if the app process had restarted. */
    private static void forgetInstance() throws Exception {
        Field field = DTCDatabase.class.getDeclaredField("instance");
        field.setAccessible(true);
        DTCDatabase current = (DTCDatabase) field.get(null);
        if (current != null) {
            current.close();
        }
        field.set(null, null);
    }

    private static void write(File file, String content) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static byte[] readAll(File file) throws IOException {
        byte[] data = new byte[(int) file.length()];
        try (FileInputStream in = new FileInputStream(file)) {
            int total = 0;
            int length;
            while (total < data.length
                    && (length = in.read(data, total, data.length - total)) != -1) {
                total += length;
            }
        }
        return data;
    }
}
