# DTC Database (TypeScript/JavaScript)

TypeScript wrapper for the SQLite DTC dataset in this repository.

## Dataset Snapshot (`locale='en'`)

- Total definitions: `18,655`
- Generic definitions: `9,341`
- Manufacturer-specific definitions: `9,314`
- Manufacturers: `31`, and a mixed list stored as `OTHER` with `2,620` definitions whose make is not recorded

## Status

The TypeScript module is maintained as repository source (`typescript/`). Run from this repo layout it uses `../data/dtc_codes.db` by default; the npm package (`npm pack`) carries its own copy of the database at `data/dtc_codes.db`.

## Setup

```bash
cd typescript
npm install
npm run build
npm test
```

## Quick Start

```typescript
import { DTCDatabase } from "./dist";

const db = new DTCDatabase();

const dtc = db.getDTC("P0420");
console.log(dtc?.code, dtc?.description);

const fordSpecific = db.getDTC("P1690", "FORD");
console.log(fordSpecific?.description);

const stats = db.getStatistics();
console.log(stats.totalCodes, stats.genericCodes, stats.manufacturerCodes);

db.close();
```

## Constructor

```typescript
new DTCDatabase(options?: {
  dbPath?: string;
  cacheSize?: number;
  readOnly?: boolean;
})
```

Defaults:

- `dbPath`: `data/dtc_codes.db` inside the installed package, or `../../data/dtc_codes.db` (relative to the built file) when run from this repository
- `cacheSize`: `100`
- `readOnly`: `true` (no method writes to the database; `false` leaves the file unchanged too)

## API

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

With a manufacturer, `getDTC`, `getDescription` and `batchLookup` return that
manufacturer's definition when it has one for the code, otherwise the standard
(generic) one.

Without a manufacturer they return only the standard definition. A code in a
manufacturer-controlled range (P1690 means one thing on a Ford and another on
a GM vehicle) then gives `null`; `getDefinitions(code)` lists every meaning.

Manufacturer names: case and surrounding spaces do not matter, and the make
names a VIN decoder returns are accepted next to the keys the database stores
(`CHEVROLET` for `CHEVY`, `MERCEDES-BENZ` for `MERCEDES`, `VW` for
`VOLKSWAGEN`). The `manufacturer` field of a result is always the stored key.

The key `OTHER` is not a make. It holds codes whose make is not recorded, among
them every body, chassis and network code that is not generic. No make falls
back to it: `getDTC("B1317", "FORD")` gives `null`. `getDefinitions("B1317")`
lists it, and `getDTC("B1317", "OTHER")` asks for it by name. Show such a
meaning as "make not known". `getStatistics().manufacturers` has an entry for
`OTHER` too.

## Example Statistics Shape

```typescript
{
  totalCodes: 18655,
  genericCodes: 9341,
  manufacturerCodes: 9314,
  pCodes: 14719,
  bCodes: 1445,
  cCodes: 964,
  uCodes: 1527,
  manufacturers: {
    FORD: 413,
    BMW: 250
  }
}
```

## License

MIT
