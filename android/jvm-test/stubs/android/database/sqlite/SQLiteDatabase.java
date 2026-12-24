package android.database.sqlite;

import android.database.Cursor;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * JVM stand-in for the Android class, over the sqlite-jdbc driver: only what
 * DTCDatabase and the SQLiteOpenHelper stand-in call.
 */
public final class SQLiteDatabase {
    /** Present so the helper's constructor has the platform's signature. */
    public interface CursorFactory {
    }

    private final Connection connection;

    private SQLiteDatabase(Connection connection) {
        this.connection = connection;
    }

    static SQLiteDatabase open(File path) {
        try {
            return new SQLiteDatabase(DriverManager.getConnection("jdbc:sqlite:" + path.getPath()));
        } catch (SQLException e) {
            throw new RuntimeException("Could not open " + path, e);
        }
    }

    /** Like the platform method, every argument is bound as text. */
    public Cursor rawQuery(String sql, String[] selectionArgs) {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            if (selectionArgs != null) {
                for (int i = 0; i < selectionArgs.length; i++) {
                    statement.setString(i + 1, selectionArgs[i]);
                }
            }
            try (ResultSet resultSet = statement.executeQuery()) {
                ResultSetMetaData meta = resultSet.getMetaData();
                String[] columns = new String[meta.getColumnCount()];
                for (int i = 0; i < columns.length; i++) {
                    columns[i] = meta.getColumnName(i + 1);
                }
                List<String[]> rows = new ArrayList<>();
                while (resultSet.next()) {
                    String[] row = new String[columns.length];
                    for (int i = 0; i < columns.length; i++) {
                        row[i] = resultSet.getString(i + 1);
                    }
                    rows.add(row);
                }
                return new RowsCursor(columns, rows);
            }
        } catch (SQLException e) {
            throw new RuntimeException(e.getMessage() + " in: " + sql, e);
        }
    }

    public void execSQL(String sql) {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        } catch (SQLException e) {
            throw new RuntimeException(e.getMessage() + " in: " + sql, e);
        }
    }

    public int getVersion() {
        Cursor cursor = rawQuery("PRAGMA user_version", null);
        try {
            return cursor.moveToFirst() ? cursor.getInt(0) : 0;
        } finally {
            cursor.close();
        }
    }

    public void setVersion(int version) {
        execSQL("PRAGMA user_version = " + version);
    }

    public void close() {
        try {
            connection.close();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /** The rows of one query, read in full before the statement is closed. */
    private static final class RowsCursor implements Cursor {
        private final String[] columns;
        private final List<String[]> rows;
        private int position = -1;
        private boolean closed;

        RowsCursor(String[] columns, List<String[]> rows) {
            this.columns = columns;
            this.rows = rows;
        }

        @Override
        public boolean moveToFirst() {
            position = 0;
            return !rows.isEmpty();
        }

        @Override
        public boolean moveToNext() {
            position++;
            return position < rows.size();
        }

        @Override
        public int getColumnIndexOrThrow(String columnName) {
            for (int i = 0; i < columns.length; i++) {
                if (columns[i].equalsIgnoreCase(columnName)) {
                    return i;
                }
            }
            throw new IllegalArgumentException("column '" + columnName + "' does not exist");
        }

        @Override
        public String getString(int columnIndex) {
            if (closed) {
                throw new IllegalStateException("the cursor is closed");
            }
            return rows.get(position)[columnIndex];
        }

        @Override
        public int getInt(int columnIndex) {
            String value = getString(columnIndex);
            return value == null ? 0 : Integer.parseInt(value);
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
