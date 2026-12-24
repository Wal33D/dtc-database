# Release Notes

## 2026-12-24 - Data Corrections and One Database Builder

### Removed

- `DTCDatabase.create_database()` is gone from the Python wrapper (`python/dtc_database.py`). It was a second builder that
  skipped the build checks: a code listed twice was taken without an error (the last line won), unreadable lines were
  dropped, and the file it wrote had no indexes, view or statistics table. The wrapper now only reads the database.
- To rebuild the database from `data/source-data/*.txt`, run `python3 build_database.py`. It stops on a duplicate, an
  unreadable line or a manufacturer-range code in a generic file, and writes every shipped copy.

### Documentation Synced

- The counts in the README, the TypeScript README, the npm package description and the TypeScript and Android source
  comments match the database after the December 2026 data corrections (makes that held another manufacturer's list were given
  their own, generic rows were removed from manufacturer-controlled ranges, duplicates were removed):
  - total definitions: `18,654` (was `18,805`)
  - unique codes: `12,123` (was `12,128`)
  - generic: `9,342` (was `9,415`)
  - manufacturer-specific definitions: `9,312` (was `9,390`)
  - manufacturers excluding `GENERIC`: `32` (was `33`; Audi has no rows of its own and gets the generic definitions)
  - Powertrain `14,717`, Body `1,446`, Chassis `964`, Network `1,527`
- `python3 test_schema.py` now fails when one of these counts no longer matches `data/dtc_codes.db`.

## 2026-02-16 - Documentation/Alignment Update

This repository maintenance update aligns code and documentation with the current dataset and schema.

### Fixed

- Python wrapper query logic now correctly reads the composite schema:
  - `code + manufacturer + locale`
  - generic-first and manufacturer-aware lookups
- Python manufacturer lookups now return expected rows for uppercase manufacturer keys (for example, `FORD`)
- Java core wrapper (`java/DTCDatabaseCore.java`) rebuilt to target the current SQLite schema
- Android Java statistics logic now correctly treats `manufacturer='GENERIC'` as generic and filters by locale

### Documentation Synced

- README counts and examples now match the database as it was on this date:
  - total definitions: `18,805`
  - generic: `9,415`
  - manufacturer-specific definitions: `9,390`
  - unique codes: `12,128`
- Installation/API docs updated for the current repository workflow
- TypeScript README and metadata updated to reflect current source-based distribution status

### Validation

- `python3 test.py` passes
- `python3 test_schema.py` passes
- `cd typescript && npm run build && npm test` passes
- `cd java && javac DTCDatabaseCore.java` passes

## v0.1.0 (2025-10-23)

Initial tagged release on GitHub.
