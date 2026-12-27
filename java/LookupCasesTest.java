package com.dtcdatabase;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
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
 * Runs the shared lookup cases in tests/lookup_cases.json against
 * DTCDatabaseCore. The Python and TypeScript tests read the same file.
 *
 * Run it with java/run-tests.sh. It needs no test framework and no JSON
 * library: the case table is read with SQLite's own JSON functions, through
 * the sqlite-jdbc driver the wrapper already needs.
 *
 * Usage: java com.dtcdatabase.LookupCasesTest [database] [case table]
 */
public final class LookupCasesTest {
    private static final int ALL_ROWS = 100000;

    private final DTCDatabaseCore db;
    private final Connection raw;
    private final String casesJson;
    private final List<String> failures = new ArrayList<>();
    private int checked;

    private LookupCasesTest(DTCDatabaseCore db, Connection raw, String casesJson) {
        this.db = db;
        this.raw = raw;
        this.casesJson = casesJson;
    }

    public static void main(String[] args) throws Exception {
        String dbPath = args.length > 0 ? args[0] : "data/dtc_codes.db";
        String casesPath = args.length > 1 ? args[1] : "tests/lookup_cases.json";
        String casesJson = new String(Files.readAllBytes(Paths.get(casesPath)), StandardCharsets.UTF_8);

        try (DTCDatabaseCore db = new DTCDatabaseCore(dbPath);
             Connection raw = DriverManager.getConnection("jdbc:sqlite:" + dbPath)) {
            LookupCasesTest test = new LookupCasesTest(db, raw, casesJson);
            // Twice, so answers served from the description cache are checked too.
            test.lookupCases();
            test.lookupCases();
            test.manufacturerCodesCases();
            test.batchCases();
            test.definitionsCases();
            test.searchCases();
            test.byTypeCases();
            test.spacesCases();
            test.statisticsCases();
            test.descriptionsAreCached();
            test.cacheIsLimited(dbPath);
            test.cacheClearedDuringLookup();
            test.closedDatabase(dbPath);

            if (!test.failures.isEmpty()) {
                for (String failure : test.failures) {
                    System.err.println("FAIL " + failure);
                }
                System.err.println(test.failures.size() + " of " + test.checked + " checks failed (Java)");
                System.exit(1);
            }
            if (test.checked == 0) {
                System.err.println("FAIL no cases were read from " + casesPath);
                System.exit(1);
            }
            System.out.println("OK " + test.checked + " shared lookup checks passed (Java)");
        }
    }

    private void check(boolean ok, String message) {
        checked++;
        if (!ok) {
            failures.add(message);
        }
    }

    /** One column list per case in the named section of the case table. */
    private List<String[]> section(String name, String... fields) throws SQLException {
        StringBuilder sql = new StringBuilder("SELECT ");
        for (int i = 0; i < fields.length; i++) {
            sql.append(i == 0 ? "" : ", ").append("json_extract(value, '$.").append(fields[i]).append("')");
        }
        sql.append(" FROM json_each(?, '$.").append(name).append("')");

        List<String[]> rows = new ArrayList<>();
        try (PreparedStatement statement = raw.prepareStatement(sql.toString())) {
            statement.setString(1, casesJson);
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    String[] row = new String[fields.length];
                    for (int i = 0; i < fields.length; i++) {
                        row[i] = resultSet.getString(i + 1);
                    }
                    rows.add(row);
                }
            }
        }
        return rows;
    }

    /** The keys and values of a JSON array or object, in order. */
    private List<String[]> entries(String json) throws SQLException {
        List<String[]> entries = new ArrayList<>();
        try (PreparedStatement statement = raw.prepareStatement("SELECT key, value FROM json_each(?)")) {
            statement.setString(1, json);
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    entries.add(new String[]{resultSet.getString(1), resultSet.getString(2)});
                }
            }
        }
        return entries;
    }

    /** One column of the rows a query on the database returns. */
    private List<String> stored(String sql, String... params) throws SQLException {
        List<String> values = new ArrayList<>();
        try (PreparedStatement statement = raw.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                statement.setString(i + 1, params[i]);
            }
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    values.add(resultSet.getString(1));
                }
            }
        }
        return values;
    }

    /** The code as stored: a code is only letters and digits, so everything else can go. */
    private static String plain(String code) {
        return code == null ? "" : code.replaceAll("[^A-Za-z0-9]", "").toUpperCase(Locale.ROOT);
    }

    private String storedDescription(String code, String row) throws SQLException {
        try (PreparedStatement statement = raw.prepareStatement(
            "SELECT description FROM dtc_definitions WHERE code = ? AND manufacturer = ? AND locale = 'en'"
        )) {
            statement.setString(1, plain(code));
            statement.setString(2, row);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? resultSet.getString(1) : null;
            }
        }
    }

    private static String quote(String value) {
        return value == null ? "null" : "\"" + value + "\"";
    }

    private void lookupCases() throws SQLException {
        for (String[] c : section("lookup", "name", "code", "make", "row", "description")) {
            String name = c[0];
            String code = c[1];
            String make = c[2];
            String row = c[3];
            String pinned = c[4];
            String label = name + ": getDTC(" + quote(code) + ", " + quote(make) + ")";

            DTCDatabaseCore.DTC dtc = db.getDTC(code, make);
            String description = db.getDescription(code, make);

            if (row == null) {
                check(dtc == null, label + " should find nothing, got " + dtc);
                check(description == null, label + ": getDescription should be null, got " + quote(description));
                continue;
            }

            String want = storedDescription(code, row);
            if (want == null) {
                check(false, label + ": the case table names row " + row + ", which is not in the database");
                continue;
            }
            if (dtc == null) {
                check(false, label + " should return the " + row + " row, got nothing");
                continue;
            }

            boolean generic = "GENERIC".equals(row);
            check(dtc.code.equals(plain(code)), label + ": code is " + quote(dtc.code));
            check(want.equals(dtc.description), label + " should be " + quote(want) + ", got " + quote(dtc.description));
            check(want.equals(description), label + ": getDescription gave " + quote(description) + ", not " + quote(want));
            check(Objects.equals(dtc.manufacturer, generic ? null : row), label + ": manufacturer is " + quote(dtc.manufacturer));
            check(dtc.isGeneric == generic, label + ": isGeneric is " + dtc.isGeneric);
            if (pinned != null) {
                check(want.equals(pinned), label + ": the database says " + quote(want) + ", the case table " + quote(pinned));
            }
        }
    }

    private void batchCases() throws SQLException {
        for (String[] c : section("batch", "name", "codes", "rows", "make")) {
            List<String> codes = c[1] == null ? null : new ArrayList<>();
            for (String[] entry : entries(c[1])) {
                codes.add(entry[1]);
            }
            String make = c[3];
            String label = c[0] + ": getDescriptions(" + codes + ", " + quote(make) + ")";

            Map<String, String> want = new LinkedHashMap<>();
            for (String[] entry : entries(c[2])) {
                String stored = storedDescription(entry[0], entry[1]);
                check(stored != null, label + ": the case table names row " + entry[1] + " for " + entry[0]
                    + ", which is not in the database");
                want.put(entry[0], stored);
            }

            Map<String, String> got = make == null ? db.getDescriptions(codes) : db.getDescriptions(codes, make);
            check(want.equals(got), label + " should be " + want + ", got " + got);
        }
    }

    private void definitionsCases() throws SQLException {
        for (String[] c : section("definitions", "name", "code", "includes")) {
            String code = c[1];
            String label = c[0] + ": getDefinitions(" + quote(code) + ")";

            List<String> want = new ArrayList<>();
            try (PreparedStatement statement = raw.prepareStatement(
                "SELECT manufacturer, description FROM dtc_definitions WHERE code = ? AND locale = 'en' " +
                    "ORDER BY (manufacturer = 'GENERIC') DESC, manufacturer"
            )) {
                statement.setString(1, plain(code));
                try (ResultSet resultSet = statement.executeQuery()) {
                    while (resultSet.next()) {
                        want.add(resultSet.getString(1) + " | " + resultSet.getString(2));
                    }
                }
            }

            List<String> got = new ArrayList<>();
            List<String> makes = new ArrayList<>();
            boolean flagsMatch = true;
            for (DTCDatabaseCore.DTC dtc : db.getDefinitions(code)) {
                String make = dtc.manufacturer == null ? "GENERIC" : dtc.manufacturer;
                makes.add(make);
                got.add(make + " | " + dtc.description);
                flagsMatch = flagsMatch && dtc.isGeneric == (dtc.manufacturer == null);
            }

            check(got.equals(want), label + " should be the " + want.size() + " rows in the database, got " + got);
            check(flagsMatch, label + ": isGeneric does not match the manufacturer");

            List<String[]> includes = entries(c[2]);
            if (includes.isEmpty()) {
                check(got.isEmpty(), label + " should be empty, got " + got);
            }
            for (String[] entry : includes) {
                check(makes.contains(entry[1]), label + " should include " + entry[1] + ", got " + makes);
            }
        }
    }

    /** The map a wrapper keeps its descriptions in. */
    @SuppressWarnings("unchecked")
    private static Map<List<String>, String> cacheOf(DTCDatabaseCore wrapper) throws ReflectiveOperationException {
        Field cache = DTCDatabaseCore.class.getDeclaredField("descriptionCache");
        cache.setAccessible(true);
        return (Map<List<String>, String>) cache.get(wrapper);
    }

    /**
     * A description asked before comes from the cache, until clearCache(). The
     * test writes a mark over the cached text: an answer from the cache has it.
     */
    private void descriptionsAreCached() throws ReflectiveOperationException, SQLException {
        Map<List<String>, String> cache = cacheOf(db);
        String want = storedDescription("P0420", "GENERIC");
        db.clearCache();
        check(cache.isEmpty(), "clearCache() should leave no entry, left " + cache.size());

        check(want != null && want.equals(db.getDescription("P0420")), "P0420 with an empty cache should be " + quote(want));
        check(cache.size() == 1, "one lookup should leave one entry in the cache, left " + cache.size());
        cache.replaceAll((key, text) -> "from the cache");
        check("from the cache".equals(db.getDescription(" p0420 ")), "the second lookup of P0420 should come from the cache");

        db.clearCache();
        check(want != null && want.equals(db.getDescription("P0420")),
            "after clearCache(), P0420 should come from the database again");

        // Collections.synchronizedMap: several threads may look codes up at once.
        check(cache.getClass() == Collections.synchronizedMap(new HashMap<List<String>, String>()).getClass(),
            "the cache should be a synchronized map, is " + cache.getClass().getName());
    }

    /** The cache holds cacheSize entries: the one used longest ago makes room for a new one. */
    private void cacheIsLimited(String dbPath) throws ReflectiveOperationException {
        try (DTCDatabaseCore small = new DTCDatabaseCore(dbPath, "en", 3)) {
            for (String code : new String[]{"P0420", "P0300", "P0171", "P0420", "C0035"}) {
                check(small.getDescription(code) != null, code + " should have a description");
            }
            List<String> codes = new ArrayList<>();
            for (List<String> key : cacheOf(small).keySet()) {
                codes.add(key.get(0));
            }
            Collections.sort(codes);
            check(codes.equals(Arrays.asList("C0035", "P0171", "P0420")),
                "a cache of three should hold C0035, P0171 and P0420 (P0300 was used longest ago), holds " + codes);
        }
    }

    /**
     * Another thread may call clearCache() at any moment of a lookup. The map
     * put in place of the cache here does the worst of it every time: it is
     * emptied right after each question it answers. A known code must still
     * get its description, never null.
     */
    private void cacheClearedDuringLookup() throws ReflectiveOperationException, SQLException {
        Map<List<String>, String> clearedAfterEachCall = new HashMap<List<String>, String>() {
            @Override
            public boolean containsKey(Object key) {
                boolean found = super.containsKey(key);
                clear();
                return found;
            }

            @Override
            public String get(Object key) {
                String value = super.get(key);
                clear();
                return value;
            }
        };
        Field cache = DTCDatabaseCore.class.getDeclaredField("descriptionCache");
        cache.setAccessible(true);
        Object before = cache.get(db);
        cache.set(db, clearedAfterEachCall);
        try {
            String want = storedDescription("P0420", "GENERIC");
            for (int i = 1; i <= 4; i++) {
                String got = db.getDescription("P0420");
                check(want != null && want.equals(got), "cache cleared during a lookup: getDescription(\"P0420\"), call "
                    + i + ", should be " + quote(want) + ", got " + quote(got));
            }
        } finally {
            cache.set(db, before);
        }
    }

    /** After close() every lookup throws the same error, also one that needs no query. */
    private void closedDatabase(String dbPath) {
        DTCDatabaseCore closed = new DTCDatabaseCore(dbPath);
        check(closed.getDescription("P0420") != null, "P0420 should have a description"); // now in the cache
        closed.close();
        closed.close(); // twice does no harm

        Map<String, Runnable> lookups = new LinkedHashMap<>();
        lookups.put("getDescription, cached code", () -> closed.getDescription("P0420"));
        lookups.put("getDescription, other code", () -> closed.getDescription("P0300"));
        lookups.put("getDescription, no code", () -> closed.getDescription(null));
        lookups.put("getDTC", () -> closed.getDTC("P0420"));
        lookups.put("getDTC, no code", () -> closed.getDTC(null));
        lookups.put("getDefinitions", () -> closed.getDefinitions("P0420"));
        lookups.put("getDefinitions, no code", () -> closed.getDefinitions(""));
        lookups.put("getDescriptions, cached code", () -> closed.getDescriptions(Collections.singletonList("P0420")));
        lookups.put("getDescriptions, no codes", () -> closed.getDescriptions(Collections.emptyList()));
        lookups.put("search", () -> closed.search("oxygen"));
        lookups.put("search, blank keyword", () -> closed.search(" "));
        lookups.put("search, limit of 0", () -> closed.search("oxygen", 0));
        lookups.put("getByType", () -> closed.getByType('P'));
        lookups.put("getByType, limit of 0", () -> closed.getByType('P', 0));
        lookups.put("getManufacturerCodes", () -> closed.getManufacturerCodes("FORD"));
        lookups.put("getManufacturerCodes, blank make", () -> closed.getManufacturerCodes(" "));
        lookups.put("getManufacturerCodes, limit of 0", () -> closed.getManufacturerCodes("FORD", 0));
        lookups.put("getStatistics", () -> closed.getStatistics());
        for (Map.Entry<String, Runnable> lookup : lookups.entrySet()) {
            RuntimeException thrown = null;
            try {
                lookup.getValue().run();
            } catch (RuntimeException error) {
                thrown = error;
            }
            check(thrown instanceof IllegalStateException && "database is closed".equals(thrown.getMessage()),
                "after close(), " + lookup.getKey() + " should throw \"database is closed\", got " + thrown);
        }
    }

    /**
     * The rows a list call gave must be the stored rows that match, in list
     * order, cut at the limit. Without a where clause there must be none.
     */
    private void checkList(String label, List<DTCDatabaseCore.DTC> list, String where, int limit, String... params)
            throws SQLException {
        List<String> got = new ArrayList<>();
        boolean flagsMatch = true;
        for (DTCDatabaseCore.DTC dtc : list) {
            got.add(dtc.code + " | " + (dtc.manufacturer == null ? "GENERIC" : dtc.manufacturer) + " | " + dtc.type + " | " + dtc.description);
            flagsMatch = flagsMatch && dtc.isGeneric == (dtc.manufacturer == null);
        }
        if (where == null) {
            check(got.isEmpty(), label + " should be empty, got " + got.size() + " rows");
            return;
        }

        List<String> want = stored(
            "SELECT code || ' | ' || manufacturer || ' | ' || type || ' | ' || description FROM dtc_definitions " +
                "WHERE " + where + " AND locale = 'en' " +
                "ORDER BY (manufacturer = 'GENERIC') DESC, code, manufacturer LIMIT " + limit,
            params);
        check(!want.isEmpty(), label + ": the case table expects rows, the database has none");
        check(got.equals(want), label + " should be " + want.size() + " rows from "
            + (want.isEmpty() ? null : want.get(0)) + ", got " + got.size() + " from "
            + (got.isEmpty() ? null : got.get(0)));
        check(flagsMatch, label + ": isGeneric does not match the manufacturer");
    }

    private void searchCases() throws SQLException {
        for (String[] c : section("search", "name", "keyword", "limit", "find")) {
            String keyword = c[1];
            String find = c[3];
            String label = c[0] + ": search(" + quote(keyword) + ", limit " + c[2] + ")";
            List<DTCDatabaseCore.DTC> got = c[2] == null
                ? db.search(keyword) : db.search(keyword, Integer.parseInt(c[2]));
            String where = find == null ? null
                : "(instr(lower(code), lower(?)) > 0 OR instr(lower(description), lower(?)) > 0)";
            checkList(label, got, where, c[2] == null ? 50 : Integer.parseInt(c[2]), find, find);
        }
    }

    private void byTypeCases() throws SQLException {
        for (String[] c : section("by_type", "name", "type", "limit", "row")) {
            char type = c[1].charAt(0);
            String label = c[0] + ": getByType('" + type + "', limit " + c[2] + ")";
            List<DTCDatabaseCore.DTC> got = c[2] == null
                ? db.getByType(type) : db.getByType(type, Integer.parseInt(c[2]));
            checkList(label, got, c[3] == null ? null : "type = ?",
                c[2] == null ? 100 : Integer.parseInt(c[2]), c[3]);
        }
    }

    private void spacesCases() throws SQLException {
        for (String[] c : section("spaces", "name", "from", "to", "space")) {
            boolean space = "1".equals(c[3]);
            for (int point = Integer.parseInt(c[1]); point <= Integer.parseInt(c[2]); point++) {
                String s = String.valueOf((char) point);
                String label = c[0] + ": " + String.format("U+%04X", point) + " around ";
                String code = s + "P0420" + s;
                String make = s + "Ford" + s;

                check(same(db.getDTC(code), space ? db.getDTC("P0420") : null), label + "a code: getDTC");
                check(Objects.equals(db.getDescription(code), space ? db.getDescription("P0420") : null),
                    label + "a code: getDescription");
                check(same(db.getDefinitions(code), space ? db.getDefinitions("P0420") : null),
                    label + "a code: getDefinitions");
                check(db.getDescriptions(Collections.singletonList(code)).keySet()
                        .equals(space ? Collections.singleton("P0420") : Collections.emptySet()),
                    label + "a code: getDescriptions");
                check(same(db.search(code), space ? db.search("P0420") : null), label + "a keyword: search");
                check(same(db.getDTC("P1690", make), space ? db.getDTC("P1690", "FORD") : null),
                    label + "a make: getDTC");
                check(same(db.getManufacturerCodes(make, 3), space ? db.getManufacturerCodes("FORD", 3) : null),
                    label + "a make: getManufacturerCodes");

                if (space) {
                    check(db.search(s).isEmpty(), label + "nothing: a blank keyword should find nothing");
                    check(db.getDTC(s) == null, label + "nothing: a blank code should find nothing");
                    check(same(db.getDTC("P0420", s), db.getDTC("P0420")),
                        label + "nothing: a blank make counts as no make");
                }
            }
        }
    }

    private static boolean same(DTCDatabaseCore.DTC got, DTCDatabaseCore.DTC want) {
        return Objects.equals(String.valueOf(got), String.valueOf(want));
    }

    /** The same rows in the same order; null stands for no rows. */
    private static boolean same(List<DTCDatabaseCore.DTC> got, List<DTCDatabaseCore.DTC> want) {
        return want == null ? got.isEmpty() : !want.isEmpty() && got.toString().equals(want.toString());
    }

    private void statisticsCases() throws SQLException {
        Map<String, Integer> want = new HashMap<>();
        for (String[] c : section("statistics", "name", "count", "where", "java")) {
            int count = Integer.parseInt(stored(
                "SELECT COUNT(" + c[1] + ") FROM dtc_definitions WHERE " + c[2] + " AND locale = 'en'").get(0));
            check(count > 0, c[0] + ": the database has none");
            for (String[] entry : entries(c[3])) {
                want.put(entry[1], count);
            }
        }
        check(!want.isEmpty(), "the case table has no statistics for this wrapper");
        Map<String, Integer> got = db.getStatistics();
        check(want.equals(got), "getStatistics() should be " + want + ", got " + got);
    }

    private void manufacturerCodesCases() throws SQLException {
        for (String[] c : section("manufacturer_codes", "make", "row", "limit")) {
            String make = c[0];
            String row = c[1];
            int limit = c[2] == null ? ALL_ROWS : Integer.parseInt(c[2]);
            String label = "getManufacturerCodes(" + quote(make) + ", " + limit + ")";

            List<String> got = new ArrayList<>();
            boolean sameMake = true;
            for (DTCDatabaseCore.DTC dtc : db.getManufacturerCodes(make, limit)) {
                got.add(dtc.code);
                sameMake = sameMake && Objects.equals(dtc.manufacturer, "GENERIC".equals(row) ? null : row)
                    && dtc.isGeneric == "GENERIC".equals(row);
            }

            if (row == null) {
                check(got.isEmpty(), label + " should be empty, got " + got.size() + " rows");
                continue;
            }

            List<String> want = new ArrayList<>();
            try (PreparedStatement statement = raw.prepareStatement(
                "SELECT code FROM dtc_definitions WHERE manufacturer = ? AND locale = 'en' ORDER BY code LIMIT " + limit
            )) {
                statement.setString(1, row);
                try (ResultSet resultSet = statement.executeQuery()) {
                    while (resultSet.next()) {
                        want.add(resultSet.getString(1));
                    }
                }
            }

            check(!want.isEmpty(), label + ": the case table names make key " + row + ", which has no rows");
            check(got.equals(want), label + " should list the " + want.size() + " " + row + " codes, got " + got.size());
            check(sameMake, label + ": rows of another make, or with the wrong isGeneric, came back");
        }
    }
}
