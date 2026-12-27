# Release Notes

## 2026-12-26 - Closed Databases, Pasted Spaces and Missing Source Files

### Fixed

- `python3 build_database.py` stops when the source file of a known make or a generic list is missing or empty, and leaves
  the databases as they were. It used to build without those rows and replace both shipped files.
- Nine generic descriptions (`C0559`, `P23A9`, `P25FC`, `P2CB7`, `P2CB8`, `P2D1D` to `P2D20`) use a plain hyphen where they
  had a long dash, so `Detected - Mechanical` finds `P2CB7` too. Every description is now plain ASCII.
- Python, Java and TypeScript: after `close()` every lookup fails with `database is closed`. A code asked before was still
  answered from the cache, and a blank search or a limit of 0 gave an empty list. Android still opens the database again.
- All four wrappers ignore the same characters around a code, a make and a search keyword; `docs/API.md` lists them. A byte
  order mark was ignored only in TypeScript, `U+0085` only in Python, and most control characters only in Java and Android.
- Python and TypeScript: `None` or `null` in place of the list of codes of a batch gives an empty result, as in Java and
  Android. It used to throw.
- All four wrappers: the description cache no longer mixes up two questions whose code and make read the same once joined
  by a colon. In TypeScript the unknown code `P1690:FORD` was answered after `P1690` had been asked for `FORD`; in the
  others it took a make with a colon in it.

### Documentation

- The `ServiceCenter` example in `docs/USAGE.md` keeps the make of each repair and estimates the cost for one make. It
  averaged the repairs of a code over all makes, although `P1690` is one fault on a Ford and another on a GM. A
  `service_records.db` made with the older example has no `make` column: add it with `ALTER TABLE`, or start a new file.
- The same example stores the code and the make as the DTC database spells them, and looks them up that way. A repair
  logged for a Chevrolet was not found for a Chevy, and ` p0420` was listed as another fault than `P0420`. Repairs logged
  before keep the spelling they were typed with.

## 2026-12-26 - Spelling, Build Checks and Documents

### Fixed

- Misspelled and run-together words in the descriptions are corrected, so a keyword search finds those rows: `Coolilng`,
  `Exceedence`, `Airintake`, `CircuitRange` and about 30 more. Curly quotes are now plain quotes (`"A"`). Only the
  spelling changed; no code was added, removed or given another meaning.
- `python3 build_database.py` now stops on a code that cannot exist (`P9123`, `BAAAA`: the character after the letter is
  0 to 3) and on a source file that is not named after a known make, instead of making a manufacturer called `NOTES` out
  of `notes.txt`. A new make has to be added to `KNOWN_MAKES` in that script.

### Documentation

- The manufacturer `OTHER` is explained in `docs/API.md` and both READMEs. It is a mixed list of codes whose make is not
  recorded, not a make, so the documents now say 31 manufacturers and a mixed list where they said 32 manufacturers. The
  rows are unchanged.
- The examples in `INTEGRATION.md` and `docs/USAGE.md` pass the vehicle's make to the lookup and say when a code is not
  found. They used to drop or reject manufacturer-specific codes such as `P1690`. The search example no longer cuts the
  list off before filtering it, and the python-OBD example reads the pairs that library returns.

## 2026-12-26 - The Same Rows from Every Wrapper

### Fixed

- Android: `searchByKeyword` and `getCodesByType` list standard definitions first and then by code, as the other wrappers
  do. The limit used to cut an unsorted list, so `getCodesByType('P')` gave 100 manufacturer rows and no standard one.
  The type may be given in lower case.
- All four wrappers: rows with the same code are listed in manufacturer order.
- All four wrappers: a search ignores spaces around the keyword, a blank keyword gives an empty list (TypeScript gave the
  first 50 rows for `""`), and a limit of 0 or less gives an empty list in every list call (a negative one gave every row
  outside Java).
- All four wrappers: `%` and `_` in a search keyword match only themselves. `"_"` used to match every row, and `"100%"`
  every row with `100` in it.
- Java and Android: a no-break space next to a code, a make or a search keyword is ignored, as Python and TypeScript do.
  `"P0420\u00a0"` used to find nothing.
- Python and TypeScript: a null (`None`) code counts as an unknown code, as in Java and Android. One null in a batch used to
  throw and lose the whole batch.
- TypeScript: `getManufacturerCodes('GENERIC')` gives standard definitions with `isGeneric: true` and `manufacturer: null`,
  as `getDTC` does. It said `false` and `"GENERIC"`.

## 2026-12-26 - Threads and Opening the Database File

### Fixed

- Python: one `DTCDatabase` can be used from several threads, as the Flask example in `docs/USAGE.md` does. Every lookup
  outside the thread that opened it used to raise `sqlite3.ProgrammingError`.
- TypeScript: `readOnly: false` no longer switches the database file to WAL mode. The switch was stored in the file, which
  then could not be read from a folder without write permission. If you opened your copy that way, replace it with the
  shipped `dtc_codes.db`.
- Java and Android: `getDescription` no longer returns `null` for a known code when another thread clears the cache during
  the lookup. The Android cache and locale are now safe to use from several threads.

## 2026-12-24 - Data Corrections and One Database Builder

### Removed

- `DTCDatabase.create_database()` is gone from the Python wrapper (`python/dtc_database.py`). It was a second builder that
  skipped the build checks: a code listed twice was taken without an error (the last line won), unreadable lines were
  dropped, and the file it wrote had no indexes, view or statistics table. The wrapper now only reads the database.
- To rebuild the database from `data/source-data/*.txt`, run `python3 build_database.py`. It stops on a duplicate, an
  unreadable line or a manufacturer-range code in a generic file, and writes every shipped copy.

### Fixed

- Honda and Acura `P1792` is back as `TCM A/T ECT Sensor Circuit Fault`. Both lists had it as a second `P1753` line,
  after `P1790` and `P1791`, and the duplicate line had been deleted instead of renumbered.
- Generic `B3000` is removed. Its line, `B3000 - B3000-B3999 ISO/SAE Reserved`, was the heading of a range and not the
  meaning of one code.
- `python3 build_database.py` now stops on a description that starts with a code number (a range heading or a stub).

### Documentation Synced

- The counts in the README, the TypeScript README, the npm package description and the TypeScript and Android source
  comments match the database after the December 2026 data corrections (makes that held another manufacturer's list were given
  their own, generic rows were removed from manufacturer-controlled ranges, duplicates were removed):
  - total definitions: `18,655` (was `18,805`)
  - unique codes: `12,122` (was `12,128`)
  - generic: `9,341` (was `9,415`)
  - manufacturer-specific definitions: `9,314` (was `9,390`)
  - manufacturers excluding `GENERIC`: `32` (was `33`; Audi has no rows of its own and gets the generic definitions)
  - Powertrain `14,719`, Body `1,445`, Chassis `964`, Network `1,527`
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
