package com.dtcdatabase;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/**
 * Puts the bundled database file in place, and replaces it when the bundle changes.
 *
 * A small stamp file next to the database records which bundle the installed
 * copy came from. The copy is made again whenever the stamp is missing or
 * different, so new data reaches an installed app and an interrupted copy is
 * retried on the next start.
 *
 * The copy never writes to the final path: it goes to a temporary file that is
 * renamed over the database once it is complete and on disk. Call this before
 * anything in the process has opened the database.
 *
 * Plain Java with no Android classes, so it runs in JVM unit tests.
 */
final class DatabaseInstaller {

    /** Where the bundled database is read from. */
    interface Source {
        InputStream open() throws IOException;
    }

    static final String STAMP_SUFFIX = ".stamp";
    static final String TEMP_SUFFIX = ".tmp";
    static final String LOCK_SUFFIX = ".lock";

    // Files SQLite keeps beside a database. Left behind, they would be applied
    // to the new copy and corrupt it.
    private static final String[] SIDECAR_SUFFIXES = {"-journal", "-wal", "-shm"};

    private DatabaseInstaller() {
    }

    /**
     * Make sure {@code dbFile} holds the bundle identified by {@code stamp}.
     *
     * @param dbFile final path of the database
     * @param stamp  identifies the bundle; a different value means "copy again"
     * @param source opens the bundled database
     * @return true if the database was copied, false if it was already current
     * @throws IOException if the copy failed; the previous database, if any, is
     *                     left in place and the copy is retried on the next call
     */
    static synchronized boolean install(File dbFile, String stamp, Source source) throws IOException {
        File dir = dbFile.getAbsoluteFile().getParentFile();
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("Cannot create " + dir);
        }

        File stampFile = new File(dbFile.getPath() + STAMP_SUFFIX);
        File tempFile = new File(dbFile.getPath() + TEMP_SUFFIX);
        File lockFile = new File(dbFile.getPath() + LOCK_SUFFIX);

        // The file lock keeps a second process of the same app from copying at
        // the same time. Closing the file releases it.
        try (RandomAccessFile lock = new RandomAccessFile(lockFile, "rw")) {
            lock.getChannel().lock();

            if (dbFile.isFile() && stamp.equals(readStamp(stampFile))) {
                return false;
            }

            // No stamp from here until the new copy is in place: if the process
            // dies anywhere in between, the next start copies again.
            delete(stampFile);
            try {
                try (InputStream in = source.open();
                     FileOutputStream out = new FileOutputStream(tempFile)) {
                    byte[] buffer = new byte[8192];
                    int length;
                    while ((length = in.read(buffer)) != -1) {
                        out.write(buffer, 0, length);
                    }
                    out.getFD().sync();
                }
                for (String suffix : SIDECAR_SUFFIXES) {
                    delete(new File(dbFile.getPath() + suffix));
                }
                if (!tempFile.renameTo(dbFile)) {
                    throw new IOException("Cannot move " + tempFile + " to " + dbFile);
                }
            } finally {
                // Already gone after a successful rename.
                tempFile.delete();
            }

            try (FileOutputStream out = new FileOutputStream(stampFile)) {
                out.write(stamp.getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            return true;
        }
    }

    /** The stored stamp, or null if there is none or it cannot be read. */
    private static String readStamp(File stampFile) {
        if (!stampFile.isFile()) {
            return null;
        }
        try (InputStream in = new FileInputStream(stampFile)) {
            byte[] buffer = new byte[256];
            int total = 0;
            int length;
            while (total < buffer.length
                    && (length = in.read(buffer, total, buffer.length - total)) != -1) {
                total += length;
            }
            return new String(buffer, 0, total, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    private static void delete(File file) throws IOException {
        if (file.exists() && !file.delete()) {
            throw new IOException("Cannot delete " + file);
        }
    }
}
