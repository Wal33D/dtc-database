# API Reference

## Database Model

Primary table: `dtc_definitions`

| Column | Type | Notes |
|---|---|---|
| `code` | TEXT | DTC code (example: `P0420`) |
| `manufacturer` | TEXT | `GENERIC`, a manufacturer key (`FORD`, `BMW`, etc.) or `OTHER` ([a mixed list](#the-mixed-list-other)) |
| `description` | TEXT | Human-readable code description |
| `type` | TEXT | `P`, `B`, `C`, or `U` |
| `locale` | TEXT | Current dataset uses `en` |
| `is_generic` | BOOLEAN | `1` for generic rows |
| `source_file` | TEXT | Source filename used at build time |

Composite primary key: `(code, manufacturer, locale)`.

## Lookup Rules (Python, Java, Android, TypeScript)

The four wrappers give the same answer for the same input. One table of cases,
`tests/lookup_cases.json`, is run against all of them (`python3 test.py`,
`java/run-tests.sh` for the Java and the Android wrapper, `npm test` in
`typescript/`).

- **Codes.** Case and surrounding spaces do not matter: `" p0420 "` is `P0420`.
  [What counts as a space](#what-counts-as-a-space) is the same everywhere.
  Results and batch keys carry the code in upper case. A null (`None`) code is an
  unknown code: a lookup gives nothing and a batch leaves it out. A null in
  place of the list of codes is a batch of no codes and gives an empty result.
- **Without a manufacturer.** Only the standard (`GENERIC`) definition is
  returned. A code in a manufacturer-controlled range has no standard
  definition (P1690 has one meaning for Ford and another for GM), so the lookup
  returns nothing rather than one make's meaning. The Android library does the
  same.
- **Every meaning of a code.** `get_definitions(code)` (Python) and
  `getDefinitions(code)` (Java, Android, TypeScript) return all definitions of a code,
  the standard one first and then each manufacturer's, for apps that do not
  know the make and want to list them.
- **With a manufacturer.** That manufacturer's definition is returned when it
  has one for the code; otherwise the standard (`GENERIC`) definition. A
  manufacturer the database does not know behaves the same way.
- **Manufacturer names.** Case and surrounding spaces do not matter. The make
  names a VIN decoder returns are accepted next to the keys the database
  stores: `CHEVROLET` (stored as `CHEVY`), `MERCEDES-BENZ` or `MERCEDES BENZ`
  (stored as `MERCEDES`) and `VW` (stored as `VOLKSWAGEN`). The `manufacturer`
  field of a result is always the stored key.
- **Search and type lists.** Standard definitions come first, then by code, then by
  manufacturer; the limit cuts the list after that. Case does not matter in the
  keyword or the type. `%` and `_` in a keyword are plain characters, not
  wildcards.
- **Blank keywords and limits.** Surrounding spaces do not matter in a search
  keyword. A blank keyword gives an empty list, and so does a limit of 0 or less
  in a search, type or manufacturer list.
- **After `close()`.** In Python, Java and TypeScript every lookup fails with the
  error `database is closed`, also one that needs no query: a code asked before,
  a blank keyword, a limit of 0. Python raises `sqlite3.ProgrammingError`, Java
  throws `IllegalStateException` and TypeScript throws `Error`. Closing twice
  does no harm. The Android library is different: the app shares one instance,
  so the next lookup opens the database again and answers.

### What counts as a space

These characters are ignored around a code, a manufacturer name and a search
keyword, in all four wrappers. Inside the text they are kept.

| Characters | What they are |
|---|---|
| U+0000 to U+0020 | control characters (tab, line ends, NUL) and the space |
| U+007F to U+00A0 | delete, more control characters (U+0085, next line) and the no-break space of web pages |
| U+1680, U+2000 to U+200A, U+202F, U+205F, U+3000 | the other Unicode spaces |
| U+2028, U+2029 | line and paragraph separator |
| U+FEFF | byte order mark, at the start of some text files |

Zero-width characters (U+200B to U+200D, U+2060) are not spaces.

## The mixed list `OTHER`

The database holds 31 makes and a mixed list. The list is stored under the
manufacturer key `OTHER` and has 2,620 definitions. It is not a make: it holds
codes from manufacturer-controlled ranges for which no make is recorded.

- **What is only there.** 1,985 codes are in no other list. Among them is every
  manufacturer-controlled body, chassis and network code (B1, B2, C1, U1 and
  U2); the makes themselves have P1 codes, and a few reviewed P0 ones.
- **A make does not fall back to it.** `get_description("B1317", "FORD")` finds
  nothing, although `OTHER` has "Battery Voltage High" for `B1317`: the database
  does not know whether that is the meaning on a Ford.
- **How to reach it.** `get_definitions("B1317")` (`getDefinitions`) lists the
  `OTHER` definition with those of the makes, and `OTHER` can be passed as the
  manufacturer of any lookup. Tell the user that the make is not known.
- **Counts.** Statistics count `OTHER` as a manufacturer: Python's
  `get_statistics()["manufacturers"]` is 32, for 31 makes and this list.

## Python API (`python/dtc_database.py`)

### `DTCDatabase(db_path: str | None = None, locale: str = "en", cache_size: int = 100)`

One instance can be shared between threads: calls take turns on a lock. The locale belongs to the instance, so
`set_locale` changes it for every thread.

### Methods

- `get_dtc(code: str, manufacturer: str | None = None) -> DTC | None`
- `get_description(code: str, manufacturer: str | None = None) -> str | None`
- `get_definitions(code: str) -> list[DTC]`
- `search(keyword: str, limit: int = 50) -> list[DTC]`
- `get_by_type(code_type: str, limit: int = 100) -> list[DTC]`
- `get_manufacturer_codes(manufacturer: str, limit: int = 200) -> list[DTC]`
- `batch_lookup(codes: list[str], manufacturer: str | None = None) -> dict[str, str]`
- `get_statistics() -> dict[str, int]`
- `set_locale(locale: str) -> None`
- `close() -> None`

### `DTC` fields

- `code`
- `description`
- `type`
- `manufacturer` (`None` for generic)
- `is_generic`
- `locale`
- property: `type_name`

### Python Example

```python
from python.dtc_database import DTCDatabase

db = DTCDatabase("data/dtc_codes.db")

print(db.get_description("P0171"))                 # standard definition
print(db.get_description("P1690", "FORD"))         # manufacturer lookup + fallback
print(db.get_description("P1690"))                 # None: no standard definition
print(db.get_definitions("P1690"))                 # every make's definition
print(db.get_manufacturer_codes("BMW", limit=5))   # manufacturer list

stats = db.get_statistics()
print(stats["total"], stats["generic"], stats["manufacturer_specific"])
db.close()
```

## Java API (`java/DTCDatabaseCore.java`)

### Constructors

- `new DTCDatabaseCore()`
- `new DTCDatabaseCore(String dbPath)`
- `new DTCDatabaseCore(String dbPath, String locale)`
- `new DTCDatabaseCore(String dbPath, String locale, int cacheSize)`

### Methods

- `DTC getDTC(String code)`
- `DTC getDTC(String code, String manufacturer)`
- `String getDescription(String code)`
- `String getDescription(String code, String manufacturer)`
- `List<DTC> getDefinitions(String code)`
- `Map<String, String> getDescriptions(List<String> codes)`
- `Map<String, String> getDescriptions(List<String> codes, String manufacturer)`
- `List<DTC> search(String keyword)`
- `List<DTC> search(String keyword, int limit)`
- `List<DTC> getByType(char type)`
- `List<DTC> getByType(char type, int limit)`
- `List<DTC> getManufacturerCodes(String manufacturer)`
- `List<DTC> getManufacturerCodes(String manufacturer, int limit)`
- `Map<String, Integer> getStatistics()`
- `void clearCache()`
- `void close()`

### Java `DTC` fields

- `code`
- `description`
- `type`
- `manufacturer` (`null` for generic)
- `isGeneric`
- `locale`
- method: `getTypeName()`
- method: `isManufacturerSpecific()`

### Java Example

```java
import com.dtcdatabase.DTCDatabaseCore;

DTCDatabaseCore db = new DTCDatabaseCore("data/dtc_codes.db");
DTCDatabaseCore.DTC dtc = db.getDTC("P0420");
System.out.println(dtc.code + " " + dtc.getTypeName());
db.close();
```

## Android API (`android/.../DTCDatabase.java`)

Main entrypoint:

- `DTCDatabase.getInstance(context)`

Core methods:

- `getDescription(code)`
- `getDescription(code, manufacturer)`
- `getDTC(code)`
- `getDTC(code, manufacturer)`
- `getDefinitions(code)`
- `getDescriptions(codes)`
- `getDescriptions(codes, manufacturer)`
- `searchByKeyword(keyword, limit)`
- `getCodesByType(type, limit)`
- `getManufacturerCodes(manufacturer, limit)`
- `getStatistics()`

## TypeScript API (`typescript/src/DTCDatabase.ts`)

Main class: `DTCDatabase`

Methods:

- `getDTC(code, manufacturer?)`
- `getDescription(code, manufacturer?)`
- `getDefinitions(code)`
- `search(keyword, limit?)`
- `batchLookup(codes, manufacturer?)`
- `getByType(type, limit?)`
- `getManufacturerCodes(manufacturer, limit?)`
- `getStatistics()`
- `getTypeName(type)`
- `clearCache()`
- `close()`

