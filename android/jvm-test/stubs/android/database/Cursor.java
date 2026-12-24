package android.database;

/** JVM stand-in for the Android interface: only what DTCDatabase calls. */
public interface Cursor {
    boolean moveToFirst();

    boolean moveToNext();

    int getColumnIndexOrThrow(String columnName);

    String getString(int columnIndex);

    int getInt(int columnIndex);

    void close();
}
