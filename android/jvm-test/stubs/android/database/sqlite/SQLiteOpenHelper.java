package android.database.sqlite;

import android.content.Context;

/**
 * JVM stand-in for the Android class. Like the platform helper it opens the
 * file at Context.getDatabasePath(name) on first use, calls onCreate when the
 * file's user_version is 0 and onUpgrade when it is older than the version
 * asked for, then stores that version.
 */
public abstract class SQLiteOpenHelper {
    private final Context context;
    private final String name;
    private final int newVersion;
    private SQLiteDatabase database;

    public SQLiteOpenHelper(Context context, String name, SQLiteDatabase.CursorFactory factory, int version) {
        this.context = context;
        this.name = name;
        this.newVersion = version;
    }

    public abstract void onCreate(SQLiteDatabase db);

    public abstract void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion);

    public synchronized SQLiteDatabase getReadableDatabase() {
        if (database == null) {
            SQLiteDatabase db = SQLiteDatabase.open(context.getDatabasePath(name));
            int version = db.getVersion();
            if (version != newVersion) {
                if (version == 0) {
                    onCreate(db);
                } else if (version < newVersion) {
                    onUpgrade(db, version, newVersion);
                } else {
                    db.close();
                    throw new IllegalStateException("Can't downgrade database from version "
                            + version + " to " + newVersion);
                }
                db.setVersion(newVersion);
            }
            database = db;
        }
        return database;
    }

    public synchronized void close() {
        if (database != null) {
            database.close();
            database = null;
        }
    }
}
