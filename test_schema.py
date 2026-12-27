#!/usr/bin/env python3
"""
Test script to verify dtc_codes.db schema and functionality
Tests the new schema with type and locale columns
"""

import contextlib
import io
import os
import re
import shutil
import sqlite3
import sys
import tempfile

import build_database

DB_PATH = 'data/dtc_codes.db'

# Makes that share one manufacturer's code list. Makes not named here stand alone.
BRAND_FAMILIES = {
    'GM': ['GM', 'GMC', 'BUICK', 'CADILLAC', 'CHEVY', 'GEO', 'OLDSMOBILE', 'PONTIAC', 'SATURN'],
    'CHRYSLER': ['CHRYSLER', 'DODGE', 'JEEP', 'PLYMOUTH'],
    'FORD': ['FORD', 'LINCOLN', 'MERCURY'],
    'HONDA': ['HONDA', 'ACURA'],
    'NISSAN': ['NISSAN', 'INFINITI'],
    'TOYOTA': ['TOYOTA', 'LEXUS'],
}

# OTHER is a mixed list with no make of its own, so it is not compared.
UNBRANDED = {'GENERIC', 'OTHER'}

# A make may share a few definitions with an unrelated make (Nissan and Mazda
# share 27%). Much more means the list was copied from the wrong brand.
MAX_SHARED_WITH_OTHER_FAMILY = 0.35

# Makes of one family carry the same codes. A row on a code that none of the
# sister makes define, worded as another manufacturer words it, came from that
# manufacturer's list. One or two can be chance (Toyota and Suzuki word P1895
# alike); more is a pasted block (Plymouth once held 21 GM rows, P1404 to P1460).
MAX_ROWS_FROM_OTHER_FAMILY = 2


# A code with a generic definition means the same on every make. These are the
# only make rows allowed on such a code: each one was read and is the make's
# own wording of the generic definition. Anything else (a list of possible
# causes, repair advice) would replace the real definition for that make.
REVIEWED_GENERIC_OVERRIDES = {
    ('BUICK', 'P0171'),   # System Lean Bank 1
    ('CHEVY', 'P0342'),   # Camshaft Position Sensor A Bank 1 Low Input
    ('DODGE', 'P0138'),   # HO2S12 High Voltage
    ('DODGE', 'P0442'),   # Medium EVAP Leak
    ('DODGE', 'P0455'),   # Large EVAP Leak
    ('DODGE', 'P0601'),   # Internal PCM Controller Failure
}

# Misspelled and run-together words the source lists once held. A keyword search
# for the right word missed every one of these rows.
MISSPELLED_WORDS = [
    'Acutator', 'Airintake', 'AlternativeFuel', 'Auxillary', 'BCircuit', 'CircuitRange', 'Contol',
    'Coolair', 'Coolilng', 'Cyllinder', 'Devise', 'Dirver', 'Exceedence', 'Failied', 'Gound',
    'Immobilzed', 'Insufficent', 'Intermitttent', 'InternalTemperature', 'Mangement', 'Maniforld',
    'MasterModule', 'Perfomance', 'Performace', 'Postion', 'Rage', 'Refernce', 'RightRear', 'Swtich',
    'Temerature', 'Thermister', 'Unregestered', 'Voltag',
]

# Every place that quotes a count from the database: (pattern, which count).
# The pattern's one group is the number as written there.
ANDROID_WRAPPER = 'android/dtc-database-android/src/main/java/com/dtcdatabase/DTCDatabase.java'
QUOTED_COUNTS = {
    'README.md': [
        (r'\| Total code definitions \(rows\) \| ([\d,]+) \|', 'total'),
        (r'\| Unique DTC codes \| ([\d,]+) \|', 'unique'),
        (r'\| Generic OBD-II definitions \| ([\d,]+) \|', 'generic'),
        (r'\| Manufacturer-specific definitions \| ([\d,]+) \|', 'specific'),
        (r'\| Manufacturers \| ([\d,]+) \|', 'makes'),
        (r'\| Definitions in the mixed list `OTHER` \| ([\d,]+) \|', 'OTHER'),
        (r'those of ([\d,]+) makes and of one mixed list', 'makes'),
        (r'\| Powertrain \(`P`\) \| ([\d,]+) \|', 'P'),
        (r'\| Body \(`B`\) \| ([\d,]+) \|', 'B'),
        (r'\| Chassis \(`C`\) \| ([\d,]+) \|', 'C'),
        (r'\| Network \(`U`\) \| ([\d,]+) \|', 'U'),
        (r'# (\d+) source text files', 'source_files'),
    ],
    'typescript/README.md': [
        (r'- Total definitions: `([\d,]+)`', 'total'),
        (r'- Generic definitions: `([\d,]+)`', 'generic'),
        (r'- Manufacturer-specific definitions: `([\d,]+)`', 'specific'),
        (r'- Manufacturers: `([\d,]+)`, and a mixed list', 'makes'),
        (r'stored as `OTHER` with `([\d,]+)` definitions', 'OTHER'),
        (r'\btotalCodes: (\d+)', 'total'),
        (r'\bgenericCodes: (\d+)', 'generic'),
        (r'\bmanufacturerCodes: (\d+)', 'specific'),
        (r'\bpCodes: (\d+)', 'P'),
        (r'\bbCodes: (\d+)', 'B'),
        (r'\bcCodes: (\d+)', 'C'),
        (r'\buCodes: (\d+)', 'U'),
        (r'\bFORD: (\d+)', 'FORD'),
        (r'\bBMW: (\d+)', 'BMW'),
    ],
    'typescript/package.json': [
        (r'database with ([\d,]+) definitions', 'total'),
    ],
    'typescript/src/DTCDatabase.ts': [
        (r'access to ([\d,]+) diagnostic code definitions', 'total'),
        (r'- ([\d,]+) generic SAE J2012 codes', 'generic'),
        (r'- ([\d,]+) manufacturer-specific definitions', 'specific'),
        (r'- ([\d,]+) manufacturer brands and a mixed list \(OTHER\)', 'makes'),
    ],
    'typescript/src/index.ts': [
        (r'([\d,]+) code definitions from SAE J2012', 'total'),
    ],
    ANDROID_WRAPPER: [
        (r'access to ([\d,]+) OBD-II diagnostic code definitions', 'total'),
        (r'- ([\d,]+) generic OBD-II codes', 'generic'),
        (r'- ([\d,]+) manufacturer-specific definitions across', 'specific'),
        (r'definitions across ([\d,]+) manufacturers\n \*   and a mixed list \(OTHER\)', 'makes'),
    ],
    'docs/API.md': [
        (r'holds ([\d,]+) makes and a mixed list', 'makes'),
        (r'`OTHER` and has ([\d,]+) definitions', 'OTHER'),
        (r'([\d,]+) codes are in no other list', 'other_only'),
        (r'\["manufacturers"\]` is ([\d,]+), for', 'manufacturer_keys'),
        (r'is [\d,]+, for ([\d,]+) makes and this list', 'makes'),
    ],
    # Only the newest entry: older entries give the counts of their own date.
    'docs/RELEASE_NOTES.md': [
        (r'total definitions: `([\d,]+)` \(was', 'total'),
        (r'unique codes: `([\d,]+)` \(was', 'unique'),
        (r'generic: `([\d,]+)` \(was', 'generic'),
        (r'manufacturer-specific definitions: `([\d,]+)` \(was', 'specific'),
        (r'manufacturers excluding `GENERIC`: `([\d,]+)` \(was', 'manufacturer_keys'),
        (r'Powertrain `([\d,]+)`', 'P'),
        (r'Body `([\d,]+)`', 'B'),
        (r'Chassis `([\d,]+)`', 'C'),
        (r'Network `([\d,]+)`', 'U'),
    ],
}


def read_rows(db_path):
    """All definition and statistics rows of a database file, in a fixed order"""
    conn = sqlite3.connect(db_path)
    try:
        definitions = conn.execute("""
            SELECT code, manufacturer, description, type, locale, is_generic, source_file
            FROM dtc_definitions
            ORDER BY code, manufacturer, locale
        """).fetchall()
        statistics = conn.execute("SELECT * FROM statistics ORDER BY manufacturer").fetchall()
        return definitions + statistics
    finally:
        conn.close()


def test_shipped_copies():
    """Every shipped database file is the one build_database.py makes from data/source-data"""
    print("\n=== Testing Shipped Database Copies ===\n")

    print("Test 6: Checking the database matches a fresh build from the source files...")
    with tempfile.TemporaryDirectory() as tmp:
        fresh_path = os.path.join(tmp, 'dtc_codes.db')
        try:
            with contextlib.redirect_stdout(io.StringIO()):
                build_database.build_database(db_path=fresh_path)
        except build_database.BuildError as error:
            print(f"  ✗ FAIL: the source files do not build:\n{error}")
            return False
        fresh = read_rows(fresh_path)
    shipped = read_rows(DB_PATH)
    if shipped != fresh:
        changed = set(shipped) ^ set(fresh)
        print(f"  ✗ FAIL: {DB_PATH} differs from a fresh build in {len(changed)} rows, "
              f"e.g. {sorted(changed)[:3]}. Run python3 build_database.py")
        return False
    print(f"  ✓ PASS: {DB_PATH} matches the source files ({len(shipped)} rows with statistics)")

    print("\nTest 7: Checking every shipped copy is the same file...")
    with open(DB_PATH, 'rb') as f:
        main_bytes = f.read()
    for copy_path in build_database.SHIPPED_COPIES:
        with open(copy_path, 'rb') as f:
            if f.read() != main_bytes:
                print(f"  ✗ FAIL: {copy_path} is not a copy of {DB_PATH}. Run python3 build_database.py")
                return False
    print(f"  ✓ PASS: {len(build_database.SHIPPED_COPIES)} other shipped copy is identical to {DB_PATH}")
    return True


def test_brand_families():
    """No make carries the code list of a make from another manufacturer"""
    print("\n=== Testing Brand Lists ===\n")
    print("Test 8: Checking no make holds another manufacturer's definitions...")

    conn = sqlite3.connect(DB_PATH)
    definitions = {}
    for manufacturer, code, description in conn.execute(
            "SELECT manufacturer, code, description FROM dtc_definitions"):
        if manufacturer not in UNBRANDED:
            definitions.setdefault(manufacturer, set()).add((code, description))
    conn.close()

    family_of = {make: family for family, makes in BRAND_FAMILIES.items() for make in makes}
    for make in family_of:
        if make not in definitions:
            print(f"  ✗ FAIL: {make} has no definitions")
            return False

    failures = []
    for make, rows in sorted(definitions.items()):
        for other, other_rows in sorted(definitions.items()):
            if make == other or family_of.get(make, make) == family_of.get(other, other):
                continue
            shared = len(rows & other_rows)
            if rows == other_rows or shared >= MAX_SHARED_WITH_OTHER_FAMILY * len(rows):
                failures.append(f"{make} shares {shared} of its {len(rows)} definitions with {other}")
    if failures:
        for failure in failures:
            print(f"  ✗ FAIL: {failure}")
        return False
    print(f"  ✓ PASS: {len(definitions)} makes checked, none holds another manufacturer's list")

    print("\nTest 15: Checking no make holds a block of another manufacturer's rows...")
    failures = rows_from_other_families(definitions, family_of)
    if failures:
        for failure in failures:
            print(f"  ✗ FAIL: {failure}")
        return False
    print("  ✓ PASS: no make has more than "
          f"{MAX_ROWS_FROM_OTHER_FAMILY} rows only another manufacturer also has")
    return True


def plain(description):
    """A description without case or punctuation: 'AIR (System)' reads as 'AIR System'"""
    return re.sub(r'[^a-z0-9]+', ' ', description.lower()).strip()


def rows_from_other_families(definitions, family_of):
    """Makes holding rows that none of their sister makes have and another manufacturer does

    definitions maps each make to its set of (code, description) rows. Returns
    one line per make and other manufacturer over MAX_ROWS_FROM_OTHER_FAMILY.
    """
    worded = {make: {(code, plain(description)) for code, description in rows}
              for make, rows in definitions.items()}
    failures = []
    for make, rows in sorted(worded.items()):
        family = family_of.get(make, make)
        sister_codes = {code for other, other_rows in worded.items()
                        if other != make and family_of.get(other, other) == family
                        for code, _ in other_rows}
        if not sister_codes:
            continue  # a make that stands alone has nothing to be compared with
        own = {row for row in rows if row[0] not in sister_codes}
        taken = {}
        for other, other_rows in worded.items():
            other_family = family_of.get(other, other)
            if other_family != family:
                taken.setdefault(other_family, set()).update(code for code, _ in own & other_rows)
        for other_family, codes in sorted(taken.items()):
            if len(codes) > MAX_ROWS_FROM_OTHER_FAMILY:
                failures.append(
                    f"{make} has {len(codes)} rows that no other {family} make has and "
                    f"{other_family} does: {', '.join(sorted(codes))}")
    return failures


def test_descriptions():
    """Every description is text about the fault, not a stub or a range heading"""
    print("\n=== Testing Descriptions ===\n")
    print("Test 9: Checking no description starts with a code number...")

    conn = sqlite3.connect(DB_PATH)
    stubs = [(code, manufacturer, description)
             for code, manufacturer, description in conn.execute(
                 "SELECT code, manufacturer, description FROM dtc_definitions ORDER BY code, manufacturer")
             if build_database.CODE_AT_START.match(description.strip())]
    conn.close()
    if stubs:
        for code, manufacturer, description in stubs:
            print(f"  ✗ FAIL: {manufacturer} {code} is described as '{description}'")
        return False
    print("  ✓ PASS: No description is a code number or a range of them")

    print("\nTest 9b: Checking the builder refuses a range heading read as a code...")
    # Lines the source lists once held: the first two put "P1684" and "P34C8"
    # in place of the real P1682 and P3400, the third described B3000 as a range.
    for heading in ['P1682 - P1684', 'P3400 - P34C8', 'B3000 - B3000-B3999 ISO/SAE Reserved',
                    'P3400 - p34c8', 'B3000 - B3000 to B3999']:
        error = build_from_lines({'p_codes.txt': ['P0300 - Random/Multiple Cylinder Misfire Detected', heading]})
        if error is None or 'line 2' not in error or 'starts with a code number' not in error:
            print(f"  ✗ FAIL: build_database.py accepted the heading {heading!r} ({error})")
            return False
    for line in ['P0010 - A Camshaft Position Actuator Circuit Bank 1', 'P0562 - Battery Voltage Low',
                 'C0035 - Component Fault', 'U0100 - Paced Injection Fault', 'B0001 - P0300s Stored']:
        error = build_from_lines({'p_codes.txt': [line]})
        if error is not None:
            print(f"  ✗ FAIL: build_database.py refused {line!r}: {error}")
            return False
    print("  ✓ PASS: The build fails on a description that starts with a code number")
    return True


def spelling_problems(rows):
    """The (code, manufacturer, description) rows with a listed misspelling or a character outside ASCII

    Curly quotes and long dashes look like the plain ones, and a keyword typed
    on a keyboard does not find them.
    """
    wrong = re.compile(r'\b(' + '|'.join(MISSPELLED_WORDS) + r')\b|[^\x00-\x7f]', re.IGNORECASE)
    return [row for row in rows if wrong.search(row[2])]


def test_spelling():
    """A keyword search finds every row about its keyword"""
    print("\n=== Testing Spelling ===\n")
    print("Test 18: Checking no description holds a known misspelling or a character outside ASCII...")

    # The check itself: whole words only, in any case
    for text, wrong in (('Engine COOLILNG System', True), ('Sensor \u201cA\u201d Circuit', True),
                        ('Not Detected \u2013 Mechanical', True), ('Not Detected - Mechanical', False),
                        ('Tachometer Circuit High Voltage', False), ('Coverage "A" Range', False)):
        if bool(spelling_problems([('P0001', 'GENERIC', text)])) != wrong:
            print(f"  ✗ FAIL: the check reads {text!r} wrongly")
            return False

    conn = sqlite3.connect(DB_PATH)
    rows = conn.execute(
        "SELECT code, manufacturer, description FROM dtc_definitions ORDER BY code, manufacturer").fetchall()
    conn.close()
    problems = spelling_problems(rows)
    if problems:
        print(f"  ✗ FAIL: {len(problems)} descriptions are misspelled or hold a character outside ASCII")
        for code, manufacturer, description in problems[:5]:
            print(f"    {manufacturer} {code}: '{description}'")
        return False
    print(f"  ✓ PASS: none of {len(MISSPELLED_WORDS)} known misspellings and only ASCII in {len(rows):,} rows")
    return True


def build_from_lines(files):
    """Run the builder on made-up source files; return the error text, or None if it built"""
    with tempfile.TemporaryDirectory() as tmp:
        source_dir = os.path.join(tmp, 'source-data')
        os.mkdir(source_dir)
        for name, lines in files.items():
            with open(os.path.join(source_dir, name), 'w', encoding='utf-8') as f:
                f.write('\n'.join(lines) + '\n')
        db_path = os.path.join(tmp, 'dtc_codes.db')
        try:
            with contextlib.redirect_stdout(io.StringIO()):
                build_database.build_database(db_path=db_path, source_dir=source_dir, every_file=False)
        except build_database.BuildError as error:
            if os.path.exists(db_path):
                return "a database was written despite the error"
            return str(error)
        return None


def test_generic_ranges():
    """Only codes SAE defines for every make are generic"""
    print("\n=== Testing Generic Code Ranges ===\n")
    print("Test 10: Checking no manufacturer-controlled code is generic...")

    conn = sqlite3.connect(DB_PATH)
    rows = conn.execute(
        "SELECT code, manufacturer, is_generic FROM dtc_definitions ORDER BY code, manufacturer").fetchall()
    conn.close()

    wrong_range = [code for code, manufacturer, is_generic in rows
                   if (manufacturer == 'GENERIC' or is_generic) and build_database.is_manufacturer_range(code)]
    if wrong_range:
        print(f"  ✗ FAIL: {len(wrong_range)} generic rows are in manufacturer-controlled ranges "
              f"(P1, P30-P33, B1, B2, C1, C2, U1, U2), e.g. {wrong_range[:5]}")
        return False
    print("  ✓ PASS: Generic rows are only P0, P2, P34-P3F, B0, B3, C0, C3, U0, U3")

    mismatched = [(code, manufacturer) for code, manufacturer, is_generic in rows
                  if bool(is_generic) != (manufacturer == 'GENERIC')]
    if mismatched:
        print(f"  ✗ FAIL: is_generic disagrees with the manufacturer on {len(mismatched)} rows, "
              f"e.g. {mismatched[:5]}")
        return False
    print("  ✓ PASS: is_generic is set on GENERIC rows and only on them")

    print("\nTest 11: Checking the builder refuses a manufacturer-controlled code in a generic file...")
    for code in ['P1259', 'P3000', 'B1317', 'B2000', 'C1100', 'C2000', 'U1000', 'U2000']:
        error = build_from_lines({'p_codes.txt': ['P0300 - Random/Multiple Cylinder Misfire Detected',
                                                  f'{code} - Some Make Definition']})
        if error is None or code not in error:
            print(f"  ✗ FAIL: build_database.py accepted {code} as generic ({error})")
            return False
    for code in ['P0300', 'P2A00', 'P3400', 'B0001', 'B3000', 'C0035', 'C3000', 'U0100', 'U3000']:
        error = build_from_lines({'p_codes.txt': [f'{code} - Some Generic Definition']})
        if error is not None:
            print(f"  ✗ FAIL: build_database.py refused generic {code}: {error}")
            return False
    print("  ✓ PASS: The build fails on P1, P30-P33, B1, B2, C1, C2, U1, U2 in a generic file")
    return True


def test_generic_overrides():
    """A make row never replaces a generic definition unless it was reviewed"""
    print("\n=== Testing Generic Definitions Per Make ===\n")
    print("Test 12: Checking no make row replaces a generic definition unreviewed...")

    conn = sqlite3.connect(DB_PATH)
    overrides = conn.execute("""
        SELECT d.manufacturer, d.code, d.description, g.description
        FROM dtc_definitions d
        JOIN dtc_definitions g
          ON g.code = d.code AND g.locale = d.locale AND g.manufacturer = 'GENERIC'
        WHERE d.manufacturer != 'GENERIC'
        ORDER BY d.manufacturer, d.code
    """).fetchall()
    conn.close()

    unreviewed = [row for row in overrides if (row[0], row[1]) not in REVIEWED_GENERIC_OVERRIDES]
    if unreviewed:
        makes = sorted({row[0] for row in unreviewed})
        print(f"  ✗ FAIL: {len(unreviewed)} make rows replace a generic definition (makes: {', '.join(makes)})")
        for manufacturer, code, description, generic in unreviewed[:5]:
            print(f"    {manufacturer} {code}: '{description[:60]}' replaces '{generic[:60]}'")
        return False
    print(f"  ✓ PASS: {len(overrides)} make rows sit on a generic code, all reviewed")

    print("\nTest 13: Checking the builder refuses a line it cannot read...")
    for bad_line in ['PP2002 - Diesel Particulate Filter', 'P0G00 - Not A Hex Code', 'P0300', 'P0300 - ',
                     'X0300 - Unknown System Letter', 'P030 - Code Too Short',
                     'P4123 - Second Digit Above 3', 'P9123 - Second Digit Above 3', 'BAAAA - Second Digit A Letter']:
        error = build_from_lines({'ford_codes.txt': ['P1690 - Some Ford Definition', bad_line]})
        if error is None or 'line 2' not in error:
            print(f"  ✗ FAIL: build_database.py accepted the line {bad_line!r} ({error})")
            return False
    for line in ['P0ABC - Hex Digits', 'P1FFF - Hex Digits', 'B2A00 - Third Digit', 'U3FFF - Highest Code']:
        error = build_from_lines({'ford_codes.txt': [line]})
        if error is not None:
            print(f"  ✗ FAIL: build_database.py refused {line!r}: {error}")
            return False
    print("  ✓ PASS: The build fails on a line that is not 'CODE - description'")
    return True


def test_file_names():
    """A source file belongs to a known make, or the build stops"""
    print("\n=== Testing Source File Names ===\n")
    print("Test 19: Checking the builder refuses a file that is not named after a known make...")

    line = 'P1690 - Some Make Definition'
    for name in ['notes.txt', 'frod_codes.txt', 'ford.txt', 'ford_codes_codes.txt', 'ford_codes_old.txt',
                 'Ford_codes.txt', '_codes.txt', 'generic_codes.txt']:
        error = build_from_lines({'honda_codes.txt': [line], name: [line]})
        if error is None or name not in error or 'known make' not in error:
            print(f"  ✗ FAIL: build_database.py made a manufacturer out of {name} ({error})")
            return False
    for name in ['ford_codes.txt', 'other_codes.txt']:
        error = build_from_lines({name: [line]})
        if error is not None:
            print(f"  ✗ FAIL: build_database.py refused {name}: {error}")
            return False
    print("  ✓ PASS: The build fails on a file name that is not <make>_codes.txt of a known make")
    return True


def test_missing_files():
    """Every known make has a source file with codes in it, or the build stops"""
    print("\n=== Testing Missing Source Files ===\n")
    print("Test 21: Checking the builder refuses a source folder with a file missing or empty...")

    def rename(name, new_name):
        return lambda folder: os.rename(os.path.join(folder, name), os.path.join(folder, new_name))

    def write(name, text):
        def change(folder):
            with open(os.path.join(folder, name), 'w', encoding='utf-8') as f:
                f.write(text)
        return change

    cases = [
        ('a make file is missing', lambda folder: os.remove(os.path.join(folder, 'ford_codes.txt')), ['ford_codes.txt']),
        ('a generic file is missing', lambda folder: os.remove(os.path.join(folder, 'u_codes.txt')), ['u_codes.txt']),
        ('the ending is in upper case', rename('ford_codes.txt', 'ford_codes.TXT'), ['ford_codes.txt']),
        ('the ending is .text', rename('ford_codes.txt', 'ford_codes.text'), ['ford_codes.txt']),
        ('a file is empty', write('kia_codes.txt', ''), ['kia_codes.txt']),
        ('a file holds blank lines only', write('b_codes.txt', '\n  \n'), ['b_codes.txt']),
        ('there is no source folder', shutil.rmtree, ['p_codes.txt', 'ford_codes.txt', 'volkswagen_codes.txt']),
    ]
    for name, change, named in cases:
        with tempfile.TemporaryDirectory() as tmp:
            source_dir = os.path.join(tmp, 'source-data')
            shutil.copytree(str(build_database.SOURCE_DIR), source_dir)
            change(source_dir)
            db_path = os.path.join(tmp, 'dtc_codes.db')
            with open(db_path, 'wb') as f:
                f.write(b'the database before')
            error = None
            try:
                with contextlib.redirect_stdout(io.StringIO()):
                    build_database.build_database(db_path=db_path, source_dir=source_dir)
            except build_database.BuildError as raised:
                error = str(raised)
            if error is None or any(f'{file_name}: missing' not in error for file_name in named):
                print(f"  ✗ FAIL: build_database.py built although {name} ({error})")
                return False
            with open(db_path, 'rb') as f:
                if f.read() != b'the database before':
                    print(f"  ✗ FAIL: the database was replaced although {name}")
                    return False
    print("  ✓ PASS: The build fails when a known make or a generic list has no codes, and replaces nothing")
    return True


def test_duplicates():
    """A code listed twice for one make stops the build"""
    print("\n=== Testing Duplicate Codes ===\n")
    print("Test 14: Checking the builder refuses a code defined twice for one make...")

    stuck_open = 'P1519 - Intake Manifold Runner Control Stuck Open'
    stuck_closed = 'P1519 - Intake Manifold Runner Control Fault Stuck Closed'
    cases = {
        'two meanings in a make file': {'ford_codes.txt': [stuck_open, stuck_closed]},
        'the same line twice': {'ford_codes.txt': [stuck_open, stuck_open]},
        'lower and upper case': {'ford_codes.txt': [stuck_open, stuck_closed.lower()]},
        'two generic files': {'p_codes.txt': ['P0300 - Random/Multiple Cylinder Misfire Detected'],
                              'u_codes.txt': ['P0300 - Misfire']},
    }
    for name, files in cases.items():
        error = build_from_lines(files)
        if error is None or 'already defined' not in error:
            print(f"  ✗ FAIL: build_database.py accepted a duplicate ({name}): {error}")
            return False
    error = build_from_lines({'ford_codes.txt': [stuck_closed], 'honda_codes.txt': ['P1519 - IAC Valve Circuit Failure']})
    if error is not None:
        print(f"  ✗ FAIL: build_database.py refused the same code on two makes: {error}")
        return False
    print("  ✓ PASS: The build fails on a duplicate and allows one code on several makes")
    return True


def test_single_builder():
    """build_database.py is the only code that builds the database"""
    print("\n=== Testing There Is One Builder ===\n")
    print("Test 16: Checking the Python wrapper cannot build or change the database...")

    from python.dtc_database import DTCDatabase

    # The wrapper once had its own builder, which took duplicates and
    # unreadable lines without a word and made no indexes.
    for name in ('create_database', '_load_from_source_files'):
        if hasattr(DTCDatabase, name):
            print(f"  ✗ FAIL: DTCDatabase.{name}() is a second builder. build_database.py is the only one")
            return False

    with open(os.path.join('python', 'dtc_database.py'), encoding='utf-8') as wrapper:
        source = wrapper.read().upper()
    for statement in ('INSERT', 'CREATE TABLE', 'UPDATE ', 'DELETE FROM', 'DROP '):
        if statement in source:
            print(f"  ✗ FAIL: python/dtc_database.py holds a {statement.strip()} statement. The wrapper only reads")
            return False
    print("  ✓ PASS: The Python wrapper only reads the database")
    return True


def database_counts():
    """The counts the docs quote, read from the database (locale 'en')"""
    conn = sqlite3.connect(DB_PATH)
    cursor = conn.cursor()
    cursor.execute("""
        SELECT COUNT(*), COUNT(DISTINCT code), SUM(is_generic), SUM(NOT is_generic)
        FROM dtc_definitions WHERE locale = 'en'
    """)
    total, unique, generic, specific = cursor.fetchone()
    counts = {'total': total, 'unique': unique, 'generic': generic, 'specific': specific}
    cursor.execute("""
        SELECT COUNT(DISTINCT manufacturer) FROM dtc_definitions
        WHERE locale = 'en' AND manufacturer != 'GENERIC'
    """)
    counts['manufacturer_keys'] = cursor.fetchone()[0]
    counts['makes'] = counts['manufacturer_keys'] - 1  # OTHER is a mixed list, not a make
    cursor.execute("""
        SELECT COUNT(DISTINCT code) FROM dtc_definitions
        WHERE manufacturer = 'OTHER' AND code NOT IN
              (SELECT code FROM dtc_definitions WHERE manufacturer != 'OTHER')
    """)
    counts['other_only'] = cursor.fetchone()[0]
    cursor.execute("SELECT type, COUNT(*) FROM dtc_definitions WHERE locale = 'en' GROUP BY type")
    counts.update(dict(cursor.fetchall()))
    cursor.execute("""
        SELECT manufacturer, COUNT(*) FROM dtc_definitions
        WHERE locale = 'en' AND manufacturer != 'GENERIC' GROUP BY manufacturer
    """)
    counts.update(dict(cursor.fetchall()))
    conn.close()
    counts['source_files'] = len([name for name in os.listdir(str(build_database.SOURCE_DIR))
                                  if name.endswith('.txt')])
    return counts


def stale_counts(text, patterns, counts):
    """What is wrong with the counts quoted in text, one line per problem"""
    problems = []
    for pattern, key in patterns:
        quoted = re.findall(pattern, text)
        if not quoted:
            problems.append(f"no longer holds the text /{pattern}/ (update QUOTED_COUNTS)")
        for number in quoted:
            if int(number.replace(',', '')) != counts.get(key, 0):
                problems.append(f"says {number} for '{key}', the database has {counts.get(key, 0):,}")
    return problems


def test_quoted_counts():
    """The counts quoted in docs and source comments are the database's"""
    print("\n=== Testing Quoted Counts ===\n")
    print("Test 17: Checking the counts quoted in docs and comments match the database...")

    counts = database_counts()

    # The check itself: an old figure is caught, the right one passes
    sample = [(r'Total: ([\d,]+)', 'total')]
    if stale_counts(f"Total: {counts['total']:,}", sample, counts) or \
            not stale_counts(f"Total: {counts['total'] + 151:,}", sample, counts):
        print("  ✗ FAIL: the check does not tell a stale count from a current one")
        return False

    problems = []
    quoted = 0
    for path, patterns in QUOTED_COUNTS.items():
        with open(path, encoding='utf-8') as doc:
            text = doc.read()
        problems += [f"{path} {problem}" for problem in stale_counts(text, patterns, counts)]
        quoted += len(patterns)
    if problems:
        for problem in problems:
            print(f"  ✗ FAIL: {problem}")
        return False
    print(f"  ✓ PASS: {quoted} quoted counts in {len(QUOTED_COUNTS)} files match the database "
          f"({counts['total']:,} rows, {counts['makes']} makes)")
    return True


def test_mixed_list():
    """What docs/API.md says about OTHER, the mixed list, holds in the database"""
    print("\n=== Testing The Mixed List ===\n")
    print("Test 20: Checking what the documents say about OTHER...")

    for path in ('README.md', 'docs/API.md', 'typescript/README.md'):
        with open(path, encoding='utf-8') as doc:
            if '`OTHER`' not in doc.read():
                print(f"  ✗ FAIL: {path} does not mention OTHER")
                return False

    conn = sqlite3.connect(DB_PATH)
    elsewhere = conn.execute("""
        SELECT code, manufacturer FROM dtc_definitions
        WHERE type != 'P' AND manufacturer NOT IN ('GENERIC', 'OTHER')
    """).fetchall()
    b1317 = conn.execute("SELECT manufacturer, description FROM dtc_definitions WHERE code = 'B1317'").fetchall()
    conn.close()
    if elsewhere:
        print(f"  ✗ FAIL: docs/API.md says no make has body, chassis or network codes, but {elsewhere[:3]} do")
        return False
    if b1317 != [('OTHER', 'Battery Voltage High')]:
        print(f"  ✗ FAIL: the B1317 example in docs/API.md is out of date: {b1317}")
        return False
    print("  ✓ PASS: The documents explain OTHER, and it is as they say")
    return True


def test_database_schema():
    """Test that the database schema matches expectations"""
    print("=== Testing Database Schema ===\n")

    db_path = DB_PATH
    conn = sqlite3.connect(db_path)
    cursor = conn.cursor()

    # Test 1: Check table structure
    print("Test 1: Checking table structure...")
    cursor.execute("PRAGMA table_info(dtc_definitions)")
    columns = {row[1]: row[2] for row in cursor.fetchall()}

    expected_columns = {
        'code': 'TEXT',
        'manufacturer': 'TEXT',
        'description': 'TEXT',
        'type': 'TEXT',
        'locale': 'TEXT',
        'is_generic': 'BOOLEAN',
        'source_file': 'TEXT'
    }

    for col_name, col_type in expected_columns.items():
        if col_name not in columns:
            print(f"  ✗ FAIL: Missing column '{col_name}'")
            return False
        elif columns[col_name] != col_type:
            print(f"  ✗ FAIL: Column '{col_name}' has wrong type. Expected '{col_type}', got '{columns[col_name]}'")
            return False

    print("  ✓ PASS: All columns present with correct types")

    # Test 2: Check indexes
    print("\nTest 2: Checking indexes...")
    cursor.execute("SELECT name FROM sqlite_master WHERE type='index' AND tbl_name='dtc_definitions'")
    indexes = [row[0] for row in cursor.fetchall()]

    expected_indexes = ['idx_code', 'idx_manufacturer', 'idx_generic', 'idx_locale', 'idx_type']
    for idx in expected_indexes:
        if idx not in indexes:
            print(f"  ✗ FAIL: Missing index '{idx}'")
            return False

    print("  ✓ PASS: All indexes present")

    # Test 3: Check data integrity
    print("\nTest 3: Checking data integrity...")

    # Check that all codes have type field populated
    cursor.execute("SELECT COUNT(*) FROM dtc_definitions WHERE type IS NULL OR type = ''")
    null_types = cursor.fetchone()[0]
    if null_types > 0:
        print(f"  ✗ FAIL: Found {null_types} rows with null/empty type")
        return False
    print("  ✓ PASS: All rows have type field populated")

    # Check that all codes have valid types (P, B, C, or U)
    cursor.execute("SELECT COUNT(*) FROM dtc_definitions WHERE type NOT IN ('P', 'B', 'C', 'U')")
    invalid_types = cursor.fetchone()[0]
    if invalid_types > 0:
        print(f"  ✗ FAIL: Found {invalid_types} rows with invalid type")
        return False
    print("  ✓ PASS: All rows have valid type (P/B/C/U)")

    # Check that all codes have locale field populated
    cursor.execute("SELECT COUNT(*) FROM dtc_definitions WHERE locale IS NULL OR locale = ''")
    null_locales = cursor.fetchone()[0]
    if null_locales > 0:
        print(f"  ✗ FAIL: Found {null_locales} rows with null/empty locale")
        return False
    print("  ✓ PASS: All rows have locale field populated")

    # Check that default locale is 'en'
    cursor.execute("SELECT DISTINCT locale FROM dtc_definitions")
    locales = [row[0] for row in cursor.fetchall()]
    if 'en' not in locales:
        print("  ✗ FAIL: Default locale 'en' not found")
        return False
    print(f"  ✓ PASS: Default locale 'en' present (total locales: {', '.join(locales)})")

    # Test 4: Query tests
    print("\nTest 4: Testing queries...")

    # Test generic code lookup
    cursor.execute("""
        SELECT code, description, type, manufacturer, locale
        FROM dtc_definitions
        WHERE code = 'P0420' AND manufacturer = 'GENERIC' AND locale = 'en'
    """)
    p0420 = cursor.fetchone()
    if not p0420:
        print("  ✗ FAIL: Could not find P0420 (generic)")
        return False
    print(f"  ✓ PASS: Generic lookup works - P0420: {p0420[1][:50]}...")

    # Test manufacturer-specific lookup
    cursor.execute("""
        SELECT code, description, type, manufacturer, locale
        FROM dtc_definitions
        WHERE code = 'P1690' AND manufacturer = 'FORD' AND locale = 'en'
    """)
    p1690_ford = cursor.fetchone()
    if not p1690_ford:
        print("  ✗ FAIL: Could not find P1690 (Ford)")
        return False
    print(f"  ✓ PASS: Manufacturer lookup works - P1690 (Ford): {p1690_ford[1][:50]}...")

    # Test type filtering
    cursor.execute("""
        SELECT COUNT(*) FROM dtc_definitions
        WHERE type = 'B' AND locale = 'en'
    """)
    b_count = cursor.fetchone()[0]
    print(f"  ✓ PASS: Type filtering works - Found {b_count} B-codes")

    # Test 5: Statistics
    print("\nTest 5: Database statistics...")

    cursor.execute("SELECT COUNT(*) FROM dtc_definitions")
    total = cursor.fetchone()[0]
    print(f"  Total entries: {total}")

    cursor.execute("SELECT COUNT(DISTINCT code) FROM dtc_definitions WHERE locale = 'en'")
    unique_codes = cursor.fetchone()[0]
    print(f"  Unique codes (en): {unique_codes}")

    cursor.execute("""
        SELECT type, COUNT(*) as count
        FROM dtc_definitions
        WHERE locale = 'en'
        GROUP BY type
        ORDER BY type
    """)
    for type_char, count in cursor.fetchall():
        print(f"  {type_char}-codes: {count}")

    cursor.execute("""
        SELECT COUNT(DISTINCT manufacturer)
        FROM dtc_definitions
        WHERE manufacturer != 'GENERIC'
    """)
    mfr_count = cursor.fetchone()[0]
    print(f"  Manufacturers: {mfr_count}")

    conn.close()
    return True

if __name__ == '__main__':
    success = all(test() for test in (
        test_database_schema,
        test_shipped_copies,
        test_brand_families,
        test_descriptions,
        test_spelling,
        test_generic_ranges,
        test_generic_overrides,
        test_file_names,
        test_missing_files,
        test_duplicates,
        test_single_builder,
        test_quoted_counts,
        test_mixed_list,
    ))
    if success:
        print("\n=== All Tests Passed! ===")
    sys.exit(0 if success else 1)
