#!/usr/bin/env python3
"""
Runs the shared lookup cases in tests/lookup_cases.json against the Python
wrapper. The Java and TypeScript tests read the same file.

    python3 python/test_lookup_cases.py
"""

import json
import os
import sqlite3
import sys

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, REPO_ROOT)

from python.dtc_database import DTCDatabase  # noqa: E402

DB_PATH = os.path.join(REPO_ROOT, "data", "dtc_codes.db")
CASES_PATH = os.path.join(REPO_ROOT, "tests", "lookup_cases.json")
ALL_ROWS = 100000


def _stored_description(conn, code, row):
    found = conn.execute(
        "SELECT description FROM dtc_definitions "
        "WHERE code = ? AND manufacturer = ? AND locale = 'en'",
        (code.strip().upper(), row),
    ).fetchone()
    assert found, f"the case table names row {row} for {code!r}, which is not in the database"
    return found[0]


def _check_lookup(db, conn, case):
    code, make, row = case["code"], case.get("make"), case["row"]
    label = f"{case['name']}: get_dtc({code!r}, {make!r})"
    dtc = db.get_dtc(code, make)
    description = db.get_description(code, make)

    if row is None:
        assert dtc is None, f"{label} should find nothing, got {dtc}"
        assert description is None, f"{label}: get_description should be None, got {description!r}"
        return

    want = _stored_description(conn, code, row)
    assert dtc is not None, f"{label} should return the {row} row, got nothing"
    assert dtc.code == code.strip().upper(), f"{label}: code is {dtc.code!r}"
    assert dtc.description == want, f"{label} should be {want!r}, got {dtc.description!r}"
    assert description == want, f"{label}: get_description gave {description!r}, not {want!r}"
    assert dtc.manufacturer == (None if row == "GENERIC" else row), \
        f"{label}: manufacturer is {dtc.manufacturer!r}"
    assert dtc.is_generic == (row == "GENERIC"), f"{label}: is_generic is {dtc.is_generic}"
    if "description" in case:
        assert want == case["description"], \
            f"{label}: the database says {want!r}, the case table {case['description']!r}"


def _check_manufacturer_codes(db, conn, case):
    make, row, limit = case["make"], case["row"], case.get("limit", ALL_ROWS)
    label = f"get_manufacturer_codes({make!r}, limit={limit})"
    got = db.get_manufacturer_codes(make, limit=limit)

    if row is None:
        assert got == [], f"{label} should be empty, got {len(got)} rows"
        return

    want = [
        r[0]
        for r in conn.execute(
            "SELECT code FROM dtc_definitions "
            "WHERE manufacturer = ? AND locale = 'en' ORDER BY code LIMIT ?",
            (row, limit),
        )
    ]
    assert want, f"the case table names make key {row}, which has no rows in the database"
    assert [dtc.code for dtc in got] == want, \
        f"{label} should list the {len(want)} {row} codes, got {len(got)}"
    generic = row == "GENERIC"
    assert all(dtc.manufacturer == (None if generic else row) for dtc in got), \
        f"{label}: rows of another make came back"
    assert all(dtc.is_generic == generic for dtc in got), f"{label}: is_generic should be {generic}"


def _check_batch(db, conn, case):
    make = case.get("make")
    label = f"{case['name']}: batch_lookup({case['codes']!r}, {make!r})"
    want = {code: _stored_description(conn, code, row) for code, row in case["rows"].items()}
    got = db.batch_lookup(case["codes"], make) if make is not None else db.batch_lookup(case["codes"])
    assert got == want, f"{label} should be {want!r}, got {got!r}"


def _check_definitions(db, conn, case):
    code, includes = case["code"], case["includes"]
    label = f"{case['name']}: get_definitions({code!r})"
    want = [
        tuple(r)
        for r in conn.execute(
            "SELECT manufacturer, description FROM dtc_definitions "
            "WHERE code = ? AND locale = 'en' "
            "ORDER BY (manufacturer = 'GENERIC') DESC, manufacturer",
            ((code or "").strip().upper(),),
        )
    ]
    got = [(dtc.manufacturer or "GENERIC", dtc.description) for dtc in db.get_definitions(code)]
    assert got == want, f"{label} should be the {len(want)} rows in the database, got {got!r}"
    assert all(dtc.is_generic == (dtc.manufacturer is None) for dtc in db.get_definitions(code)), \
        f"{label}: is_generic does not match the manufacturer"

    makes = [make for make, _ in got]
    if not includes:
        assert got == [], f"{label} should be empty, got {got!r}"
    for make in includes:
        assert make in makes, f"{label} should include {make}, got {makes!r}"


def _check_list(conn, label, got, where, params, limit):
    """got must be the stored rows that match, in list order, cut at limit; where None: no rows."""
    if where is None:
        assert got == [], f"{label} should be empty, got {len(got)} rows"
        return
    want = [
        tuple(r)
        for r in conn.execute(
            "SELECT code, manufacturer, description, type FROM dtc_definitions "
            f"WHERE {where} AND locale = 'en' "
            "ORDER BY (manufacturer = 'GENERIC') DESC, code, manufacturer LIMIT ?",
            (*params, limit),
        )
    ]
    assert want, f"{label}: the case table expects rows, the database has none"
    rows = [(dtc.code, dtc.manufacturer or "GENERIC", dtc.description, dtc.type) for dtc in got]
    assert rows == want, \
        f"{label} should be {len(want)} rows from {want[0]}, got {len(rows)} from {rows[:1]}"
    assert all(dtc.is_generic == (dtc.manufacturer is None) for dtc in got), \
        f"{label}: is_generic does not match the manufacturer"


def _check_search(db, conn, case):
    keyword, find, limit = case["keyword"], case["find"], case.get("limit")
    label = f"{case['name']}: search({keyword!r}, limit={limit})"
    got = db.search(keyword) if limit is None else db.search(keyword, limit)
    where = None if find is None else \
        "(instr(lower(code), lower(?)) > 0 OR instr(lower(description), lower(?)) > 0)"
    _check_list(conn, label, got, where, (find, find), 50 if limit is None else limit)


def _check_by_type(db, conn, case):
    code_type, row, limit = case["type"], case["row"], case.get("limit")
    label = f"{case['name']}: get_by_type({code_type!r}, limit={limit})"
    got = db.get_by_type(code_type) if limit is None else db.get_by_type(code_type, limit)
    _check_list(conn, label, got, None if row is None else "type = ?", (row,), 100 if limit is None else limit)


def _check_spaces(db, case):
    for point in range(case["from"], case["to"] + 1):
        c = chr(point)
        label = f"{case['name']}: U+{point:04X} around"
        code, make = f"{c}P0420{c}", f"{c}Ford{c}"
        found = [db.get_dtc("P0420")] if case["space"] else [None]

        assert [db.get_dtc(code)] == found, f"{label} a code: get_dtc gave {db.get_dtc(code)}"
        assert db.get_description(code) == (found[0] and found[0].description), f"{label} a code: get_description"
        assert db.get_definitions(code) == (db.get_definitions("P0420") if case["space"] else []), \
            f"{label} a code: get_definitions"
        assert db.batch_lookup([code]) == (db.batch_lookup(["P0420"]) if case["space"] else {}), \
            f"{label} a code: batch_lookup gave {db.batch_lookup([code])}"
        assert db.search(code) == (db.search("P0420") if case["space"] else []), f"{label} a keyword: search"

        want = db.get_dtc("P1690", "FORD") if case["space"] else None
        assert db.get_dtc("P1690", make) == want, f"{label} a make: get_dtc gave {db.get_dtc('P1690', make)}"
        want = db.get_manufacturer_codes("FORD", 3) if case["space"] else []
        assert db.get_manufacturer_codes(make, 3) == want, f"{label} a make: get_manufacturer_codes"

        if case["space"]:
            assert db.search(c) == [], f"{label} nothing: a blank keyword should find nothing"
            assert db.get_dtc(c) is None, f"{label} nothing: a blank code should find nothing"
            assert db.get_dtc("P0420", c) == found[0], f"{label} nothing: a blank make counts as no make"


def _check_statistics(db, conn, cases):
    want = {}
    for case in cases:
        count = conn.execute(
            f"SELECT COUNT({case['count']}) FROM dtc_definitions WHERE {case['where']} AND locale = 'en'"
        ).fetchone()[0]
        assert count > 0, f"{case['name']}: the database has none"
        want.update((key, count) for key in case["python"])
    got = db.get_statistics()
    assert got == want, f"get_statistics() should be {want}, got {got}"


def run_lookup_cases(db_path=DB_PATH, cases_path=CASES_PATH):
    """Check every case; raises AssertionError on the first that fails."""
    with open(cases_path, encoding="utf-8") as handle:
        cases = json.load(handle)

    conn = sqlite3.connect(db_path)
    db = DTCDatabase(db_path=db_path)
    try:
        # Twice, so answers served from the description cache are checked too.
        for _ in range(2):
            for case in cases["lookup"]:
                _check_lookup(db, conn, case)
        for case in cases["manufacturer_codes"]:
            _check_manufacturer_codes(db, conn, case)
        for case in cases["batch"]:
            _check_batch(db, conn, case)
        for case in cases["definitions"]:
            _check_definitions(db, conn, case)
        for case in cases["search"]:
            _check_search(db, conn, case)
        for case in cases["by_type"]:
            _check_by_type(db, conn, case)
        for case in cases["spaces"]:
            _check_spaces(db, case)
        _check_statistics(db, conn, cases["statistics"])
    finally:
        db.close()
        conn.close()

    return sum(len(section) for name, section in cases.items() if name != "about")


if __name__ == "__main__":
    print(f"✓ {run_lookup_cases()} shared lookup cases passed (Python)")
