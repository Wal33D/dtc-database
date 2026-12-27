import Database from 'better-sqlite3';
import * as fs from 'fs';
import * as path from 'path';
import { DTCDatabase } from '../src/DTCDatabase';
import { DTC, DTCType } from '../src/types';

/**
 * Runs the shared lookup cases in tests/lookup_cases.json against the
 * TypeScript wrapper. The Python and Java tests read the same file.
 */

interface LookupCase {
  name: string;
  code: string | null;
  make?: string | null;
  row: string | null;
  description?: string;
}

interface ManufacturerCodesCase {
  make: string;
  limit?: number;
  row: string | null;
}

interface BatchCase {
  name: string;
  codes: (string | null)[] | null;
  make?: string | null;
  rows: Record<string, string>;
}

interface DefinitionsCase {
  name: string;
  code: string | null;
  includes: string[];
}

interface SearchCase {
  name: string;
  keyword: string | null;
  limit?: number;
  find: string | null;
}

interface ByTypeCase {
  name: string;
  type: string;
  limit?: number;
  row: string | null;
}

interface SpacesCase {
  name: string;
  from: number;
  to: number;
  space: boolean;
}

interface StatisticsCase {
  name: string;
  count: string;
  where: string;
  typescript: string[];
}

interface CaseTable {
  lookup: LookupCase[];
  manufacturer_codes: ManufacturerCodesCase[];
  batch: BatchCase[];
  definitions: DefinitionsCase[];
  search: SearchCase[];
  by_type: ByTypeCase[];
  spaces: SpacesCase[];
  statistics: StatisticsCase[];
}

const dbPath = path.join(__dirname, '../../data/dtc_codes.db');
const cases: CaseTable = JSON.parse(
  fs.readFileSync(path.join(__dirname, '../../tests/lookup_cases.json'), 'utf8')
);
const ALL_ROWS = 100000;

describe('shared lookup cases (tests/lookup_cases.json)', () => {
  let db: DTCDatabase;
  let raw: Database.Database;

  beforeAll(() => {
    db = new DTCDatabase({ dbPath });
    raw = new Database(dbPath, { readonly: true, fileMustExist: true });
  });

  afterAll(() => {
    db.close();
    raw.close();
  });

  const storedDescription = (code: string, row: string): string => {
    const found = raw
      .prepare(
        "SELECT description FROM dtc_definitions WHERE code = ? AND manufacturer = ? AND locale = 'en'"
      )
      .get(code.trim().toUpperCase(), row) as { description: string } | undefined;
    if (!found) {
      throw new Error(`the case table names row ${row} for "${code}", which is not in the database`);
    }
    return found.description;
  };

  describe('lookup', () => {
    it.each(cases.lookup.map(c => [c.name, c] as [string, LookupCase]))('%s', (_name, c) => {
      // Twice, so answers served from the description cache are checked too.
      for (let pass = 0; pass < 2; pass++) {
        const dtc = db.getDTC(c.code, c.make);
        const description = db.getDescription(c.code, c.make);

        if (c.row === null) {
          expect(dtc).toBeNull();
          expect(description).toBeNull();
          continue;
        }

        const want = storedDescription(c.code!, c.row);
        expect(dtc).not.toBeNull();
        expect(dtc!.code).toBe((c.code ?? '').trim().toUpperCase());
        expect(dtc!.description).toBe(want);
        expect(description).toBe(want);
        expect(dtc!.manufacturer).toBe(c.row === 'GENERIC' ? null : c.row);
        expect(dtc!.isGeneric).toBe(c.row === 'GENERIC');
        if (c.description !== undefined) {
          expect(want).toBe(c.description);
        }
      }
    });
  });

  describe('manufacturer_codes', () => {
    it.each(cases.manufacturer_codes.map(c => [c.make, c] as [string, ManufacturerCodesCase]))(
      '%s',
      (_make, c) => {
        const got = db.getManufacturerCodes(c.make, c.limit ?? ALL_ROWS);

        if (c.row === null) {
          expect(got).toEqual([]);
          return;
        }

        const want = (
          raw
            .prepare(
              "SELECT code FROM dtc_definitions WHERE manufacturer = ? AND locale = 'en' ORDER BY code LIMIT ?"
            )
            .all(c.row, c.limit ?? ALL_ROWS) as { code: string }[]
        ).map(r => r.code);
        expect(want.length).toBeGreaterThan(0);
        expect(got.map(d => d.code)).toEqual(want);
        const make = c.row === 'GENERIC' ? null : c.row;
        expect(got.every(d => d.manufacturer === make && d.isGeneric === (make === null))).toBe(true);
      }
    );
  });

  describe('batch', () => {
    it.each(cases.batch.map(c => [c.name, c] as [string, BatchCase]))('%s', (_name, c) => {
      const want: Record<string, string> = {};
      for (const [code, row] of Object.entries(c.rows)) {
        want[code] = storedDescription(code, row);
      }
      const got =
        c.make === undefined || c.make === null
          ? db.batchLookup(c.codes)
          : db.batchLookup(c.codes, c.make);
      expect(Object.fromEntries(got)).toEqual(want);
    });
  });

  describe('definitions', () => {
    it.each(cases.definitions.map(c => [c.name, c] as [string, DefinitionsCase]))('%s', (_name, c) => {
      const want = (
        raw
          .prepare(
            "SELECT manufacturer, description FROM dtc_definitions WHERE code = ? AND locale = 'en' " +
              "ORDER BY (manufacturer = 'GENERIC') DESC, manufacturer"
          )
          .all((c.code ?? '').trim().toUpperCase()) as { manufacturer: string; description: string }[]
      ).map(r => [r.manufacturer, r.description]);

      const definitions = db.getDefinitions(c.code);
      const got = definitions.map(d => [d.manufacturer ?? 'GENERIC', d.description]);
      expect(got).toEqual(want);
      expect(definitions.every(d => d.isGeneric === (d.manufacturer === null))).toBe(true);

      const makes = got.map(([make]) => make);
      if (c.includes.length === 0) {
        expect(got).toEqual([]);
      }
      for (const make of c.includes) {
        expect(makes).toContain(make);
      }
    });
  });

  /**
   * The rows a list call gave must be the stored rows that match, in list
   * order, cut at the limit. Without a where clause there must be none.
   */
  const checkList = (got: DTC[], where: string | null, params: (string | null)[], limit: number): void => {
    if (where === null) {
      expect(got).toEqual([]);
      return;
    }
    const want = (
      raw
        .prepare(
          `SELECT code, description, type, manufacturer FROM dtc_definitions WHERE ${where} AND locale = 'en' ` +
            "ORDER BY (manufacturer = 'GENERIC') DESC, code, manufacturer LIMIT ?"
        )
        .all(...params, limit) as { code: string; description: string; type: string; manufacturer: string }[]
    ).map(r => ({
      ...r,
      manufacturer: r.manufacturer === 'GENERIC' ? null : r.manufacturer,
      isGeneric: r.manufacturer === 'GENERIC'
    }));
    expect(want.length).toBeGreaterThan(0);
    expect(got).toEqual(want);
  };

  describe('search', () => {
    it.each(cases.search.map(c => [c.name, c] as [string, SearchCase]))('%s', (_name, c) => {
      const got = c.limit === undefined ? db.search(c.keyword!) : db.search(c.keyword!, c.limit);
      const where =
        c.find === null
          ? null
          : '(instr(lower(code), lower(?)) > 0 OR instr(lower(description), lower(?)) > 0)';
      checkList(got, where, [c.find, c.find], c.limit ?? 50);
    });
  });

  describe('by_type', () => {
    it.each(cases.by_type.map(c => [c.name, c] as [string, ByTypeCase]))('%s', (_name, c) => {
      const type = c.type as DTCType;
      const got = c.limit === undefined ? db.getByType(type) : db.getByType(type, c.limit);
      checkList(got, c.row === null ? null : 'type = ?', [c.row], c.limit ?? 100);
    });
  });

  describe('spaces', () => {
    it.each(cases.spaces.map(c => [c.name, c] as [string, SpacesCase]))('%s', (_name, c) => {
      for (let point = c.from; point <= c.to; point++) {
        const s = String.fromCharCode(point);
        const code = `${s}P0420${s}`;
        const make = `${s}Ford${s}`;
        // The code point is in both, so a failure names the character.
        const got = {
          point,
          dtc: db.getDTC(code),
          description: db.getDescription(code),
          definitions: db.getDefinitions(code),
          batch: [...db.batchLookup([code])],
          search: db.search(code),
          withMake: db.getDTC('P1690', make),
          ofMake: db.getManufacturerCodes(make, 3)
        };
        expect(got).toEqual({
          point,
          dtc: c.space ? db.getDTC('P0420') : null,
          description: c.space ? db.getDescription('P0420') : null,
          definitions: c.space ? db.getDefinitions('P0420') : [],
          batch: c.space ? [...db.batchLookup(['P0420'])] : [],
          search: c.space ? db.search('P0420') : [],
          withMake: c.space ? db.getDTC('P1690', 'FORD') : null,
          ofMake: c.space ? db.getManufacturerCodes('FORD', 3) : []
        });
        if (c.space) {
          expect({ point, search: db.search(s), blankCode: db.getDTC(s), blankMake: db.getDTC('P0420', s) })
            .toEqual({ point, search: [], blankCode: null, blankMake: db.getDTC('P0420') });
        }
      }
    });
  });

  it('statistics', () => {
    const want: Record<string, number> = {};
    for (const c of cases.statistics) {
      const { count } = raw
        .prepare(`SELECT COUNT(${c.count}) AS count FROM dtc_definitions WHERE ${c.where} AND locale = 'en'`)
        .get() as { count: number };
      expect(count).toBeGreaterThan(0);
      for (const key of c.typescript) {
        want[key] = count;
      }
    }
    const { manufacturers, ...counts } = db.getStatistics();
    expect(counts).toEqual(want);

    const makes = raw
      .prepare(
        "SELECT manufacturer, COUNT(*) AS count FROM dtc_definitions WHERE manufacturer != 'GENERIC' AND locale = 'en' " +
          'GROUP BY manufacturer'
      )
      .all() as { manufacturer: string; count: number }[];
    expect(manufacturers).toEqual(Object.fromEntries(makes.map(m => [m.manufacturer, m.count])));
  });
});
