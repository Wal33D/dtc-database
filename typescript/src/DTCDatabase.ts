import Database from 'better-sqlite3';
import * as fs from 'fs';
import * as path from 'path';
import { DTC, DTCType, DTCStatistics, DatabaseOptions } from './types';

/** Database row structure */
interface DTCRow {
  code: string;
  description: string;
  type: string;
  manufacturer: string;
  is_generic?: number;
  count?: number;
}

/**
 * Make names an app may pass (a VIN decoder returns "CHEVROLET" and
 * "MERCEDES-BENZ") that differ from the key the database stores.
 * The Python and Java wrappers carry the same table; tests/lookup_cases.json
 * checks that all three resolve the same names.
 */
const MANUFACTURER_ALIASES: Record<string, string> = {
  'CHEVROLET': 'CHEVY',
  'MERCEDES-BENZ': 'MERCEDES',
  'MERCEDES BENZ': 'MERCEDES',
  'VW': 'VOLKSWAGEN'
};

/**
 * True for the control characters up to the space, U+007F to the no-break
 * space U+00A0, the other Unicode spaces, and the byte order mark. Written
 * out, because trim() has a set of its own in every language. All four
 * wrappers carry this set (docs/API.md, "Lookup Rules");
 * tests/lookup_cases.json checks each character.
 */
function isSpace(c: number): boolean {
  return c <= 0x0020
    || (c >= 0x007f && c <= 0x00a0)
    || c === 0x1680
    || (c >= 0x2000 && c <= 0x200a)
    || c === 0x2028 || c === 0x2029 || c === 0x202f || c === 0x205f || c === 0x3000
    || c === 0xfeff;
}

/** The text without the spaces around it; see isSpace for what counts as one. */
function strip(text: string): string {
  let start = 0;
  let end = text.length;
  while (start < end && isSpace(text.charCodeAt(start))) start++;
  while (end > start && isSpace(text.charCodeAt(end - 1))) end--;
  return text.slice(start, end);
}

/** The code as the database stores it; empty for null, which matches no row. */
function normalizeCode(code: string | null | undefined): string {
  return strip(code ?? '').toUpperCase();
}

/**
 * Turn a make name as typed into the key the database stores, or null when
 * no make was given.
 */
function normalizeManufacturer(manufacturer?: string | null): string | null {
  if (manufacturer === undefined || manufacturer === null) return null;
  const cleaned = strip(manufacturer).toUpperCase();
  if (!cleaned) return null;
  return Object.prototype.hasOwnProperty.call(MANUFACTURER_ALIASES, cleaned)
    ? MANUFACTURER_ALIASES[cleaned]
    : cleaned;
}

/**
 * Where the database is when no dbPath is given: the copy shipped inside the
 * npm package (data/ beside dist/), or, when run from the repository, the one
 * in the repository's data/ folder.
 */
function defaultDbPath(): string {
  const packaged = path.join(__dirname, '../data/dtc_codes.db');
  return fs.existsSync(packaged)
    ? packaged
    : path.join(__dirname, '../../data/dtc_codes.db');
}

/**
 * DTC Database - OBD-II Diagnostic Trouble Code Database
 *
 * Provides access to 18,655 diagnostic code definitions including:
 * - 9,341 generic SAE J2012 codes
 * - 9,314 manufacturer-specific definitions
 * - 31 manufacturer brands and a mixed list (OTHER) of codes whose make is not recorded
 *
 * Features:
 * - Fast lookups (<1ms with caching)
 * - Full-text search
 * - Manufacturer-specific lookups
 * - Type-based filtering (P/B/C/U)
 * - Batch operations
 *
 * After close() every lookup throws an Error ("database is closed"),
 * whatever is asked.
 */
export class DTCDatabase {
  private db: Database.Database;
  private cache: Map<string, string>;
  private readonly cacheSize: number;
  private readonly TYPE_NAMES: Record<string, string> = {
    'P': 'Powertrain',
    'B': 'Body',
    'C': 'Chassis',
    'U': 'Network'
  };

  /**
   * Create a new DTC Database instance
   *
   * @param options - Configuration options
   * @param options.dbPath - Path to SQLite database (defaults to the copy shipped with the package)
   * @param options.cacheSize - Maximum cache entries (default: 100)
   * @param options.readOnly - Open database in read-only mode (default: true)
   *   No method writes to the database, so false changes nothing in the file.
   */
  constructor(options: DatabaseOptions = {}) {
    const {
      dbPath = defaultDbPath(),
      cacheSize = 100,
      readOnly = true
    } = options;

    this.cacheSize = cacheSize;
    this.cache = new Map();

    try {
      this.db = new Database(dbPath, { readonly: readOnly, fileMustExist: true });
      // No journal_mode pragma: WAL is stored in the file itself, and a file
      // in WAL mode cannot be read from a folder without write permission.
    } catch (error) {
      throw new Error(`Failed to open database at ${dbPath}: ${error}`);
    }
  }

  /**
   * First thing in every lookup: a cached code, a blank keyword or a limit of
   * 0 needs no query, and would be answered on a closed database.
   */
  private checkOpen(): void {
    if (!this.db.open) throw new Error('database is closed');
  }

  /** Turn a database row into the DTC shape callers get. */
  private toDTC(row: DTCRow): DTC {
    return {
      code: row.code,
      description: row.description,
      type: row.type as DTCType,
      manufacturer: row.manufacturer === 'GENERIC' ? null : row.manufacturer,
      isGeneric: row.manufacturer === 'GENERIC'
    };
  }

  /**
   * Get a DTC by code
   *
   * @param code - The diagnostic code (e.g., "P0420")
   * @param manufacturer - Optional manufacturer name. With one, the lookup
   *   tries that manufacturer's definition first and falls back to the
   *   standard (generic) one. Case does not matter, and the usual make names
   *   are accepted ("CHEVROLET", "MERCEDES-BENZ", "VW"). Without one, only
   *   the standard definition is returned: a code that means different things
   *   on different makes (P1690 has one meaning for Ford and another for GM)
   *   gives null. Use getDefinitions to list every meaning.
   * @returns DTC object or null if not found
   */
  getDTC(code: string | null | undefined, manufacturer?: string | null): DTC | null {
    this.checkOpen();
    const normalizedCode = normalizeCode(code);
    const normalizedManufacturer = normalizeManufacturer(manufacturer);

    if (normalizedManufacturer) {
      const byManufacturer = this.db.prepare(`
        SELECT code, description, type, manufacturer
        FROM dtc_definitions
        WHERE code = ? AND manufacturer = ? AND locale = 'en'
        LIMIT 1
      `).get(normalizedCode, normalizedManufacturer) as DTCRow | undefined;
      if (byManufacturer) return this.toDTC(byManufacturer);
    }

    const generic = this.db.prepare(`
      SELECT code, description, type, manufacturer
      FROM dtc_definitions
      WHERE code = ? AND manufacturer = 'GENERIC' AND locale = 'en'
      LIMIT 1
    `).get(normalizedCode) as DTCRow | undefined;

    return generic ? this.toDTC(generic) : null;
  }

  /**
   * Get every definition of a code: the standard (generic) one first if
   * there is one, then each manufacturer's, in manufacturer order.
   *
   * Use this to show what a manufacturer-specific code means on each make
   * when the vehicle's make is not known.
   *
   * @param code - The diagnostic code
   * @returns Array of DTCs; empty if the code is not in the database
   */
  getDefinitions(code: string | null | undefined): DTC[] {
    this.checkOpen();
    const rows = this.db.prepare(`
      SELECT code, description, type, manufacturer
      FROM dtc_definitions
      WHERE code = ? AND locale = 'en'
      ORDER BY (manufacturer = 'GENERIC') DESC, manufacturer ASC
    `).all(normalizeCode(code)) as DTCRow[];

    return rows.map(row => this.toDTC(row));
  }

  /**
   * Get description for a DTC code
   *
   * @param code - The diagnostic code
   * @param manufacturer - Optional manufacturer name, as for getDTC
   * @returns Description string or null if not found
   */
  getDescription(code: string | null | undefined, manufacturer?: string | null): string | null {
    this.checkOpen();
    const normalizedCode = normalizeCode(code);
    const normalizedManufacturer = normalizeManufacturer(manufacturer);
    // Not joined with a separator: a code or a make may hold any character.
    const cacheKey = JSON.stringify([normalizedCode, normalizedManufacturer]);

    // Check cache first
    if (this.cache.has(cacheKey)) {
      return this.cache.get(cacheKey)!;
    }

    const dtc = this.getDTC(normalizedCode, normalizedManufacturer);
    if (!dtc) return null;

    // Update cache (LRU-style)
    if (this.cache.size >= this.cacheSize) {
      const firstKey = this.cache.keys().next().value as string;
      this.cache.delete(firstKey);
    }
    this.cache.set(cacheKey, dtc.description);

    return dtc.description;
  }

  /**
   * Search DTCs by keyword
   *
   * @param keyword - Search term; surrounding spaces do not matter
   * @param limit - Maximum results (default: 50)
   * @returns Array of matching DTCs; empty for a blank keyword or a limit of
   *   0 or less
   */
  search(keyword: string, limit: number = 50): DTC[] {
    this.checkOpen();
    const cleaned = strip(keyword ?? '');
    if (!cleaned || limit <= 0) return [];

    const stmt = this.db.prepare(`
      SELECT code, description, type, manufacturer
      FROM dtc_definitions
      WHERE (code LIKE ? ESCAPE '\\' OR description LIKE ? ESCAPE '\\') AND locale = 'en'
      ORDER BY is_generic DESC, code ASC, manufacturer ASC
      LIMIT ?
    `);

    // % and _ are wildcards in LIKE; the caller means the characters.
    const searchTerm = `%${cleaned.replace(/[\\%_]/g, '\\$&')}%`;
    const results = stmt.all(searchTerm, searchTerm, limit) as DTCRow[];

    return results.map(row => this.toDTC(row));
  }

  /**
   * Batch lookup of multiple codes
   *
   * @param codes - Array of diagnostic codes; null counts as an empty one
   * @param manufacturer - Optional manufacturer name, as for getDTC
   * @returns Map of code (trimmed, upper case) to description; codes with no
   *   definition, and null, are left out
   */
  batchLookup(
    codes: (string | null | undefined)[] | null | undefined,
    manufacturer?: string | null
  ): Map<string, string> {
    this.checkOpen();
    const results = new Map<string, string>();

    for (const code of codes ?? []) {
      const normalizedCode = normalizeCode(code);
      const description = this.getDescription(normalizedCode, manufacturer);
      if (description) {
        results.set(normalizedCode, description);
      }
    }

    return results;
  }

  /**
   * Get codes by type (P/B/C/U)
   *
   * @param type - Code type ('P', 'B', 'C', or 'U')
   * @param limit - Maximum results (default: 100)
   * @returns Array of DTCs of the specified type
   */
  getByType(type: DTCType, limit: number = 100): DTC[] {
    this.checkOpen();
    if (limit <= 0) return [];

    const stmt = this.db.prepare(`
      SELECT code, description, type, manufacturer
      FROM dtc_definitions
      WHERE type = ? AND locale = 'en'
      ORDER BY is_generic DESC, code ASC, manufacturer ASC
      LIMIT ?
    `);

    const results = stmt.all(type.toUpperCase(), limit) as DTCRow[];

    return results.map(row => this.toDTC(row));
  }

  /**
   * Get manufacturer-specific codes
   *
   * @param manufacturer - Manufacturer name (e.g., "FORD", "BMW"); case does
   *   not matter and the usual make names are accepted
   * @param limit - Maximum results (default: 200)
   * @returns Array of manufacturer-specific DTCs
   */
  getManufacturerCodes(manufacturer: string, limit: number = 200): DTC[] {
    this.checkOpen();
    const normalizedManufacturer = normalizeManufacturer(manufacturer);
    if (!normalizedManufacturer || limit <= 0) return [];

    const stmt = this.db.prepare(`
      SELECT code, description, type, manufacturer
      FROM dtc_definitions
      WHERE manufacturer = ? AND locale = 'en'
      ORDER BY code ASC
      LIMIT ?
    `);

    const results = stmt.all(normalizedManufacturer, limit) as DTCRow[];

    return results.map(row => this.toDTC(row));
  }

  /**
   * Get database statistics
   *
   * @returns Statistics object with counts
   */
  getStatistics(): DTCStatistics {
    this.checkOpen();
    const totalStmt = this.db.prepare(`
      SELECT COUNT(*) as count FROM dtc_definitions WHERE locale = 'en'
    `);
    const genericStmt = this.db.prepare(`
      SELECT COUNT(*) as count FROM dtc_definitions WHERE is_generic = 1 AND locale = 'en'
    `);
    const typeStmt = this.db.prepare(`
      SELECT type, COUNT(*) as count
      FROM dtc_definitions
      WHERE locale = 'en'
      GROUP BY type
    `);
    const mfrStmt = this.db.prepare(`
      SELECT manufacturer, COUNT(*) as count
      FROM dtc_definitions
      WHERE manufacturer != 'GENERIC' AND locale = 'en'
      GROUP BY manufacturer
    `);

    const total = (totalStmt.get() as DTCRow).count!;
    const generic = (genericStmt.get() as DTCRow).count!;
    const typeCounts = typeStmt.all() as DTCRow[];
    const mfrCounts = mfrStmt.all() as DTCRow[];

    const stats: DTCStatistics = {
      totalCodes: total,
      genericCodes: generic,
      manufacturerCodes: total - generic,
      pCodes: 0,
      bCodes: 0,
      cCodes: 0,
      uCodes: 0,
      manufacturers: {}
    };

    for (const row of typeCounts) {
      switch (row.type) {
        case 'P': stats.pCodes = row.count!; break;
        case 'B': stats.bCodes = row.count!; break;
        case 'C': stats.cCodes = row.count!; break;
        case 'U': stats.uCodes = row.count!; break;
      }
    }

    for (const row of mfrCounts) {
      stats.manufacturers[row.manufacturer] = row.count!;
    }

    return stats;
  }

  /**
   * Get type name from code
   *
   * @param type - Type character ('P', 'B', 'C', 'U')
   * @returns Full type name
   */
  getTypeName(type: DTCType): string {
    return this.TYPE_NAMES[type] || 'Unknown';
  }

  /**
   * Clear the description cache
   */
  clearCache(): void {
    this.cache.clear();
  }

  /**
   * Close the database connection. Closing twice does no harm.
   */
  close(): void {
    this.db.close();
  }
}
