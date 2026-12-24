package com.dtcdatabase;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * JVM tests for the code that copies the bundled database into place.
 * No device needed: DatabaseInstaller uses no Android classes.
 */
public class DatabaseInstallerTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private File dbFile;

    @Before
    public void setUp() {
        // The databases folder does not exist on a fresh install.
        dbFile = new File(new File(folder.getRoot(), "databases"), "dtc_codes.db");
    }

    @Test
    public void firstRunCopiesTheBundle() throws IOException {
        assertTrue(DatabaseInstaller.install(dbFile, "1", bundle("first data")));

        assertEquals("first data", read(dbFile));
        assertFalse(sibling(DatabaseInstaller.TEMP_SUFFIX).exists());
    }

    @Test
    public void sameBundleIsNotCopiedAgain() throws IOException {
        DatabaseInstaller.install(dbFile, "1", bundle("first data"));

        boolean copied = DatabaseInstaller.install(dbFile, "1", () -> {
            throw new AssertionError("the bundle must not be opened again");
        });

        assertFalse(copied);
        assertEquals("first data", read(dbFile));
    }

    @Test
    public void newBundleReplacesTheOldCopy() throws IOException {
        DatabaseInstaller.install(dbFile, "1", bundle("first data"));

        assertTrue(DatabaseInstaller.install(dbFile, "2", bundle("corrected data")));

        assertEquals("corrected data", read(dbFile));
    }

    @Test
    public void copyLeftByAnOlderLibraryIsReplaced() throws IOException {
        // Older versions wrote straight to the final path and kept no stamp,
        // so the file may be stale or cut short.
        write(dbFile, "half a datab");

        assertTrue(DatabaseInstaller.install(dbFile, "1", bundle("whole database")));

        assertEquals("whole database", read(dbFile));
    }

    @Test
    public void missingDatabaseIsCopiedEvenWhenTheStampMatches() throws IOException {
        DatabaseInstaller.install(dbFile, "1", bundle("first data"));
        assertTrue(dbFile.delete());

        assertTrue(DatabaseInstaller.install(dbFile, "1", bundle("first data")));

        assertEquals("first data", read(dbFile));
    }

    @Test
    public void failedCopyKeepsTheOldDatabaseAndIsRetried() throws IOException {
        DatabaseInstaller.install(dbFile, "1", bundle("first data"));
        BreakingStream broken = new BreakingStream("corrected data", 5);

        try {
            DatabaseInstaller.install(dbFile, "2", () -> broken);
            fail("a failed copy must be reported");
        } catch (IOException expected) {
            // The old database is still whole, nothing half-written is left,
            // and the stream was closed.
            assertEquals("first data", read(dbFile));
            assertFalse(sibling(DatabaseInstaller.TEMP_SUFFIX).exists());
            assertTrue(broken.closed);
        }

        // The next start tries again, even if the bundle is back to the one
        // that was installed before.
        assertTrue(DatabaseInstaller.install(dbFile, "1", bundle("first data again")));
        assertEquals("first data again", read(dbFile));
    }

    @Test
    public void failedFirstCopyLeavesNoDatabaseAndIsRetried() throws IOException {
        try {
            DatabaseInstaller.install(dbFile, "1", () -> new BreakingStream("first data", 5));
            fail("a failed copy must be reported");
        } catch (IOException expected) {
            assertFalse(dbFile.exists());
        }

        assertTrue(DatabaseInstaller.install(dbFile, "1", bundle("first data")));
        assertEquals("first data", read(dbFile));
    }

    @Test
    public void copyCutOffBeforeTheRenameIsRetried() throws IOException {
        // The process died mid-copy: an old database, a partial temporary file
        // and no stamp.
        DatabaseInstaller.install(dbFile, "1", bundle("first data"));
        assertTrue(sibling(DatabaseInstaller.STAMP_SUFFIX).delete());
        write(sibling(DatabaseInstaller.TEMP_SUFFIX), "correc");

        assertTrue(DatabaseInstaller.install(dbFile, "2", bundle("corrected data")));

        assertEquals("corrected data", read(dbFile));
        assertFalse(sibling(DatabaseInstaller.TEMP_SUFFIX).exists());
    }

    @Test
    public void journalFilesOfTheOldCopyAreRemoved() throws IOException {
        DatabaseInstaller.install(dbFile, "1", bundle("first data"));
        write(sibling("-journal"), "old journal");
        write(sibling("-wal"), "old wal");
        write(sibling("-shm"), "old shm");

        DatabaseInstaller.install(dbFile, "2", bundle("corrected data"));

        assertFalse(sibling("-journal").exists());
        assertFalse(sibling("-wal").exists());
        assertFalse(sibling("-shm").exists());
    }

    @Test
    public void largeBundleIsCopiedByteForByte() throws IOException {
        byte[] data = new byte[100_000];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) (i * 31);
        }

        DatabaseInstaller.install(dbFile, "1", () -> new ByteArrayInputStream(data));

        assertArrayEquals(data, Files.readAllBytes(dbFile.toPath()));
    }

    private File sibling(String suffix) {
        return new File(dbFile.getPath() + suffix);
    }

    private static DatabaseInstaller.Source bundle(String content) {
        return () -> new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
    }

    private static String read(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    private static void write(File file, String content) throws IOException {
        file.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Gives a few bytes, then fails like a full disk or a broken asset would. */
    private static final class BreakingStream extends InputStream {
        private final byte[] data;
        private final int failAt;
        private int position;
        boolean closed;

        BreakingStream(String content, int failAt) {
            this.data = content.getBytes(StandardCharsets.UTF_8);
            this.failAt = failAt;
        }

        @Override
        public int read() throws IOException {
            if (position >= failAt) {
                throw new IOException("simulated read failure");
            }
            return data[position++] & 0xff;
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
