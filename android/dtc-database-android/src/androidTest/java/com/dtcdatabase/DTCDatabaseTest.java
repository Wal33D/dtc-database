package com.dtcdatabase;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.List;

import static org.junit.Assert.*;

/**
 * Instrumented test for DTC Database functionality.
 * Tests database initialization, code lookup, search, and batch operations.
 */
@RunWith(AndroidJUnit4.class)
public class DTCDatabaseTest {

    private Context appContext;
    private DTCDatabase database;

    @Before
    public void setUp() {
        // Get the application context
        appContext = InstrumentationRegistry.getInstrumentation().getTargetContext();

        // Initialize the database
        database = DTCDatabase.getInstance(appContext);
    }

    /**
     * Test that the database initializes successfully
     */
    @Test
    public void testDatabaseInitialization() {
        assertNotNull("Database instance should not be null", database);
    }

    /**
     * Test code lookup for P0420 (Catalyst System Efficiency Below Threshold)
     */
    @Test
    public void testCodeLookup() {
        String description = database.getDescription("P0420");

        assertNotNull("Description for P0420 should not be null", description);
        assertTrue("Description should contain 'Catalyst'",
                   description.toLowerCase().contains("catalyst"));
    }

    /**
     * Test full DTC object retrieval
     */
    @Test
    public void testGetFullDTC() {
        DTCDatabase.DTC dtc = database.getDTC("P0420");

        assertNotNull("DTC object should not be null", dtc);
        assertEquals("Code should be P0420", "P0420", dtc.code);
        assertNotNull("Description should not be null", dtc.description);
        assertEquals("Type should be P", "P", dtc.type);
    }

    /**
     * Test search functionality with a keyword
     */
    @Test
    public void testSearchFunctionality() {
        List<DTCDatabase.DTC> results = database.searchByKeyword("oxygen");

        assertNotNull("Search results should not be null", results);
        assertFalse("Search results should not be empty", results.isEmpty());

        // Verify that results contain the search term
        boolean foundMatch = false;
        for (DTCDatabase.DTC dtc : results) {
            String description = dtc.description.toLowerCase();
            if (description.contains("oxygen")) {
                foundMatch = true;
                break;
            }
        }
        assertTrue("At least one result should contain 'oxygen'", foundMatch);
    }

    /**
     * Test manufacturer-specific codes
     */
    @Test
    public void testManufacturerCodes() {
        List<DTCDatabase.DTC> fordCodes = database.getManufacturerCodes("ford", 10);

        assertNotNull("Ford codes should not be null", fordCodes);
        // Note: May be empty if no Ford codes in database

        for (DTCDatabase.DTC dtc : fordCodes) {
            assertNotNull("Manufacturer should not be null", dtc.manufacturer);
            assertTrue("Should be manufacturer-specific", dtc.isManufacturerSpecific());
        }
    }

    /**
     * Test batch lookup functionality
     */
    @Test
    public void testBatchLookup() {
        List<String> testCodes = java.util.Arrays.asList("P0420", "P0171", "P0300");
        java.util.Map<String, String> results = database.getDescriptions(testCodes);

        assertNotNull("Batch results should not be null", results);
        assertTrue("Should find at least 2 codes", results.size() >= 2);
        assertTrue("Should contain P0420", results.containsKey("P0420"));
    }

    /**
     * The make names a VIN decoder returns find the rows stored under the
     * database's own key. The full table of cases is tests/lookup_cases.json,
     * run against this class on the JVM by java/run-tests.sh.
     */
    @Test
    public void testManufacturerNameAliases() {
        String chevy = database.getDescription("P1690", "CHEVY");
        assertNotNull("CHEVY should have its own P1690", chevy);
        assertEquals(chevy, database.getDescription("P1690", "CHEVROLET"));
        assertEquals(chevy, database.getDescription("p1690", " chevrolet "));
        assertEquals("CHEVY", database.getDTC("P1690", "Chevrolet").manufacturer);

        String mercedes = database.getDescription("P1105", "MERCEDES");
        assertNotNull("MERCEDES should have its own P1105", mercedes);
        assertEquals(mercedes, database.getDescription("P1105", "MERCEDES-BENZ"));
        assertEquals(mercedes, database.getDescription("P1105", "Mercedes Benz"));

        String volkswagen = database.getDescription("P1101", "VOLKSWAGEN");
        assertNotNull("VOLKSWAGEN should have its own P1101", volkswagen);
        assertEquals(volkswagen, database.getDescription("P1101", "VW"));
    }

    /**
     * Manufacturer lists accept the same names
     */
    @Test
    public void testManufacturerCodesByMakeName() {
        int mercedes = database.getManufacturerCodes("MERCEDES", 100000).size();
        assertTrue("MERCEDES should have codes", mercedes > 0);
        assertEquals(mercedes, database.getManufacturerCodes("MERCEDES-BENZ", 100000).size());
        assertEquals(mercedes, database.getManufacturerCodes(" mercedes benz ", 100000).size());

        int chevy = database.getManufacturerCodes("CHEVY", 100000).size();
        assertTrue("CHEVY should have codes", chevy > 0);
        assertEquals(chevy, database.getManufacturerCodes("CHEVROLET", 100000).size());

        int volkswagen = database.getManufacturerCodes("VOLKSWAGEN", 100000).size();
        assertTrue("VOLKSWAGEN should have codes", volkswagen > 0);
        assertEquals(volkswagen, database.getManufacturerCodes("vw", 100000).size());

        for (DTCDatabase.DTC dtc : database.getManufacturerCodes("MERCEDES-BENZ")) {
            assertEquals("MERCEDES", dtc.manufacturer);
        }
        assertTrue(database.getManufacturerCodes("   ").isEmpty());
    }

    /**
     * Case and surrounding spaces do not matter in a code
     */
    @Test
    public void testCodeWithSpacesAndLowerCase() {
        String description = database.getDescription("P0420");
        assertNotNull(description);
        assertEquals(description, database.getDescription(" P0420"));
        assertEquals(description, database.getDescription(" p0420 "));
        assertEquals(description, database.getDescription("p0420\n", "  Ford "));

        DTCDatabase.DTC dtc = database.getDTC(" p0420 ");
        assertNotNull("' p0420 ' should be found", dtc);
        assertEquals("P0420", dtc.code);

        DTCDatabase.DTC ford = database.getDTC(" p1690 ", "  ford ");
        assertNotNull("' p1690 ' should be found for ford", ford);
        assertEquals("P1690", ford.code);
        assertEquals("FORD", ford.manufacturer);

        assertNull(database.getDescription("   "));
        assertEquals('P', DTCDatabase.getCodeType(" p0420 "));
    }

    /**
     * Without a make only the standard definition comes back; getDefinitions
     * lists what a make-only code means on each make
     */
    @Test
    public void testDefinitionsOfAMakeOnlyCode() {
        assertNull("P1690 has no standard definition", database.getDescription("P1690"));
        assertNull(database.getDescription("P1690", "  "));

        List<DTCDatabase.DTC> definitions = database.getDefinitions(" p1690 ");
        List<String> makes = new java.util.ArrayList<>();
        for (DTCDatabase.DTC dtc : definitions) {
            assertEquals("P1690", dtc.code);
            assertTrue(dtc.isManufacturerSpecific());
            makes.add(dtc.manufacturer);
        }
        assertTrue("P1690 should list CHEVY and FORD, got " + makes,
                   makes.contains("CHEVY") && makes.contains("FORD"));
        List<String> sorted = new java.util.ArrayList<>(makes);
        java.util.Collections.sort(sorted);
        assertEquals("makes should come in order", sorted, makes);

        List<DTCDatabase.DTC> standard = database.getDefinitions("P0171");
        assertFalse(standard.isEmpty());
        assertTrue("the standard definition comes first", standard.get(0).isGeneric());

        assertTrue(database.getDefinitions("X9999").isEmpty());
        assertTrue(database.getDefinitions("").isEmpty());
        assertTrue(database.getDefinitions(null).isEmpty());
    }

    /**
     * Batch lookup with a manufacturer: its own rows, standard rows for the rest
     */
    @Test
    public void testBatchLookupWithManufacturer() {
        List<String> codes = java.util.Arrays.asList("p1690", " P0300 ", "X9999", "P0342");
        java.util.Map<String, String> results = database.getDescriptions(codes, "chevrolet");

        assertEquals(new java.util.HashSet<>(java.util.Arrays.asList("P1690", "P0300", "P0342")),
                     results.keySet());
        assertEquals(database.getDescription("P1690", "CHEVY"), results.get("P1690"));
        assertEquals(database.getDescription("P0300"), results.get("P0300"));
        assertEquals(database.getDescription("P0342", "CHEVY"), results.get("P0342"));

        // Without a make, a code with no standard definition is left out.
        java.util.Map<String, String> generic = database.getDescriptions(codes);
        assertEquals(new java.util.HashSet<>(java.util.Arrays.asList("P0300", "P0342")),
                     generic.keySet());
    }

    /**
     * Test invalid code lookup
     */
    @Test
    public void testInvalidCodeLookup() {
        String invalidCode = database.getDescription("INVALID123");
        assertNull("Invalid code should return null", invalidCode);
    }

    /**
     * Test different DTC systems (P, C, B, U)
     */
    @Test
    public void testDifferentSystems() {
        // P - Powertrain
        List<DTCDatabase.DTC> pCodes = database.getCodesByType('P', 5);
        assertNotNull("P codes should not be null", pCodes);
        assertFalse("Should find P codes", pCodes.isEmpty());
        for (DTCDatabase.DTC dtc : pCodes) {
            assertEquals("Type should be P", "P", dtc.type);
        }

        // C - Chassis
        List<DTCDatabase.DTC> cCodes = database.getCodesByType('C', 5);
        assertNotNull("C codes should not be null", cCodes);
        for (DTCDatabase.DTC dtc : cCodes) {
            assertEquals("Type should be C", "C", dtc.type);
        }
    }

    /**
     * Test search with limit
     */
    @Test
    public void testSearchWithLimit() {
        int limit = 10;
        List<DTCDatabase.DTC> results = database.searchByKeyword("sensor", limit);

        assertNotNull("Search results should not be null", results);
        assertTrue("Results should not exceed limit", results.size() <= limit);
    }

    /**
     * Test database performance with multiple queries
     */
    @Test
    public void testDatabasePerformance() {
        long startTime = System.currentTimeMillis();

        // Perform multiple queries
        for (int i = 0; i < 100; i++) {
            database.getDescription("P0420");
        }

        long endTime = System.currentTimeMillis();
        long duration = endTime - startTime;

        // 100 queries should complete in reasonable time (under 1 second with caching)
        assertTrue("100 queries should complete in under 1 second", duration < 1000);
    }
}
