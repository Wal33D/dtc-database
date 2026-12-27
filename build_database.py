#!/usr/bin/env python3
"""
DTC Database Builder
Preserves manufacturer-specific definitions

Author: Wal33D
"""

import re
import shutil
import sqlite3
import os
import sys
from pathlib import Path
from collections import defaultdict
from typing import Dict, Set, Any

REPO_ROOT = Path(__file__).resolve().parent
SOURCE_DIR = REPO_ROOT / 'data' / 'source-data'
DB_PATH = REPO_ROOT / 'data' / 'dtc_codes.db'

# Every other place the database file is shipped from. Each one is a byte
# copy of DB_PATH, written by this script so the copies cannot drift apart.
SHIPPED_COPIES = [
    REPO_ROOT / 'android' / 'dtc-database-android' / 'src' / 'main' / 'assets' / 'dtc_codes.db',
]


GENERIC_FILES = ['p_codes', 'b_codes', 'c_codes', 'u_codes']

# Every make a source file may be for: ford_codes.txt holds FORD. A new make has
# to be added here first, so a stray or misnamed file cannot become a make.
# OTHER is the mixed list in other_codes.txt; its codes have no recorded make.
KNOWN_MAKES = {
    'ACURA', 'BMW', 'BUICK', 'CADILLAC', 'CHEVY', 'CHRYSLER', 'DODGE', 'FORD', 'GEO', 'GM', 'GMC',
    'HONDA', 'INFINITI', 'JAGUAR', 'JEEP', 'KIA', 'LEXUS', 'LINCOLN', 'MAZDA', 'MERCEDES', 'MERCURY',
    'MITSUBISHI', 'NISSAN', 'OLDSMOBILE', 'OTHER', 'PLYMOUTH', 'PONTIAC', 'SATURN', 'SUBARU',
    'SUZUKI', 'TOYOTA', 'VOLKSWAGEN',
}

# A DTC is a system letter, a digit from 0 to 3 and three hexadecimal digits
CODE_PATTERN = re.compile(r'[PBCU][0-3][0-9A-F]{3}')

# A code number at the start of a description, not part of a longer word. The
# digit after the letter keeps words such as "Paced" from being read as one.
CODE_AT_START = re.compile(r'[PBCU][0-9][0-9A-F]{3}(?![A-Za-z0-9])', re.IGNORECASE)


class BuildError(Exception):
    """The source files hold something the database must not be built from"""


def is_manufacturer_range(code):
    """True for codes SAE J2012 leaves to each manufacturer to define.

    P1xxx, P3000-P33FF, B1xxx, B2xxx, C1xxx, C2xxx, U1xxx and U2xxx mean
    different things on different makes, so they can never be generic.
    """
    if code[0] == 'P':
        return code[1] == '1' or (code[1] == '3' and code[2] in '0123')
    return code[1] in '12'


def build_database(db_path=DB_PATH, source_dir=SOURCE_DIR, every_file=True):
    """Build database preserving manufacturer context

    Raises BuildError, and leaves any existing database untouched, when a
    source file holds a line that must be fixed by hand first, is not named
    after a known make, or is missing or empty.

    every_file=False builds from the files that are there. It is for tests
    that make up one or two source files, not for a database to ship.
    """

    # Build next to the target and move it into place only when it is complete
    final_path = str(db_path)
    db_path = final_path + '.tmp'
    if os.path.exists(db_path):
        os.remove(db_path)

    conn = sqlite3.connect(db_path)
    try:
        _fill_database(conn, source_dir, every_file)
    except BaseException:
        conn.close()
        os.remove(db_path)
        raise
    conn.close()
    os.replace(db_path, final_path)
    print(f"\nDatabase saved as: {final_path}")


def _fill_database(conn, source_dir, every_file):
    cursor = conn.cursor()

    # Create improved schema
    cursor.execute('''
        CREATE TABLE dtc_definitions (
            code TEXT NOT NULL,
            manufacturer TEXT NOT NULL,
            description TEXT NOT NULL,
            type TEXT NOT NULL,
            locale TEXT NOT NULL DEFAULT 'en',
            is_generic BOOLEAN DEFAULT 0,
            source_file TEXT,
            PRIMARY KEY (code, manufacturer, locale)
        )
    ''')

    # Create indexes for performance
    cursor.execute('CREATE INDEX idx_code ON dtc_definitions(code)')
    cursor.execute('CREATE INDEX idx_manufacturer ON dtc_definitions(manufacturer)')
    cursor.execute('CREATE INDEX idx_generic ON dtc_definitions(is_generic)')
    cursor.execute('CREATE INDEX idx_locale ON dtc_definitions(locale)')
    cursor.execute('CREATE INDEX idx_type ON dtc_definitions(type)')

    # Create view for generic codes (English by default)
    cursor.execute('''
        CREATE VIEW generic_codes AS
        SELECT DISTINCT code, description, type
        FROM dtc_definitions
        WHERE is_generic = 1 AND locale = 'en'
    ''')

    # Create statistics table
    cursor.execute('''
        CREATE TABLE statistics (
            manufacturer TEXT PRIMARY KEY,
            total_codes INTEGER,
            unique_codes INTEGER,
            p_codes INTEGER,
            b_codes INTEGER,
            c_codes INTEGER,
            u_codes INTEGER
        )
    ''')

    source_dir = Path(source_dir)
    total_entries = 0
    errors = []
    files_with_codes: Set[str] = set()
    first_seen: Dict[Any, str] = {}
    manufacturer_stats: Dict[str, Dict[str, Any]] = defaultdict(lambda: {'total': 0, 'unique': set(), 'P': 0, 'B': 0, 'C': 0, 'U': 0})

    # Process each file
    for file_path in sorted(source_dir.glob('*.txt')):
        file_name = file_path.stem

        # Determine manufacturer
        if file_name in GENERIC_FILES:
            manufacturer = 'GENERIC'
            is_generic = True
        else:
            manufacturer = file_name.replace('_codes', '').upper()
            is_generic = False
            if manufacturer not in KNOWN_MAKES or file_name != f'{manufacturer.lower()}_codes':
                errors.append(
                    f"{file_path.name}: not a file of a known make. Name it <make>_codes.txt "
                    f"and list a new make in KNOWN_MAKES")
                continue

        print(f"Processing {manufacturer}...")

        # Read and parse file
        with open(file_path, 'r', encoding='utf-8') as f:
            for line_num, line in enumerate(f, 1):
                line = line.strip()
                if not line:
                    continue

                code, separator, desc = line.partition(' - ')
                code = code.strip().upper()
                desc = desc.strip()

                # A line that is not "CODE - description" is a data error
                if not separator or not CODE_PATTERN.fullmatch(code) or not desc:
                    errors.append(
                        f"{file_path.name} line {line_num}: not a 'CODE - description' line: {line[:60]!r}")
                    continue

                # A description that starts with a code number is a range
                # heading ("P3400 - P34C8", "B3000 - B3000-B3999 Reserved")
                # or a stub, not the meaning of this code
                if CODE_AT_START.match(desc):
                    errors.append(
                        f"{file_path.name} line {line_num}: the description of {code} "
                        f"starts with a code number: {line[:60]!r}")
                    continue

                # Extract code type (P, B, C, or U)
                code_type = code[0]

                if is_generic and is_manufacturer_range(code):
                    errors.append(
                        f"{file_path.name} line {line_num}: {code} is in a "
                        f"manufacturer-controlled range and cannot be generic")
                    continue

                # One code has one definition per manufacturer. Which of two
                # lines is right has to be decided by hand in the source file.
                if (manufacturer, code) in first_seen:
                    errors.append(
                        f"{file_path.name} line {line_num}: {code} is already defined for "
                        f"{manufacturer} at {first_seen[(manufacturer, code)]}")
                    continue
                first_seen[(manufacturer, code)] = f"{file_path.name} line {line_num}"

                # Insert definition
                cursor.execute('''
                    INSERT INTO dtc_definitions
                    (code, manufacturer, description, type, locale, is_generic, source_file)
                    VALUES (?, ?, ?, ?, 'en', ?, ?)
                ''', (code, manufacturer, desc, code_type, is_generic, file_name))

                total_entries += 1
                files_with_codes.add(file_name)

                # Update stats
                manufacturer_stats[manufacturer]['total'] += 1
                manufacturer_stats[manufacturer]['unique'].add(code)
                manufacturer_stats[manufacturer][code[0]] += 1

    if every_file:
        for file_name in GENERIC_FILES + sorted(f'{make.lower()}_codes' for make in KNOWN_MAKES):
            if file_name not in files_with_codes:
                errors.append(f"{file_name}.txt: missing from {source_dir}, or holds no codes")

    if errors:
        raise BuildError('\n'.join(errors))

    # Insert statistics
    for mfr, stats in manufacturer_stats.items():
        cursor.execute('''
            INSERT INTO statistics VALUES (?, ?, ?, ?, ?, ?, ?)
        ''', (mfr, stats['total'], len(stats['unique']),
              stats['P'], stats['B'], stats['C'], stats['U']))

    conn.commit()

    # Print summary
    print(f"\n=== Perfect Database Built ===")
    print(f"Total entries preserved: {total_entries}")

    # Show codes with multiple definitions
    cursor.execute('''
        SELECT code, COUNT(DISTINCT manufacturer) as variants
        FROM dtc_definitions
        GROUP BY code
        HAVING variants > 1
        ORDER BY variants DESC
        LIMIT 10
    ''')

    print("\nTop 10 codes with multiple definitions:")
    for code, count in cursor.fetchall():
        print(f"  {code}: {count} different definitions")

    # Show P1690 as example
    print("\nExample - P1690 definitions:")
    cursor.execute('''
        SELECT manufacturer, description
        FROM dtc_definitions
        WHERE code = 'P1690'
        ORDER BY manufacturer
    ''')

    for mfr, desc in cursor.fetchall():
        print(f"  {mfr:12} : {desc[:60]}...")

    # Overall statistics
    cursor.execute('SELECT COUNT(DISTINCT code) FROM dtc_definitions')
    unique_codes = cursor.fetchone()[0]

    cursor.execute('SELECT COUNT(DISTINCT code) FROM dtc_definitions WHERE is_generic = 1')
    generic_codes = cursor.fetchone()[0]

    print(f"\n=== Statistics ===")
    print(f"Total entries: {total_entries}")
    print(f"Unique codes: {unique_codes}")
    print(f"Generic codes: {generic_codes}")
    print(f"Manufacturer variations: {total_entries - generic_codes}")


def copy_to_shipped_locations(db_path=DB_PATH, copies=SHIPPED_COPIES):
    """Copy the freshly built database over every other shipped copy"""
    for copy_path in copies:
        shutil.copyfile(db_path, copy_path)
        print(f"Copied to: {copy_path}")


if __name__ == '__main__':
    try:
        build_database()
    except BuildError as error:
        print(f"\nBuild failed, database not written:\n{error}", file=sys.stderr)
        sys.exit(1)
    copy_to_shipped_locations()
