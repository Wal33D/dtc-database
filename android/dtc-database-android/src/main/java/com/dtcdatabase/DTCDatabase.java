package com.dtcdatabase;

import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * DTC Database Helper for Android
 *
 * Provides access to 18,655 OBD-II diagnostic code definitions including
 * generic SAE J2012 standard codes and manufacturer-specific definitions.
 *
 * Features:
 * - 9,341 generic OBD-II codes
 * - 9,314 manufacturer-specific definitions across 31 manufacturers
 *   and a mixed list (OTHER) of codes whose make is not recorded
 * - Fast lookup with built-in caching
 * - Full-text search capability
 * - Thread-safe singleton pattern
 * - Works completely offline (no network required)
 *
 * Example usage:
 * <pre>
 * DTCDatabase db = DTCDatabase.getInstance(context);
 *
 * // Single code lookup
 * String description = db.getDescription("P0420");
 *
 * // Search for codes
 * List&lt;DTC&gt; results = db.searchByKeyword("oxygen");
 *
 * // Get manufacturer-specific codes
 * List&lt;DTC&gt; fordCodes = db.getManufacturerCodes("FORD");
 * </pre>
 *
 * Lookup rules, shared with the Python, Java and TypeScript wrappers
 * (docs/API.md, "Lookup Rules"): case and surrounding spaces do not matter in
 * a code or a manufacturer name, and the make names a VIN decoder returns are
 * accepted next to the keys the database stores ("CHEVROLET" for CHEVY,
 * "MERCEDES-BENZ" or "MERCEDES BENZ" for MERCEDES, "VW" for VOLKSWAGEN).
 *
 * @author Wal33D
 * @email aquataze@yahoo.com
 */
public class DTCDatabase extends SQLiteOpenHelper {
    private static final String DATABASE_NAME = "dtc_codes.db";
    private static final int DATABASE_VERSION = 1;
    private static final String TABLE_NAME = "dtc_definitions";

    // Column names
    private static final String COL_CODE = "code";
    private static final String COL_DESCRIPTION = "description";
    private static final String COL_TYPE = "type";
    private static final String COL_MANUFACTURER = "manufacturer";
    private static final String COL_LOCALE = "locale";
    private static final String COL_IS_GENERIC = "is_generic";

    /** Order of search and type lists, the same in the four wrappers: LIMIT must not cut off the generic rows. */
    private static final String LIST_ORDER =
            " ORDER BY " + COL_IS_GENERIC + " DESC, " + COL_CODE + " ASC, " + COL_MANUFACTURER + " ASC";
    private static final String GENERIC = "GENERIC";

    /**
     * Make names an app may pass (a VIN decoder returns "CHEVROLET" and
     * "MERCEDES-BENZ") that differ from the key the database stores.
     * The Python, Java and TypeScript wrappers carry the same table;
     * tests/lookup_cases.json checks that all of them resolve the same names.
     */
    private static final Map<String, String> MANUFACTURER_ALIASES = new HashMap<>();

    static {
        MANUFACTURER_ALIASES.put("CHEVROLET", "CHEVY");
        MANUFACTURER_ALIASES.put("MERCEDES-BENZ", "MERCEDES");
        MANUFACTURER_ALIASES.put("MERCEDES BENZ", "MERCEDES");
        MANUFACTURER_ALIASES.put("VW", "VOLKSWAGEN");
    }

    private Context context;
    private static DTCDatabase instance;
    private String databasePath;
    private volatile String currentLocale = "en"; // Default to English

    // Cache for frequently accessed codes (limit to 100 entries)
    private final Map<List<String>, String> descriptionCache =
            Collections.synchronizedMap(new HashMap<List<String>, String>());
    private static final int CACHE_MAX_SIZE = 100;

    /**
     * Get singleton instance of DTCDatabase
     *
     * @param context Android context (will use application context)
     * @return DTCDatabase instance
     */
    public static synchronized DTCDatabase getInstance(Context context) {
        if (instance == null) {
            instance = new DTCDatabase(context.getApplicationContext());
        }
        return instance;
    }

    private DTCDatabase(Context context) {
        super(context, DATABASE_NAME, null, DATABASE_VERSION);
        this.context = context;
        this.databasePath = context.getDatabasePath(DATABASE_NAME).getPath();

        // Before the helper opens the database: put the bundled copy in place,
        // or replace an older or incomplete one.
        installBundledDatabase();
    }

    /**
     * Copy the database from assets when there is no complete copy yet, or when
     * the app has been installed or updated since the last copy was made.
     */
    private void installBundledDatabase() {
        try {
            DatabaseInstaller.install(new File(databasePath), bundleStamp(),
                    () -> context.getAssets().open(DATABASE_NAME));
        } catch (IOException e) {
            throw new RuntimeException("Failed to copy database from assets", e);
        }
    }

    /**
     * Identifies the bundle the database is copied from. The asset can only
     * change when the app package is replaced, so the package's last update
     * time is used: every app update copies the database again.
     */
    private String bundleStamp() {
        try {
            return String.valueOf(context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0).lastUpdateTime);
        } catch (PackageManager.NameNotFoundException e) {
            // Not expected for the app's own package. A stamp that never
            // matches makes every start copy again, which is slow but correct.
            return "unknown-" + System.nanoTime();
        }
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        // Database is copied from assets, so onCreate is not typically called
        // But we include the schema for reference
        String createTable = "CREATE TABLE IF NOT EXISTS " + TABLE_NAME + " (" +
                COL_CODE + " TEXT NOT NULL, " +
                COL_MANUFACTURER + " TEXT NOT NULL, " +
                COL_DESCRIPTION + " TEXT NOT NULL, " +
                COL_TYPE + " TEXT NOT NULL, " +
                COL_LOCALE + " TEXT NOT NULL DEFAULT 'en', " +
                COL_IS_GENERIC + " BOOLEAN DEFAULT 0, " +
                "PRIMARY KEY (" + COL_CODE + ", " + COL_MANUFACTURER + ", " + COL_LOCALE + "))";
        db.execSQL(createTable);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // Nothing to do. New data arrives through installBundledDatabase(),
        // before the database is open. Copying over the file here, while the
        // helper holds it open in a transaction, would corrupt it.
    }

    /**
     * The text without the spaces around it. Not trim(), which keeps a
     * no-break space (U+00A0), common in text pasted from a web page or a PDF.
     * What counts as a space is in isSpace.
     */
    private static String strip(String text) {
        int start = 0;
        int end = text.length();
        while (start < end && isSpace(text.charAt(start))) {
            start++;
        }
        while (end > start && isSpace(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(start, end);
    }

    /**
     * The control characters up to the space, U+007F to the no-break space
     * U+00A0, the other Unicode spaces, and the byte order mark. Written out,
     * because every language and Java version has a set of its own. All four
     * wrappers carry this set (docs/API.md, "Lookup Rules");
     * tests/lookup_cases.json checks each character.
     */
    private static boolean isSpace(char c) {
        return c <= 0x0020
            || (c >= 0x007F && c <= 0x00A0)
            || c == 0x1680
            || (c >= 0x2000 && c <= 0x200A)
            || c == 0x2028 || c == 0x2029 || c == 0x202F || c == 0x205F || c == 0x3000
            || c == 0xFEFF;
    }

    /**
     * The code as the database stores it: no surrounding spaces, upper case.
     * Empty for null. Locale.ROOT, so a Turkish phone does not turn "i" into
     * a dotted capital that matches nothing.
     */
    static String normalizeCode(String code) {
        return code == null ? "" : strip(code).toUpperCase(Locale.ROOT);
    }

    /**
     * The key the database stores for a manufacturer name, or null when the
     * name is null or blank (no manufacturer: only GENERIC is looked up).
     */
    static String normalizeManufacturer(String manufacturer) {
        if (manufacturer == null) {
            return null;
        }
        String cleaned = strip(manufacturer).toUpperCase(Locale.ROOT);
        if (cleaned.isEmpty()) {
            return null;
        }
        // Not Map.getOrDefault: that needs API 24 and minSdk is 21.
        String stored = MANUFACTURER_ALIASES.get(cleaned);
        return stored != null ? stored : cleaned;
    }

    private static DTC readDTC(Cursor cursor) {
        return new DTC(
            cursor.getString(cursor.getColumnIndexOrThrow(COL_CODE)),
            cursor.getString(cursor.getColumnIndexOrThrow(COL_DESCRIPTION)),
            cursor.getString(cursor.getColumnIndexOrThrow(COL_TYPE)),
            cursor.getString(cursor.getColumnIndexOrThrow(COL_MANUFACTURER))
        );
    }

    /**
     * Get description for a DTC code (generic codes only, current locale)
     *
     * @param code The DTC code (e.g., "P0420"; case and surrounding spaces do not matter)
     * @return Description or null if not found
     */
    public String getDescription(String code) {
        return getDescription(code, null);
    }

    /**
     * Get description for a DTC code with manufacturer context
     * Falls back to generic if manufacturer-specific not found
     *
     * @param code The DTC code (e.g., "P0420"; case and surrounding spaces do not matter)
     * @param manufacturer Manufacturer name (e.g., "FORD" or "Chevrolet"; null or blank for generic only)
     * @return Description or null if not found
     */
    public String getDescription(String code, String manufacturer) {
        String normalizedCode = normalizeCode(code);
        if (normalizedCode.isEmpty()) {
            return null;
        }

        String normalizedManufacturer = normalizeManufacturer(manufacturer);
        // Not one joined text: a code or a make may hold any separator.
        List<String> cacheKey = Arrays.asList(
                normalizedCode, normalizedManufacturer != null ? normalizedManufacturer : GENERIC, currentLocale);

        // One get, not containsKey and then get: another thread may clear or
        // evict the entry in between, and null means "no such code".
        String cached = descriptionCache.get(cacheKey);
        if (cached != null) {
            return cached;
        }

        DTC dtc = getDTC(normalizedCode, normalizedManufacturer);
        if (dtc == null) {
            return null;
        }

        // Add to cache if cache not full
        if (descriptionCache.size() < CACHE_MAX_SIZE) {
            descriptionCache.put(cacheKey, dtc.description);
        }

        return dtc.description;
    }

    /**
     * Get full DTC object with all information (generic only)
     *
     * @param code The DTC code
     * @return DTC object or null if not found
     */
    public DTC getDTC(String code) {
        return getDTC(code, null);
    }

    /**
     * Get full DTC object with manufacturer context
     * Falls back to generic if manufacturer-specific not found
     *
     * @param code The DTC code
     * @param manufacturer Manufacturer name (null for generic only)
     * @return DTC object or null if not found
     */
    public DTC getDTC(String code, String manufacturer) {
        String normalizedCode = normalizeCode(code);
        if (normalizedCode.isEmpty()) {
            return null;
        }

        SQLiteDatabase db = getReadableDatabase();
        DTC dtc = null;

        // Try manufacturer-specific first if provided
        String normalizedManufacturer = normalizeManufacturer(manufacturer);
        if (normalizedManufacturer != null) {
            String query = "SELECT * FROM " + TABLE_NAME +
                          " WHERE " + COL_CODE + " = ? AND " + COL_MANUFACTURER + " = ? AND " + COL_LOCALE + " = ?";
            Cursor cursor = db.rawQuery(query, new String[]{normalizedCode, normalizedManufacturer, currentLocale});

            if (cursor.moveToFirst()) {
                dtc = readDTC(cursor);
            }
            cursor.close();
        }

        // Fall back to generic if no manufacturer-specific found
        if (dtc == null) {
            String query = "SELECT * FROM " + TABLE_NAME +
                          " WHERE " + COL_CODE + " = ? AND " + COL_MANUFACTURER + " = '" + GENERIC + "' AND " + COL_LOCALE + " = ?";
            Cursor cursor = db.rawQuery(query, new String[]{normalizedCode, currentLocale});

            if (cursor.moveToFirst()) {
                dtc = readDTC(cursor);
            }
            cursor.close();
        }

        return dtc;
    }

    /**
     * Every definition of a code: the standard (generic) one first if there
     * is one, then each manufacturer's, in manufacturer order. Empty if the
     * code is not in the database.
     *
     * Use this to show what a manufacturer-specific code means on each make
     * when the vehicle's make is not known (P1690 has one meaning for Ford
     * and another for GM, and no generic one).
     *
     * @param code The DTC code
     * @return List of definitions, current locale only
     */
    public List<DTC> getDefinitions(String code) {
        List<DTC> results = new ArrayList<>();

        String normalizedCode = normalizeCode(code);
        if (normalizedCode.isEmpty()) {
            return results;
        }

        SQLiteDatabase db = getReadableDatabase();
        String query = "SELECT * FROM " + TABLE_NAME +
                      " WHERE " + COL_CODE + " = ? AND " + COL_LOCALE + " = ?" +
                      " ORDER BY (" + COL_MANUFACTURER + " = '" + GENERIC + "') DESC, " + COL_MANUFACTURER + " ASC";
        Cursor cursor = db.rawQuery(query, new String[]{normalizedCode, currentLocale});

        while (cursor.moveToNext()) {
            results.add(readDTC(cursor));
        }
        cursor.close();

        return results;
    }

    /**
     * Get multiple codes at once (batch lookup, generic definitions only)
     *
     * @param codes List of DTC codes
     * @return Map of code to description (uppercase codes)
     */
    public Map<String, String> getDescriptions(List<String> codes) {
        return getDescriptions(codes, null);
    }

    /**
     * Get multiple codes at once with the same manufacturer context as
     * {@link #getDescription(String, String)}
     *
     * @param codes List of DTC codes
     * @param manufacturer Manufacturer name (null or blank for generic only)
     * @return Map of code to description, in the order given. Keys are the
     *         codes trimmed and in upper case; codes with no definition are
     *         left out.
     */
    public Map<String, String> getDescriptions(List<String> codes, String manufacturer) {
        Map<String, String> results = new LinkedHashMap<>();

        if (codes == null || codes.isEmpty()) {
            return results;
        }

        for (String code : codes) {
            String normalizedCode = normalizeCode(code);
            String desc = getDescription(normalizedCode, manufacturer);
            if (desc != null) {
                results.put(normalizedCode, desc);
            }
        }

        return results;
    }

    /**
     * Search codes by keyword in code or description
     *
     * @param keyword Search term (case-insensitive)
     * @return List of matching DTCs (limited to 50 results)
     */
    public List<DTC> searchByKeyword(String keyword) {
        return searchByKeyword(keyword, 50);
    }

    /**
     * Search codes by keyword with custom limit
     * Searches in current locale only
     *
     * @param keyword Search term (case and surrounding spaces do not matter)
     * @param limit Maximum number of results
     * @return List of matching DTCs, generic ones first, then in code order;
     *         empty for a blank keyword or a limit of 0 or less
     */
    public List<DTC> searchByKeyword(String keyword, int limit) {
        List<DTC> results = new ArrayList<>();

        String cleaned = keyword == null ? "" : strip(keyword);
        if (cleaned.isEmpty() || limit <= 0) {
            return results;
        }

        SQLiteDatabase db = getReadableDatabase();
        String query = "SELECT * FROM " + TABLE_NAME +
                      " WHERE (" + COL_DESCRIPTION + " LIKE ? ESCAPE '\\' OR " + COL_CODE + " LIKE ? ESCAPE '\\') " +
                      " AND " + COL_LOCALE + " = ?" + LIST_ORDER + " LIMIT ?";
        // % and _ are wildcards in LIKE; the caller means the characters.
        String escaped = cleaned.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        String searchTerm = "%" + escaped + "%";
        Cursor cursor = db.rawQuery(query, new String[]{searchTerm, searchTerm, currentLocale, String.valueOf(limit)});

        while (cursor.moveToNext()) {
            results.add(readDTC(cursor));
        }
        cursor.close();

        return results;
    }

    /**
     * Get codes by type (P, B, C, U)
     *
     * @param type Code type character ('P', 'B', 'C', or 'U')
     * @return List of codes (limited to 100 results)
     */
    public List<DTC> getCodesByType(char type) {
        return getCodesByType(type, 100);
    }

    /**
     * Get codes by type with custom limit
     * Returns codes in current locale only
     *
     * @param type Code type character ('P', 'B', 'C', or 'U'; case does not matter)
     * @param limit Maximum number of results
     * @return List of codes, generic ones first, then in code order
     */
    public List<DTC> getCodesByType(char type, int limit) {
        List<DTC> results = new ArrayList<>();
        if (limit <= 0) {
            return results;
        }
        String normalizedType = String.valueOf(Character.toUpperCase(type));

        SQLiteDatabase db = getReadableDatabase();
        String query = "SELECT * FROM " + TABLE_NAME +
                      " WHERE " + COL_TYPE + " = ? AND " + COL_LOCALE + " = ?" + LIST_ORDER + " LIMIT ?";
        Cursor cursor = db.rawQuery(query, new String[]{normalizedType, currentLocale, String.valueOf(limit)});

        while (cursor.moveToNext()) {
            results.add(readDTC(cursor));
        }
        cursor.close();

        return results;
    }

    /**
     * Get manufacturer-specific codes
     *
     * @param manufacturer Manufacturer name (e.g., "FORD", "Toyota", "MERCEDES-BENZ")
     * @return List of manufacturer codes in code order (limited to 200 results)
     */
    public List<DTC> getManufacturerCodes(String manufacturer) {
        return getManufacturerCodes(manufacturer, 200);
    }

    /**
     * Get manufacturer-specific codes with custom limit
     * Returns codes in current locale only
     *
     * @param manufacturer Manufacturer name (case and surrounding spaces do not matter)
     * @param limit Maximum number of results
     * @return List of manufacturer codes in code order
     */
    public List<DTC> getManufacturerCodes(String manufacturer, int limit) {
        List<DTC> results = new ArrayList<>();

        String normalizedManufacturer = normalizeManufacturer(manufacturer);
        if (normalizedManufacturer == null || limit <= 0) {
            return results;
        }

        SQLiteDatabase db = getReadableDatabase();
        String query = "SELECT * FROM " + TABLE_NAME +
                      " WHERE " + COL_MANUFACTURER + " = ? AND " + COL_LOCALE + " = ?" +
                      " ORDER BY " + COL_CODE + " ASC LIMIT ?";
        Cursor cursor = db.rawQuery(query, new String[]{normalizedManufacturer, currentLocale, String.valueOf(limit)});

        while (cursor.moveToNext()) {
            results.add(readDTC(cursor));
        }
        cursor.close();

        return results;
    }

    /**
     * Get database statistics
     *
     * @return Map with statistics (total_codes, generic_codes, manufacturer_codes)
     */
    public Map<String, Integer> getStatistics() {
        Map<String, Integer> stats = new HashMap<>();
        SQLiteDatabase db = getReadableDatabase();

        // Total rows for the active locale.
        Cursor cursor = db.rawQuery(
            "SELECT COUNT(*) FROM " + TABLE_NAME + " WHERE " + COL_LOCALE + " = ?",
            new String[]{currentLocale}
        );
        if (cursor.moveToFirst()) {
            stats.put("total_codes", cursor.getInt(0));
        }
        cursor.close();

        // Generic rows are stored with manufacturer='GENERIC'.
        cursor = db.rawQuery(
            "SELECT COUNT(*) FROM " + TABLE_NAME +
                " WHERE " + COL_MANUFACTURER + " = 'GENERIC' AND " + COL_LOCALE + " = ?",
            new String[]{currentLocale}
        );
        if (cursor.moveToFirst()) {
            stats.put("generic_codes", cursor.getInt(0));
        }
        cursor.close();

        // Manufacturer-specific rows exclude GENERIC.
        cursor = db.rawQuery(
            "SELECT COUNT(*) FROM " + TABLE_NAME +
                " WHERE " + COL_MANUFACTURER + " != 'GENERIC' AND " + COL_LOCALE + " = ?",
            new String[]{currentLocale}
        );
        if (cursor.moveToFirst()) {
            stats.put("manufacturer_codes", cursor.getInt(0));
        }
        cursor.close();

        // Count by type
        for (char type : new char[]{'P', 'B', 'C', 'U'}) {
            cursor = db.rawQuery(
                "SELECT COUNT(*) FROM " + TABLE_NAME +
                    " WHERE " + COL_TYPE + " = ? AND " + COL_LOCALE + " = ?",
                new String[]{String.valueOf(type), currentLocale}
            );
            if (cursor.moveToFirst()) {
                stats.put(type + "_codes", cursor.getInt(0));
            }
            cursor.close();
        }

        return stats;
    }

    /**
     * Clear the description cache
     */
    public void clearCache() {
        descriptionCache.clear();
    }

    /**
     * Set the current locale for code lookups
     * Clears the cache when locale changes
     *
     * @param locale Locale code (e.g., "en", "es", "de")
     */
    public void setLocale(String locale) {
        if (locale != null && !locale.equals(this.currentLocale)) {
            this.currentLocale = locale;
            clearCache();
        }
    }

    /**
     * Get the current locale
     *
     * @return Current locale code
     */
    public String getLocale() {
        return currentLocale;
    }

    /**
     * Get code type (P/B/C/U) from code string
     *
     * @param code DTC code (case and surrounding spaces do not matter)
     * @return Code type character or '?' if invalid
     */
    public static char getCodeType(String code) {
        String normalizedCode = normalizeCode(code);
        if (!normalizedCode.isEmpty()) {
            return normalizedCode.charAt(0);
        }
        return '?';
    }

    /**
     * Format code for display with type name
     *
     * @param code DTC code
     * @return Formatted string like "P0420 (Powertrain)"
     */
    public static String formatCodeWithType(String code) {
        char type = getCodeType(code);
        String typeName;
        switch (type) {
            case 'P': typeName = "Powertrain"; break;
            case 'B': typeName = "Body"; break;
            case 'C': typeName = "Chassis"; break;
            case 'U': typeName = "Network"; break;
            default: typeName = "Unknown"; break;
        }
        return code + " (" + typeName + ")";
    }

    /**
     * DTC Data Class
     *
     * Represents a single diagnostic trouble code with all its information.
     */
    public static class DTC {
        public final String code;
        public final String description;
        public final String type;
        public final String manufacturer;

        public DTC(String code, String description, String type, String manufacturer) {
            this.code = code;
            this.description = description;
            this.type = type;
            this.manufacturer = manufacturer;
        }

        /**
         * Get human-readable type name
         */
        public String getTypeName() {
            if (type == null || type.isEmpty()) {
                return "Unknown";
            }
            switch (type.charAt(0)) {
                case 'P': return "Powertrain";
                case 'B': return "Body";
                case 'C': return "Chassis";
                case 'U': return "Network";
                default: return "Unknown";
            }
        }

        /**
         * Check if this is a generic OBD-II code
         */
        public boolean isGeneric() {
            return manufacturer == null
                || manufacturer.isEmpty()
                || "GENERIC".equalsIgnoreCase(manufacturer);
        }

        /**
         * Check if this is a manufacturer-specific code
         */
        public boolean isManufacturerSpecific() {
            return !isGeneric();
        }

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder();
            sb.append(code).append(" - ").append(description);
            if (!isGeneric()) {
                sb.append(" [").append(manufacturer.toUpperCase()).append("]");
            }
            return sb.toString();
        }
    }
}
