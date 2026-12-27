#!/usr/bin/env python3
"""
Basic runtime tests for the Python DTC database wrapper.
"""

import os
import sqlite3
import sys
import threading

sys.path.insert(0, os.path.dirname(__file__))

from python.dtc_database import DTCDatabase
from python.test_documented_examples import run_documented_examples
from python.test_lookup_cases import run_lookup_cases


def test_dtc_database():
    print("Testing DTC Database...")
    print("-" * 50)

    db = DTCDatabase(db_path="data/dtc_codes.db")

    # Core generic lookups should resolve and keep expected code/type shape.
    for code in ["P0171", "P0300", "B0001", "C0035", "U0100"]:
        dtc = db.get_dtc(code)
        assert dtc is not None, f"{code} should exist"
        assert dtc.code == code, f"Expected normalized code {code}, got {dtc.code}"
        assert dtc.type == code[0], f"Expected type {code[0]}, got {dtc.type}"
        assert dtc.description, f"{code} should have description"

    # Manufacturer fallback behavior.
    ford_specific = db.get_description("P1690", "FORD")
    assert ford_specific is not None, "FORD-specific P1690 should exist"
    generic_fallback = db.get_description("P0171", "FORD")
    assert generic_fallback is not None, "Generic fallback should exist for P0171"

    # Generic codes that once returned a stub line ("P34C8", "P1684").
    assert db.get_description("P3400") == "Cylinder Deactivation System Bank 1", \
        f"P3400 should be the cylinder deactivation code, got {db.get_description('P3400')!r}"

    # Manufacturer-controlled ranges are never reported as generic.
    for code in ["P1259", "P1456", "P1101", "B1317", "C1100", "U1000"]:
        dtc = db.get_dtc(code)
        assert dtc is None or not dtc.is_generic, f"{code} should not be reported as generic"
    assert "VTEC" in db.get_description("P1259", "HONDA"), "HONDA P1259 should be the VTEC fault"
    assert db.get_dtc("P1259", "KIA") is None, "P1259 has no definition that applies to every make"

    # A make with no row of its own for a standard code gets the standard definition.
    for code in ["P0300", "P0128", "P0171", "P0420"]:
        assert db.get_description(code, "AUDI") == db.get_description(code), \
            f"AUDI {code} should be the generic definition, got {db.get_description(code, 'AUDI')!r}"
    assert db.get_description("P0300") == "Random/Multiple Cylinder Misfire Detected"

    # Codes that were listed twice with two meanings keep the right one.
    assert "Stuck Open" in db.get_description("P1518", "FORD"), "FORD P1518 is the stuck-open code"
    for make in ["FORD", "LINCOLN", "MERCURY"]:
        assert "Stuck Closed" in db.get_description("P1519", make), \
            f"{make} P1519 should say Stuck Closed, got {db.get_description('P1519', make)!r}"
    for make in ["HONDA", "ACURA"]:
        assert "Lockup Solenoid" in db.get_description("P1753", make), f"{make} P1753 is the lockup solenoid code"
        # The second P1753 line of these lists was P1792: it followed P1790 and P1791.
        assert db.get_description("P1792", make) == "TCM A/T ECT Sensor Circuit Fault", \
            f"{make} P1792 should be the A/T coolant temperature sensor code, got {db.get_description('P1792', make)!r}"

    # A range heading is not the meaning of the first code in the range.
    assert db.get_dtc("B3000") is None, f"B3000 was a range heading, got {db.get_description('B3000')!r}"

    # Each make answers with its own manufacturer's definitions.
    assert db.get_description("P1105", "CHRYSLER") == db.get_description("P1105", "DODGE"), \
        "CHRYSLER P1105 should be the Chrysler-family definition"
    assert db.get_description("P1105", "CHRYSLER") != db.get_description("P1105", "GM"), \
        "CHRYSLER P1105 should not be the GM definition"
    assert db.get_description("P1690", "PONTIAC") == db.get_description("P1690", "GM"), \
        "PONTIAC P1690 should be the GM definition"
    assert db.get_description("P1690", "PONTIAC") != db.get_description("P1690", "DODGE"), \
        "PONTIAC P1690 should not be the Chrysler-family definition"
    assert db.get_description("P1105", "INFINITI") == db.get_description("P1105", "NISSAN"), \
        "INFINITI P1105 should be the Nissan definition"
    assert db.get_description("P1690", "INFINITI") != db.get_description("P1690", "HONDA"), \
        "INFINITI P1690 should not be the Honda definition"

    # Search should return meaningful rows.
    results = db.search("oxygen", limit=10)
    assert results, "Search for oxygen should return results"
    assert all(item.description for item in results), "Search results should have descriptions"

    # Manufacturer query should return rows for uppercase manufacturer input.
    ford_codes = db.get_manufacturer_codes("FORD", limit=20)
    assert ford_codes, "FORD manufacturer query should return rows"
    assert all(item.manufacturer == "FORD" for item in ford_codes), "Expected FORD rows only"

    # Statistics should match known schema expectations.
    stats = db.get_statistics()
    assert stats["total"] > 0, "Total row count should be > 0"
    assert stats["generic"] > 0, "Generic row count should be > 0"
    assert stats["manufacturer_specific"] > 0, "Manufacturer-specific count should be > 0"
    assert stats["type_P"] > 0, "P-code count should be > 0"
    assert stats["type_B"] > 0, "B-code count should be > 0"
    assert stats["type_C"] > 0, "C-code count should be > 0"
    assert stats["type_U"] > 0, "U-code count should be > 0"

    db.close()
    print("✓ All tests passed!")


def test_threads():
    """One instance answers in every thread, as the Flask example in docs/USAGE.md needs."""
    # A cache of two entries, so the threads keep evicting each other's.
    db = DTCDatabase(db_path="data/dtc_codes.db", cache_size=2)
    codes = ["P0171", "P0300", "P0420", "B0001", "C0035", "U0100"]
    want = {code: db.get_description(code) for code in codes}
    calls = {
        "get_definitions": lambda: db.get_definitions("P1690"),
        "batch_lookup": lambda: db.batch_lookup(codes),
        "search": lambda: db.search("oxygen", limit=5),
        "get_by_type": lambda: db.get_by_type("U", limit=5),
        "get_manufacturer_codes": lambda: db.get_manufacturer_codes("FORD", limit=5),
        "get_statistics": db.get_statistics,
    }
    want_calls = {name: call() for name, call in calls.items()}
    problems = []

    def work():
        try:
            for name, call in calls.items():
                if call() != want_calls[name]:
                    problems.append(f"{name} gave another answer in a second thread")
            for _ in range(300):
                for code in codes:
                    dtc = db.get_dtc(code)
                    if dtc is None or dtc.description != want[code]:
                        problems.append(f"get_dtc({code!r}) gave {dtc}")
                    description = db.get_description(code)
                    if description != want[code]:
                        problems.append(f"get_description({code!r}) gave {description!r}")
        except Exception as error:  # an exception in a thread does not fail the test by itself
            problems.append(repr(error))

    # Switch threads far more often than the usual 5 ms, to meet in the cache.
    interval = sys.getswitchinterval()
    sys.setswitchinterval(1e-6)
    try:
        threads = [threading.Thread(target=work) for _ in range(4)]
        for thread in threads:
            thread.start()
        for thread in threads:
            thread.join()
    finally:
        sys.setswitchinterval(interval)

    assert not problems, f"{len(problems)} problems with 4 threads, the first: {problems[0]}"

    # The thread that closes it need not be the one that opened it.
    closer = threading.Thread(target=db.close)
    closer.start()
    closer.join()
    try:
        db.get_dtc("P0171")
    except sqlite3.ProgrammingError:
        pass
    else:
        raise AssertionError("close() in a second thread should close the database")
    print("✓ One instance answers in several threads")


def test_cache():
    """A description asked before comes from the cache, which holds cache_size entries and no more."""
    db = DTCDatabase(db_path="data/dtc_codes.db", cache_size=3)
    queries = []
    db.conn.set_trace_callback(queries.append)  # called with every statement SQLite runs

    def asks_database(code):
        queries.clear()
        assert db.get_description(code), f"{code} should have a description"
        return bool(queries)

    assert asks_database("P0420"), "the first lookup of P0420 should ask the database"
    assert not asks_database(" p0420 "), "the second lookup of P0420 should come from the cache"

    for code in ("P0300", "P0171"):
        asks_database(code)
    assert not asks_database("P0420"), "three codes should fit in a cache of three"
    asks_database("C0035")
    assert len(db.cache) == 3, f"a cache of three holds {len(db.cache)} entries"
    assert not asks_database("P0420"), "P0420 was used last but one and should still be cached"
    assert asks_database("P0300"), "P0300 was used longest ago and should have left the cache"
    db.close()
    print("✓ Descriptions are cached, up to the size of the cache")


def test_closed():
    """After close() every lookup raises the same error, also one that needs no query."""
    db = DTCDatabase(db_path="data/dtc_codes.db")
    assert db.get_description("P0420"), "P0420 should have a description"  # now in the cache
    db.close()
    db.close()  # twice does no harm

    lookups = {
        "get_description, cached code": lambda: db.get_description("P0420"),
        "get_description, other code": lambda: db.get_description("P0300"),
        "get_description, no code": lambda: db.get_description(None),
        "get_dtc": lambda: db.get_dtc("P0420"),
        "get_definitions": lambda: db.get_definitions("P0420"),
        "batch_lookup, cached code": lambda: db.batch_lookup(["P0420"]),
        "batch_lookup, no codes": lambda: db.batch_lookup([]),
        "search": lambda: db.search("oxygen"),
        "search, blank keyword": lambda: db.search(" "),
        "search, limit of 0": lambda: db.search("oxygen", 0),
        "get_by_type": lambda: db.get_by_type("P"),
        "get_by_type, limit of 0": lambda: db.get_by_type("P", 0),
        "get_manufacturer_codes": lambda: db.get_manufacturer_codes("FORD"),
        "get_manufacturer_codes, blank make": lambda: db.get_manufacturer_codes(" "),
        "get_manufacturer_codes, limit of 0": lambda: db.get_manufacturer_codes("FORD", 0),
        "get_statistics": db.get_statistics,
    }
    for name, lookup in lookups.items():
        try:
            answer = lookup()
        except sqlite3.ProgrammingError as error:
            assert str(error) == "database is closed", f"after close(), {name} raises {error!r}"
        else:
            raise AssertionError(f"after close(), {name} should raise, got {answer!r}")
    print("✓ Every lookup on a closed database raises the same error")


if __name__ == "__main__":
    test_dtc_database()
    test_threads()
    test_cache()
    test_closed()
    # The cases shared with the Java and TypeScript wrappers (tests/lookup_cases.json).
    print(f"✓ {run_lookup_cases()} shared lookup cases passed")
    # The Python examples of docs/USAGE.md and INTEGRATION.md.
    print(f"✓ {run_documented_examples()} checks of the documented examples passed")
