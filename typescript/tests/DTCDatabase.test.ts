import Database from 'better-sqlite3';
import { DTCDatabase } from '../src/DTCDatabase';
import * as fs from 'fs';
import * as os from 'os';
import * as path from 'path';

describe('DTCDatabase', () => {
  let db: DTCDatabase;

  beforeAll(() => {
    const dbPath = path.join(__dirname, '../../data/dtc_codes.db');
    db = new DTCDatabase({ dbPath });
  });

  afterAll(() => {
    db.close();
  });

  afterEach(() => {
    jest.restoreAllMocks();
  });

  /** Counts the queries db prepares from now on; an answer from the cache prepares none. */
  const countQueries = (): (() => number) => {
    const { db: connection } = db as unknown as { db: Database.Database };
    const prepare = jest.spyOn(connection, 'prepare');
    return () => prepare.mock.calls.length;
  };

  describe('getDTC', () => {
    it('should retrieve a generic powertrain code', () => {
      const dtc = db.getDTC('P0171');
      expect(dtc).not.toBeNull();
      expect(dtc?.code).toBe('P0171');
      expect(dtc?.type).toBe('P');
      expect(dtc?.description).toContain('System Too Lean');
      expect(dtc?.isGeneric).toBe(true);
    });

    it('should retrieve a generic body code', () => {
      const dtc = db.getDTC('B0001');
      expect(dtc).not.toBeNull();
      expect(dtc?.code).toBe('B0001');
      expect(dtc?.type).toBe('B');
    });

    it('should retrieve a generic chassis code', () => {
      const dtc = db.getDTC('C0035');
      expect(dtc).not.toBeNull();
      expect(dtc?.code).toBe('C0035');
      expect(dtc?.type).toBe('C');
    });

    it('should retrieve a generic network code', () => {
      const dtc = db.getDTC('U0100');
      expect(dtc).not.toBeNull();
      expect(dtc?.code).toBe('U0100');
      expect(dtc?.type).toBe('U');
    });

    it('should handle case-insensitive codes', () => {
      const upper = db.getDTC('P0420');
      const lower = db.getDTC('p0420');
      expect(upper).toEqual(lower);
    });

    it('should return null for non-existent codes', () => {
      const dtc = db.getDTC('P9999');
      expect(dtc).toBeNull();
    });
  });

  describe('getDescription', () => {
    it('should retrieve description for a code', () => {
      const desc = db.getDescription('P0300');
      expect(desc).not.toBeNull();
      expect(desc).toContain('Random');
    });

    it('should cache descriptions', () => {
      db.clearCache();
      const queries = countQueries();
      const desc1 = db.getDescription('P0420');
      expect(queries()).toBe(1);
      const desc2 = db.getDescription(' p0420 ');
      expect(queries()).toBe(1);
      expect(desc2).toBe(desc1);
    });

    it('should cache no more than cacheSize descriptions', () => {
      const small = new DTCDatabase({ dbPath: path.join(__dirname, '../../data/dtc_codes.db'), cacheSize: 3 });
      try {
        const { cache } = small as unknown as { cache: Map<string, string> };
        for (const code of ['P0420', 'P0300', 'P0171', 'C0035', 'U0100']) {
          expect(small.getDescription(code)).not.toBeNull();
        }
        expect([...cache.keys()].map(key => JSON.parse(key)[0])).toEqual(['P0171', 'C0035', 'U0100']);
      } finally {
        small.close();
      }
    });

    it('should return null for invalid codes', () => {
      const desc = db.getDescription('INVALID');
      expect(desc).toBeNull();
    });
  });

  describe('search', () => {
    it('should find codes by keyword', () => {
      const results = db.search('oxygen', 10);
      expect(results.length).toBeGreaterThan(0);
      expect(results[0].description.toLowerCase()).toContain('oxygen');
    });

    it('should find codes by code pattern', () => {
      const results = db.search('P04', 10);
      expect(results.length).toBeGreaterThan(0);
      expect(results[0].code).toMatch(/^P04/);
    });

    it('should respect limit parameter', () => {
      const results = db.search('sensor', 5);
      expect(results).toHaveLength(5);
      expect(db.search('sensor', 6).slice(0, 5)).toEqual(results);
    });

    it('should return empty array for no matches', () => {
      const results = db.search('xyzabc123notfound');
      expect(results).toEqual([]);
    });
  });

  describe('batchLookup', () => {
    it('should retrieve multiple codes', () => {
      const codes = ['P0420', 'P0300', 'P0171'];
      const results = db.batchLookup(codes);
      expect(results.size).toBe(3);
      expect(results.get('P0420')).toBeDefined();
      expect(results.get('P0300')).toBeDefined();
      expect(results.get('P0171')).toBeDefined();
    });

    it('should skip invalid codes', () => {
      const codes = ['P0420', 'INVALID', 'P0300'];
      const results = db.batchLookup(codes);
      expect(results.size).toBe(2);
      expect(results.has('INVALID')).toBe(false);
    });
  });

  describe('getByType', () => {
    it('should retrieve powertrain codes', () => {
      const codes = db.getByType('P', 10);
      expect(codes.length).toBeGreaterThan(0);
      codes.forEach(dtc => {
        expect(dtc.type).toBe('P');
      });
    });

    it('should retrieve body codes', () => {
      const codes = db.getByType('B', 10);
      expect(codes.length).toBeGreaterThan(0);
      codes.forEach(dtc => {
        expect(dtc.type).toBe('B');
      });
    });

    it('should retrieve chassis codes', () => {
      const codes = db.getByType('C', 10);
      expect(codes.length).toBeGreaterThan(0);
      codes.forEach(dtc => {
        expect(dtc.type).toBe('C');
      });
    });

    it('should retrieve network codes', () => {
      const codes = db.getByType('U', 10);
      expect(codes.length).toBeGreaterThan(0);
      codes.forEach(dtc => {
        expect(dtc.type).toBe('U');
      });
    });
  });

  describe('getManufacturerCodes', () => {
    it('should retrieve Ford codes', () => {
      const codes = db.getManufacturerCodes('FORD', 10);
      expect(codes.length).toBeGreaterThan(0);
      codes.forEach(dtc => {
        expect(dtc.manufacturer).toBe('FORD');
        expect(dtc.isGeneric).toBe(false);
      });
    });

    it('should retrieve BMW codes', () => {
      const codes = db.getManufacturerCodes('BMW', 10);
      expect(codes.length).toBeGreaterThan(0);
      codes.forEach(dtc => {
        expect(dtc.manufacturer).toBe('BMW');
      });
    });
  });

  describe('getStatistics', () => {
    it('should return database statistics', () => {
      const stats = db.getStatistics();
      expect(stats.totalCodes).toBeGreaterThan(0);
      expect(stats.genericCodes).toBeGreaterThan(0);
      expect(stats.manufacturerCodes).toBeGreaterThan(0);
      expect(stats.pCodes).toBeGreaterThan(0);
      expect(stats.bCodes).toBeGreaterThan(0);
      expect(stats.cCodes).toBeGreaterThan(0);
      expect(stats.uCodes).toBeGreaterThan(0);
      expect(Object.keys(stats.manufacturers).length).toBeGreaterThan(0);
    });
  });

  describe('getTypeName', () => {
    it('should return correct type names', () => {
      expect(db.getTypeName('P')).toBe('Powertrain');
      expect(db.getTypeName('B')).toBe('Body');
      expect(db.getTypeName('C')).toBe('Chassis');
      expect(db.getTypeName('U')).toBe('Network');
    });
  });

  describe('clearCache', () => {
    it('should clear the cache', () => {
      const before = db.getDescription('P0420'); // Populate cache
      db.clearCache();
      const queries = countQueries();
      // The answer is the same, but it has to come from the database again.
      expect(db.getDescription('P0420')).toBe(before);
      expect(queries()).toBe(1);
    });
  });

  describe('close', () => {
    let closed: DTCDatabase;

    beforeAll(() => {
      closed = new DTCDatabase({ dbPath: path.join(__dirname, '../../data/dtc_codes.db') });
      expect(closed.getDescription('P0420')).not.toBeNull(); // now in the cache
      closed.close();
      closed.close(); // twice does no harm
    });

    it.each<[string, () => unknown]>([
      ['getDescription, cached code', () => closed.getDescription('P0420')],
      ['getDescription, other code', () => closed.getDescription('P0300')],
      ['getDescription, no code', () => closed.getDescription(null)],
      ['getDTC', () => closed.getDTC('P0420')],
      ['getDefinitions', () => closed.getDefinitions('P0420')],
      ['batchLookup, cached code', () => closed.batchLookup(['P0420'])],
      ['batchLookup, no codes', () => closed.batchLookup([])],
      ['search', () => closed.search('oxygen')],
      ['search, blank keyword', () => closed.search(' ')],
      ['search, limit of 0', () => closed.search('oxygen', 0)],
      ['getByType', () => closed.getByType('P')],
      ['getByType, limit of 0', () => closed.getByType('P', 0)],
      ['getManufacturerCodes', () => closed.getManufacturerCodes('FORD')],
      ['getManufacturerCodes, blank make', () => closed.getManufacturerCodes(' ')],
      ['getManufacturerCodes, limit of 0', () => closed.getManufacturerCodes('FORD', 0)],
      ['getStatistics', () => closed.getStatistics()]
    ])('should make every lookup throw: %s', (_name, lookup) => {
      expect(lookup).toThrow(new Error('database is closed'));
    });
  });

  describe('readOnly: false', () => {
    const shipped = path.join(__dirname, '../../data/dtc_codes.db');
    let folder: string;
    let dbPath: string;

    beforeEach(() => {
      folder = fs.mkdtempSync(path.join(os.tmpdir(), 'dtc-readonly-'));
      dbPath = path.join(folder, 'dtc_codes.db');
      fs.copyFileSync(shipped, dbPath);
      fs.chmodSync(dbPath, 0o644);

      const writable = new DTCDatabase({ dbPath, readOnly: false });
      expect(writable.getDescription('P0420')).toBe(db.getDescription('P0420'));
      writable.close();
    });

    afterEach(() => {
      fs.chmodSync(folder, 0o755);
      fs.rmSync(folder, { recursive: true, force: true });
    });

    it('should leave the database file as it was', () => {
      expect(fs.readFileSync(dbPath).equals(fs.readFileSync(shipped))).toBe(true);
      expect(fs.readdirSync(folder)).toEqual(['dtc_codes.db']);
    });

    it('should leave a file that opens from a folder without write permission', () => {
      fs.chmodSync(folder, 0o555);
      const again = new DTCDatabase({ dbPath });
      try {
        expect(again.getDescription('P0420')).toBe(db.getDescription('P0420'));
      } finally {
        again.close();
      }
    });
  });
});
