package com.dtcdatabase;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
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
 * Runs the shared lookup cases in tests/lookup_cases.json against the Android
 * wrapper, DTCDatabase, on the JVM. The Python, Java and TypeScript tests read
 * the same file, so all four wrappers give the same answer for the same input.
 *
 * Run it with java/run-tests.sh. The Android classes the wrapper uses are the
 * stand-ins in ../stubs (see ../README.md); the database is the one in the
 * module's assets, copied into a temporary folder by DatabaseInstaller as it
 * is on a first start.
 *
 * Unlike the Java wrapper's DTC, the Android DTC carries the stored key in
 * manufacturer ("GENERIC" for a standard definition) and has isGeneric() as a
 * method.
 *
 * Usage: java com.dtcdatabase.AndroidLookupCasesTest [assets folder] [case table]
 */
public final class AndroidLookupCasesTest {
    private static final String DATABASE_NAME = "dtc_codes.db";
    private static final int ALL_ROWS = 100000;

    private final DTCDatabase db;
    private final Connection raw;
    private final String casesJson;
    private final List<String> failures = new ArrayList<>();
    private int checked;

    private AndroidLookupCasesTest(DTCDatabase db, Connection raw, String casesJson) {
        this.db = db;
        this.raw = raw;
        this.casesJson = casesJson;
    }

    public static void main(String[] args) throws Exception {
        File assets = new File(args.length > 0 ? args[0] : "android/dtc-database-android/src/main/assets");
        String casesPath = args.length > 1 ? args[1] : "tests/lookup_cases.json";
        String casesJson = new String(Files.readAllBytes(Paths.get(casesPath)), StandardCharsets.UTF_8);

        File bundled = new File(assets, DATABASE_NAME);
        if (!bundled.isFile()) {
            System.err.println("FAIL no database at " + bundled);
            System.exit(1);
        }
        File dataDir = Files.createTempDirectory("dtc-android-jvm").toFile();
        FakeContext context = new FakeContext(assets, dataDir);

        int status;
        DTCDatabase db = DTCDatabase.getInstance(context);
        try (Connection raw = DriverManager.getConnection("jdbc:sqlite:" + bundled.getPath())) {
            AndroidLookupCasesTest test = new AndroidLookupCasesTest(db, raw, casesJson);
            test.check(context.getDatabasePath(DATABASE_NAME).length() == bundled.length(),
                "the database copied from assets should be " + bundled.length() + " bytes, is "
                    + context.getDatabasePath(DATABASE_NAME).length());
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
            test.cacheIsLimited();
            test.cacheClearedDuringLookup();
            test.openAgainAfterClose();
            test.turkishDefaultLocale();
            test.codeTypeHelpers();
            status = test.report(casesPath);
        } finally {
            db.close();
            deleteTree(dataDir);
        }
        System.exit(status);
    }

    private int report(String casesPath) {
        if (!failures.isEmpty()) {
            for (String failure : failures) {
                System.err.println("FAIL " + failure);
            }
            System.err.println(failures.size() + " of " + checked + " checks failed (Android wrapper on the JVM)");
            return 1;
        }
        if (checked < 10) {
            System.err.println("FAIL no cases were read from " + casesPath);
            return 1;
        }
        System.out.println("OK " + checked + " shared lookup checks passed (Android wrapper on the JVM)");
        return 0;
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

    /** One column of the rows a query on the bundled database returns. */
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
        List<String> found = stored(
            "SELECT description FROM dtc_definitions WHERE code = ? AND manufacturer = ? AND locale = 'en'",
            plain(code), row);
        return found.isEmpty() ? null : found.get(0);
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

            DTCDatabase.DTC dtc = db.getDTC(code, make);
            String description = db.getDescription(code, make);
            if (make == null) {
                // The one-argument forms must agree with a null manufacturer.
                DTCDatabase.DTC alone = db.getDTC(code);
                check((alone == null) == (dtc == null)
                        && (alone == null || alone.description.equals(dtc.description)),
                    name + ": getDTC(" + quote(code) + ") gave " + alone + ", with a null make " + dtc);
                check(Objects.equals(db.getDescription(code), description),
                    name + ": getDescription(" + quote(code) + ") differs from the null-make answer");
            }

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
            check(row.equals(dtc.manufacturer), label + ": manufacturer is " + quote(dtc.manufacturer));
            check(dtc.isGeneric() == generic, label + ": isGeneric() is " + dtc.isGeneric());
            check(dtc.isManufacturerSpecific() != generic,
                label + ": isManufacturerSpecific() is " + dtc.isManufacturerSpecific());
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
        check(db.getDescriptions(null).isEmpty(), "getDescriptions(null) should be empty");
        check(new ArrayList<>(db.getDescriptions(Arrays.asList("P0300", null), "FORD").keySet())
                .equals(Arrays.asList("P0300")),
            "getDescriptions with a null entry should skip it and keep P0300");
    }

    private void definitionsCases() throws SQLException {
        for (String[] c : section("definitions", "name", "code", "includes")) {
            String code = c[1];
            String label = c[0] + ": getDefinitions(" + quote(code) + ")";

            List<String> want = stored(
                "SELECT manufacturer || ' | ' || description FROM dtc_definitions WHERE code = ? AND locale = 'en' " +
                    "ORDER BY (manufacturer = 'GENERIC') DESC, manufacturer",
                plain(code));

            List<String> got = new ArrayList<>();
            List<String> makes = new ArrayList<>();
            boolean flagsMatch = true;
            for (DTCDatabase.DTC dtc : db.getDefinitions(code)) {
                makes.add(dtc.manufacturer);
                got.add(dtc.manufacturer + " | " + dtc.description);
                flagsMatch = flagsMatch && dtc.isGeneric() == "GENERIC".equals(dtc.manufacturer);
            }

            check(got.equals(want), label + " should be the " + want.size() + " rows in the database, got " + got);
            check(flagsMatch, label + ": isGeneric() does not match the manufacturer");

            List<String[]> includes = entries(c[2]);
            if (includes.isEmpty()) {
                check(got.isEmpty(), label + " should be empty, got " + got);
            }
            for (String[] entry : includes) {
                check(makes.contains(entry[1]), label + " should include " + entry[1] + ", got " + makes);
            }
        }
        check(db.getDefinitions(null).isEmpty(), "getDefinitions(null) should be empty");
    }

    /** The map a wrapper keeps its descriptions in. */
    @SuppressWarnings("unchecked")
    private static Map<List<String>, String> cacheOf(DTCDatabase wrapper) throws ReflectiveOperationException {
        Field cache = DTCDatabase.class.getDeclaredField("descriptionCache");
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

    /** The cache takes 100 entries and no more. */
    private void cacheIsLimited() throws ReflectiveOperationException, SQLException {
        db.clearCache();
        for (String code : stored("SELECT code FROM dtc_definitions WHERE manufacturer = 'GENERIC' ORDER BY code LIMIT 120")) {
            check(db.getDescription(code) != null, code + " should have a description");
        }
        check(cacheOf(db).size() == 100, "after 120 codes the cache should hold 100, holds " + cacheOf(db).size());
        db.clearCache();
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
        Field cache = DTCDatabase.class.getDeclaredField("descriptionCache");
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

    /**
     * Unlike the other three wrappers, a closed Android database is opened
     * again by the next lookup, as SQLiteOpenHelper does. The one instance of
     * the app must stay usable.
     */
    private void openAgainAfterClose() throws SQLException {
        String[] codes = {"P0420", "P0300"};
        db.clearCache();
        db.getDescription(codes[0]); // in the cache; the other is not
        db.close();
        for (String code : codes) {
            String want = storedDescription(code, "GENERIC");
            String got = db.getDescription(code);
            check(want != null && want.equals(got),
                "after close(), getDescription(" + quote(code) + ") should be " + quote(want) + ", got " + quote(got));
        }
        db.close();
        check(db.searchByKeyword("oxygen", 5).size() == 5, "after close(), a search should open the database again");
    }

    /**
     * The rows a list call gave must be the stored rows that match, in list
     * order, cut at the limit. Without a where clause there must be none.
     */
    private void checkList(String label, List<DTCDatabase.DTC> list, String where, int limit, String... params)
            throws SQLException {
        List<String> got = new ArrayList<>();
        boolean flagsMatch = true;
        for (DTCDatabase.DTC dtc : list) {
            got.add(dtc.code + " | " + dtc.manufacturer + " | " + dtc.type + " | " + dtc.description);
            flagsMatch = flagsMatch && dtc.isGeneric() == "GENERIC".equals(dtc.manufacturer);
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
            String label = c[0] + ": searchByKeyword(" + quote(keyword) + ", limit " + c[2] + ")";
            List<DTCDatabase.DTC> got = c[2] == null
                ? db.searchByKeyword(keyword) : db.searchByKeyword(keyword, Integer.parseInt(c[2]));
            String where = find == null ? null
                : "(instr(lower(code), lower(?)) > 0 OR instr(lower(description), lower(?)) > 0)";
            checkList(label, got, where, c[2] == null ? 50 : Integer.parseInt(c[2]), find, find);
        }
    }

    private void byTypeCases() throws SQLException {
        for (String[] c : section("by_type", "name", "type", "limit", "row")) {
            char type = c[1].charAt(0);
            String label = c[0] + ": getCodesByType('" + type + "', limit " + c[2] + ")";
            List<DTCDatabase.DTC> got = c[2] == null
                ? db.getCodesByType(type) : db.getCodesByType(type, Integer.parseInt(c[2]));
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
                check(same(db.searchByKeyword(code), space ? db.searchByKeyword("P0420") : null), label + "a keyword: searchByKeyword");
                check(same(db.getDTC("P1690", make), space ? db.getDTC("P1690", "FORD") : null),
                    label + "a make: getDTC");
                check(same(db.getManufacturerCodes(make, 3), space ? db.getManufacturerCodes("FORD", 3) : null),
                    label + "a make: getManufacturerCodes");

                if (space) {
                    check(db.searchByKeyword(s).isEmpty(), label + "nothing: a blank keyword should find nothing");
                    check(db.getDTC(s) == null, label + "nothing: a blank code should find nothing");
                    check(same(db.getDTC("P0420", s), db.getDTC("P0420")),
                        label + "nothing: a blank make counts as no make");
                }
            }
        }
    }

    private static boolean same(DTCDatabase.DTC got, DTCDatabase.DTC want) {
        return Objects.equals(String.valueOf(got), String.valueOf(want));
    }

    /** The same rows in the same order; null stands for no rows. */
    private static boolean same(List<DTCDatabase.DTC> got, List<DTCDatabase.DTC> want) {
        return want == null ? got.isEmpty() : !want.isEmpty() && got.toString().equals(want.toString());
    }

    private void statisticsCases() throws SQLException {
        Map<String, Integer> want = new HashMap<>();
        for (String[] c : section("statistics", "name", "count", "where", "android")) {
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
            for (DTCDatabase.DTC dtc : db.getManufacturerCodes(make, limit)) {
                got.add(dtc.code);
                sameMake = sameMake && dtc.manufacturer.equals(row)
                    && dtc.isGeneric() == "GENERIC".equals(row);
            }

            if (row == null) {
                check(got.isEmpty(), label + " should be empty, got " + got.size() + " rows");
                continue;
            }

            List<String> want = stored(
                "SELECT code FROM dtc_definitions WHERE manufacturer = ? AND locale = 'en' ORDER BY code LIMIT " + limit, row);

            check(!want.isEmpty(), label + ": the case table names make key " + row + ", which has no rows");
            check(got.equals(want), label + " should list the " + want.size() + " " + row + " codes, got " + got.size());
            check(sameMake, label + ": rows of another make, or with the wrong isGeneric(), came back");

            if (c[2] != null) {
                continue;
            }
            // The default limit of 200 returns the first codes in code order.
            List<String> first = new ArrayList<>();
            for (DTCDatabase.DTC dtc : db.getManufacturerCodes(make)) {
                first.add(dtc.code);
            }
            check(first.equals(want.subList(0, Math.min(200, want.size()))),
                label + " with the default limit should be the first " + Math.min(200, want.size())
                    + " " + row + " codes in code order, got " + first.size());
        }
        check(db.getManufacturerCodes(null).isEmpty(), "getManufacturerCodes(null) should be empty");
    }

    /**
     * On a phone set to Turkish, "i".toUpperCase() is a dotted capital I, so
     * "mitsubishi" would match no stored key. The wrapper upper-cases with
     * Locale.ROOT.
     */
    private void turkishDefaultLocale() throws SQLException {
        List<String> codes = stored(
            "SELECT code FROM dtc_definitions WHERE manufacturer = 'MITSUBISHI' AND locale = 'en' ORDER BY code");
        if (codes.isEmpty()) {
            check(false, "the database has no MITSUBISHI rows to check the Turkish locale with");
            return;
        }
        String code = codes.get(0);
        String want = storedDescription(code, "MITSUBISHI");

        Locale before = Locale.getDefault();
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));
        try {
            db.clearCache();
            String lowerCode = code.toLowerCase(Locale.ROOT);
            DTCDatabase.DTC dtc = db.getDTC(lowerCode, "mitsubishi");
            check(dtc != null && "MITSUBISHI".equals(dtc.manufacturer) && want.equals(dtc.description),
                "Turkish default locale: getDTC(" + quote(lowerCode) + ", \"mitsubishi\") should be the MITSUBISHI row, got " + dtc);
            check(want.equals(db.getDescription(lowerCode, "mitsubishi")),
                "Turkish default locale: getDescription(" + quote(lowerCode) + ", \"mitsubishi\") should be " + quote(want));
            check(db.getManufacturerCodes("mitsubishi", ALL_ROWS).size() == codes.size(),
                "Turkish default locale: getManufacturerCodes(\"mitsubishi\") should list " + codes.size() + " codes");
            check(db.getDescriptions(Arrays.asList(lowerCode), "infiniti").keySet().equals(
                    db.getDescriptions(Arrays.asList(code), "INFINITI").keySet()),
                "Turkish default locale: a batch lookup with make \"infiniti\" should match \"INFINITI\"");
        } finally {
            Locale.setDefault(before);
            db.clearCache();
        }
    }

    private void codeTypeHelpers() {
        check(DTCDatabase.getCodeType("P0420") == 'P', "getCodeType(\"P0420\") should be P");
        check(DTCDatabase.getCodeType(" p0420 ") == 'P', "getCodeType(\" p0420 \") should be P, got '"
            + DTCDatabase.getCodeType(" p0420 ") + "'");
        check(DTCDatabase.getCodeType("") == '?', "getCodeType(\"\") should be ?");
        check(DTCDatabase.getCodeType("   ") == '?', "getCodeType of a blank string should be ?");
        check(DTCDatabase.getCodeType(null) == '?', "getCodeType(null) should be ?");
        check(DTCDatabase.formatCodeWithType(" u0100").endsWith("(Network)"),
            "formatCodeWithType(\" u0100\") should name the Network type, got "
                + quote(DTCDatabase.formatCodeWithType(" u0100")));
    }

    private static void deleteTree(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteTree(child);
            }
        }
        file.delete();
    }

    /** An app whose assets are the module's assets folder and whose data lives in a temporary folder. */
    private static final class FakeContext extends Context {
        private final File assets;
        private final File dataDir;

        FakeContext(File assets, File dataDir) {
            this.assets = assets;
            this.dataDir = dataDir;
        }

        @Override
        public Context getApplicationContext() {
            return this;
        }

        @Override
        public File getDatabasePath(String name) {
            // Not created here: the databases folder does not exist on a fresh install.
            return new File(new File(dataDir, "databases"), name);
        }

        @Override
        public AssetManager getAssets() {
            return new AssetManager() {
                @Override
                public InputStream open(String fileName) throws IOException {
                    return Files.newInputStream(new File(assets, fileName).toPath());
                }
            };
        }

        @Override
        public PackageManager getPackageManager() {
            return new PackageManager() {
                @Override
                public PackageInfo getPackageInfo(String packageName, int flags) throws NameNotFoundException {
                    if (!getPackageName().equals(packageName)) {
                        throw new NameNotFoundException(packageName);
                    }
                    PackageInfo info = new PackageInfo();
                    info.lastUpdateTime = 1L;
                    return info;
                }
            };
        }

        @Override
        public String getPackageName() {
            return "com.dtcdatabase.jvmtest";
        }
    }
}
