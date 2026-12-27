package com.dtcdatabase;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Platform-independent DTC database access for JVM applications.
 *
 * This class reads from the repository schema in data/dtc_codes.db:
 * - code
 * - manufacturer
 * - description
 * - type
 * - locale
 * - is_generic
 * - source_file
 *
 * After {@link #close()} every lookup throws an IllegalStateException
 * ("database is closed"), whatever is asked.
 */
public class DTCDatabaseCore implements AutoCloseable {
    private static final String DEFAULT_DB_PATH = "data/dtc_codes.db";
    private static final String DEFAULT_LOCALE = "en";
    private static final int DEFAULT_CACHE_SIZE = 100;

    /**
     * Make names an app may pass (a VIN decoder returns "CHEVROLET" and
     * "MERCEDES-BENZ") that differ from the key the database stores.
     * The Python and TypeScript wrappers carry the same table;
     * tests/lookup_cases.json checks that all three resolve the same names.
     */
    private static final Map<String, String> MANUFACTURER_ALIASES = new HashMap<>();

    static {
        MANUFACTURER_ALIASES.put("CHEVROLET", "CHEVY");
        MANUFACTURER_ALIASES.put("MERCEDES-BENZ", "MERCEDES");
        MANUFACTURER_ALIASES.put("MERCEDES BENZ", "MERCEDES");
        MANUFACTURER_ALIASES.put("VW", "VOLKSWAGEN");
    }

    private final Connection connection;
    private final String locale;
    private final int cacheSize;
    private final Map<List<String>, String> descriptionCache;
    private volatile boolean closed;

    public DTCDatabaseCore() {
        this(DEFAULT_DB_PATH, DEFAULT_LOCALE, DEFAULT_CACHE_SIZE);
    }

    public DTCDatabaseCore(String dbPath) {
        this(dbPath, DEFAULT_LOCALE, DEFAULT_CACHE_SIZE);
    }

    public DTCDatabaseCore(String dbPath, String locale) {
        this(dbPath, locale, DEFAULT_CACHE_SIZE);
    }

    public DTCDatabaseCore(String dbPath, String locale, int cacheSize) {
        if (dbPath == null || dbPath.trim().isEmpty()) {
            throw new IllegalArgumentException("dbPath must not be empty");
        }
        if (locale == null || locale.trim().isEmpty()) {
            throw new IllegalArgumentException("locale must not be empty");
        }
        if (cacheSize <= 0) {
            throw new IllegalArgumentException("cacheSize must be > 0");
        }

        Path dbFile = Paths.get(dbPath);
        if (!Files.exists(dbFile)) {
            throw new IllegalArgumentException("Database not found at: " + dbPath);
        }

        this.locale = locale;
        this.cacheSize = cacheSize;
        this.connection = openConnection(dbPath);

        this.descriptionCache = Collections.synchronizedMap(
            new LinkedHashMap<List<String>, String>(cacheSize, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<List<String>, String> eldest) {
                    return size() > DTCDatabaseCore.this.cacheSize;
                }
            }
        );
    }

    private Connection openConnection(String dbPath) {
        try {
            return DriverManager.getConnection("jdbc:sqlite:" + dbPath);
        } catch (SQLException error) {
            throw new RuntimeException("Failed to open database at " + dbPath, error);
        }
    }

    /**
     * First thing in every lookup: a cached code, a blank keyword or a limit
     * of 0 needs no query, and would be answered on a closed database.
     */
    private void checkOpen() {
        if (closed) {
            throw new IllegalStateException("database is closed");
        }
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

    private static String normalizeCode(String code) {
        return code == null ? "" : strip(code).toUpperCase(Locale.ROOT);
    }

    private static String normalizeManufacturer(String manufacturer) {
        if (manufacturer == null) {
            return null;
        }
        String cleaned = strip(manufacturer).toUpperCase(Locale.ROOT);
        if (cleaned.isEmpty()) {
            return null;
        }
        return MANUFACTURER_ALIASES.getOrDefault(cleaned, cleaned);
    }

    private static String typeName(String type) {
        if (type == null || type.isEmpty()) {
            return "Unknown";
        }
        switch (type.charAt(0)) {
            case 'P':
                return "Powertrain";
            case 'B':
                return "Body";
            case 'C':
                return "Chassis";
            case 'U':
                return "Network";
            default:
                return "Unknown";
        }
    }

    private DTC mapDTC(ResultSet resultSet) throws SQLException {
        String manufacturerRaw = resultSet.getString("manufacturer");
        boolean isGeneric = resultSet.getInt("is_generic") == 1 || "GENERIC".equals(manufacturerRaw);
        String manufacturer = "GENERIC".equals(manufacturerRaw) ? null : manufacturerRaw;

        return new DTC(
            resultSet.getString("code"),
            resultSet.getString("description"),
            resultSet.getString("type"),
            manufacturer,
            isGeneric,
            resultSet.getString("locale")
        );
    }

    private DTC runSingleLookup(String sql, List<String> params) {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.size(); i++) {
                statement.setString(i + 1, params.get(i));
            }
            try (ResultSet resultSet = statement.executeQuery()) {
                if (resultSet.next()) {
                    return mapDTC(resultSet);
                }
                return null;
            }
        } catch (SQLException error) {
            throw new RuntimeException("Failed DTC lookup query", error);
        }
    }

    /**
     * Look up the standard (generic) definition of a code.
     *
     * A code that means different things on different makes (P1690 has one
     * meaning for Ford and another for GM) has no standard definition and
     * gives null: pass the manufacturer, or list every meaning with
     * {@link #getDefinitions(String)}.
     */
    public DTC getDTC(String code) {
        return getDTC(code, null);
    }

    /**
     * Look up a code with manufacturer context, then fall back to GENERIC.
     * With a null or blank manufacturer only the GENERIC row is looked up.
     * Case does not matter in the manufacturer name, and the usual make names
     * are accepted ("CHEVROLET", "MERCEDES-BENZ", "VW").
     */
    public DTC getDTC(String code, String manufacturer) {
        checkOpen();
        String normalizedCode = normalizeCode(code);
        if (normalizedCode.isEmpty()) {
            return null;
        }

        String normalizedManufacturer = normalizeManufacturer(manufacturer);
        if (normalizedManufacturer != null) {
            DTC byManufacturer = runSingleLookup(
                "SELECT code, description, type, manufacturer, is_generic, locale " +
                    "FROM dtc_definitions " +
                    "WHERE code = ? AND manufacturer = ? AND locale = ? " +
                    "LIMIT 1",
                java.util.Arrays.asList(normalizedCode, normalizedManufacturer, locale)
            );
            if (byManufacturer != null) {
                return byManufacturer;
            }
        }

        return runSingleLookup(
            "SELECT code, description, type, manufacturer, is_generic, locale " +
                "FROM dtc_definitions " +
                "WHERE code = ? AND manufacturer = 'GENERIC' AND locale = ? " +
                "LIMIT 1",
            java.util.Arrays.asList(normalizedCode, locale)
        );
    }

    /**
     * Every definition of a code: the standard (generic) one first if there
     * is one, then each manufacturer's, in manufacturer order. Empty if the
     * code is not in the database.
     *
     * Use this to show what a manufacturer-specific code means on each make
     * when the vehicle's make is not known.
     */
    public List<DTC> getDefinitions(String code) {
        checkOpen();
        String normalizedCode = normalizeCode(code);
        if (normalizedCode.isEmpty()) {
            return Collections.emptyList();
        }

        List<DTC> results = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
            "SELECT code, description, type, manufacturer, is_generic, locale " +
                "FROM dtc_definitions " +
                "WHERE code = ? AND locale = ? " +
                "ORDER BY (manufacturer = 'GENERIC') DESC, manufacturer ASC"
        )) {
            statement.setString(1, normalizedCode);
            statement.setString(2, locale);

            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    results.add(mapDTC(resultSet));
                }
            }
        } catch (SQLException error) {
            throw new RuntimeException("Failed definitions query", error);
        }

        return results;
    }

    public String getDescription(String code) {
        return getDescription(code, null);
    }

    public String getDescription(String code, String manufacturer) {
        checkOpen();
        String normalizedCode = normalizeCode(code);
        if (normalizedCode.isEmpty()) {
            return null;
        }

        String normalizedManufacturer = normalizeManufacturer(manufacturer);
        // Not one joined text: a code or a make may hold any separator.
        List<String> cacheKey = Arrays.asList(
            normalizedCode, normalizedManufacturer == null ? "GENERIC" : normalizedManufacturer, locale);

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

        descriptionCache.put(cacheKey, dtc.description);
        return dtc.description;
    }

    public Map<String, String> getDescriptions(List<String> codes) {
        return getDescriptions(codes, null);
    }

    /**
     * Look up several codes with the same manufacturer context as
     * {@link #getDTC(String, String)}. Keys are the codes in upper case;
     * codes with no definition are left out.
     */
    public Map<String, String> getDescriptions(List<String> codes, String manufacturer) {
        checkOpen();
        Map<String, String> results = new LinkedHashMap<>();
        if (codes == null) {
            return results;
        }

        for (String code : codes) {
            String normalizedCode = normalizeCode(code);
            String description = getDescription(normalizedCode, manufacturer);
            if (description != null) {
                results.put(normalizedCode, description);
            }
        }
        return results;
    }

    public List<DTC> search(String keyword) {
        return search(keyword, 50);
    }

    public List<DTC> search(String keyword, int limit) {
        checkOpen();
        String cleaned = keyword == null ? "" : strip(keyword);
        if (cleaned.isEmpty() || limit <= 0) {
            return Collections.emptyList();
        }

        List<DTC> results = new ArrayList<>();
        // % and _ are wildcards in LIKE; the caller means the characters.
        String escaped = cleaned.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        String searchTerm = "%" + escaped + "%";

        try (PreparedStatement statement = connection.prepareStatement(
            "SELECT code, description, type, manufacturer, is_generic, locale " +
                "FROM dtc_definitions " +
                "WHERE (code LIKE ? ESCAPE '\\' OR description LIKE ? ESCAPE '\\') AND locale = ? " +
                "ORDER BY is_generic DESC, code ASC, manufacturer ASC " +
                "LIMIT ?"
        )) {
            statement.setString(1, searchTerm);
            statement.setString(2, searchTerm);
            statement.setString(3, locale);
            statement.setInt(4, limit);

            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    results.add(mapDTC(resultSet));
                }
            }
        } catch (SQLException error) {
            throw new RuntimeException("Failed search query", error);
        }

        return results;
    }

    public List<DTC> getByType(char type) {
        return getByType(type, 100);
    }

    public List<DTC> getByType(char type, int limit) {
        checkOpen();
        if (limit <= 0) {
            return Collections.emptyList();
        }

        List<DTC> results = new ArrayList<>();
        String normalizedType = String.valueOf(Character.toUpperCase(type));

        try (PreparedStatement statement = connection.prepareStatement(
            "SELECT code, description, type, manufacturer, is_generic, locale " +
                "FROM dtc_definitions " +
                "WHERE type = ? AND locale = ? " +
                "ORDER BY is_generic DESC, code ASC, manufacturer ASC " +
                "LIMIT ?"
        )) {
            statement.setString(1, normalizedType);
            statement.setString(2, locale);
            statement.setInt(3, limit);

            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    results.add(mapDTC(resultSet));
                }
            }
        } catch (SQLException error) {
            throw new RuntimeException("Failed type query", error);
        }

        return results;
    }

    public List<DTC> getManufacturerCodes(String manufacturer) {
        return getManufacturerCodes(manufacturer, 200);
    }

    public List<DTC> getManufacturerCodes(String manufacturer, int limit) {
        checkOpen();
        if (limit <= 0) {
            return Collections.emptyList();
        }

        String normalizedManufacturer = normalizeManufacturer(manufacturer);
        if (normalizedManufacturer == null) {
            return Collections.emptyList();
        }

        List<DTC> results = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
            "SELECT code, description, type, manufacturer, is_generic, locale " +
                "FROM dtc_definitions " +
                "WHERE manufacturer = ? AND locale = ? " +
                "ORDER BY code ASC " +
                "LIMIT ?"
        )) {
            statement.setString(1, normalizedManufacturer);
            statement.setString(2, locale);
            statement.setInt(3, limit);

            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    results.add(mapDTC(resultSet));
                }
            }
        } catch (SQLException error) {
            throw new RuntimeException("Failed manufacturer query", error);
        }

        return results;
    }

    public Map<String, Integer> getStatistics() {
        checkOpen();
        Map<String, Integer> stats = new LinkedHashMap<>();

        try {
            int total = queryInt("SELECT COUNT(*) FROM dtc_definitions WHERE locale = ?", locale);
            int generic = queryInt(
                "SELECT COUNT(*) FROM dtc_definitions WHERE is_generic = 1 AND locale = ?",
                locale
            );

            stats.put("total", total);
            stats.put("unique_codes", queryInt(
                "SELECT COUNT(DISTINCT code) FROM dtc_definitions WHERE locale = ?",
                locale
            ));
            stats.put("generic", generic);
            stats.put("generic_codes", generic);
            stats.put("manufacturer_specific", total - generic);
            stats.put("manufacturer_codes", total - generic);
            stats.put("manufacturers", queryInt(
                "SELECT COUNT(DISTINCT manufacturer) " +
                    "FROM dtc_definitions " +
                    "WHERE manufacturer != 'GENERIC' AND locale = ?",
                locale
            ));

            for (String type : new String[]{"P", "B", "C", "U"}) {
                stats.put("type_" + type, queryInt(
                    "SELECT COUNT(*) FROM dtc_definitions WHERE type = ? AND locale = ?",
                    type,
                    locale
                ));
            }
        } catch (SQLException error) {
            throw new RuntimeException("Failed statistics query", error);
        }

        return stats;
    }

    private int queryInt(String sql, String... params) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                statement.setString(i + 1, params[i]);
            }
            try (ResultSet resultSet = statement.executeQuery()) {
                if (resultSet.next()) {
                    return resultSet.getInt(1);
                }
                return 0;
            }
        }
    }

    public void clearCache() {
        descriptionCache.clear();
    }

    /** Close the database connection. Closing twice does no harm. */
    @Override
    public void close() {
        closed = true;
        try {
            if (!connection.isClosed()) {
                connection.close();
            }
        } catch (SQLException error) {
            throw new RuntimeException("Failed closing database connection", error);
        }
    }

    public static class DTC {
        public final String code;
        public final String description;
        public final String type;
        public final String manufacturer;
        public final boolean isGeneric;
        public final String locale;

        public DTC(
            String code,
            String description,
            String type,
            String manufacturer,
            boolean isGeneric,
            String locale
        ) {
            this.code = Objects.requireNonNull(code, "code");
            this.description = Objects.requireNonNull(description, "description");
            this.type = Objects.requireNonNull(type, "type");
            this.manufacturer = manufacturer;
            this.isGeneric = isGeneric;
            this.locale = locale;
        }

        public String getTypeName() {
            return typeName(type);
        }

        public boolean isManufacturerSpecific() {
            return !isGeneric;
        }

        @Override
        public String toString() {
            StringBuilder builder = new StringBuilder();
            builder.append(code).append(" - ").append(description);
            if (manufacturer != null) {
                builder.append(" [").append(manufacturer).append("]");
            }
            return builder.toString();
        }
    }
}
