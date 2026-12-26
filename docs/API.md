# API Reference

## Database Model

Primary table: `dtc_definitions`

| Column | Type | Notes |
|---|---|---|
| `code` | TEXT | DTC code (example: `P0420`) |
| `manufacturer` | TEXT | `GENERIC` or manufacturer key (`FORD`, `BMW`, etc.) |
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
  A no-break space, as in text pasted from a web page, counts as a space.
  Results and batch keys carry the code in upper case. A null (`None`) code is an
  unknown code: a lookup gives nothing and a batch leaves it out.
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

