#!/usr/bin/env python3
"""
Runs the Python examples of docs/USAGE.md and INTEGRATION.md, and checks that
they find manufacturer-specific codes. Libraries that are not part of this
repository (python-OBD, Flask, the sister projects) are replaced by stand-ins.

    python3 python/test_documented_examples.py
"""

import contextlib
import io
import os
import re
import sqlite3
import sys
import tempfile
import types

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, REPO_ROOT)

from python.dtc_database import DTCDatabase  # noqa: E402

DB_PATH = os.path.join(REPO_ROOT, "data", "dtc_codes.db")
FORD_P1690 = "Wastegate Solenoid Circuit Malfunction"


def _read(path):
    with open(os.path.join(REPO_ROOT, path), encoding="utf-8") as handle:
        return handle.read()


def _run_example(path, marker, namespace=None):
    """Run the one Python example of a document that holds marker; return its names and output"""
    blocks = [b for b in re.findall(r"```python\n(.*?)```", _read(path), re.DOTALL) if marker in b]
    assert len(blocks) == 1, f"{path} has {len(blocks)} Python examples with {marker!r}, expected 1"
    names = {"DTCDatabase": DTCDatabase, "__name__": "example", **(namespace or {})}
    output = io.StringIO()
    with contextlib.redirect_stdout(output):
        exec(compile(blocks[0], f"{path} ({marker})", "exec"), names)
    return names, output.getvalue()


def _printed(function, *args, **kwargs):
    output = io.StringIO()
    with contextlib.redirect_stdout(output):
        function(*args, **kwargs)
    return output.getvalue()


@contextlib.contextmanager
def _stand_ins(**modules):
    """Make made-up modules importable for a while"""
    before = {name: sys.modules.get(name) for name in modules}
    for name, contents in modules.items():
        module = types.ModuleType(name)
        module.__dict__.update(contents)
        sys.modules[name] = module
    try:
        yield
    finally:
        for name, module in before.items():
            if module is None:
                del sys.modules[name]
            else:
                sys.modules[name] = module


@contextlib.contextmanager
def _scratch_folder():
    """The examples open data/dtc_codes.db and may write files: give them a folder of their own"""
    before = os.getcwd()
    with tempfile.TemporaryDirectory() as folder:
        os.symlink(os.path.join(REPO_ROOT, "data"), os.path.join(folder, "data"))
        os.chdir(folder)
        try:
            yield
        finally:
            os.chdir(before)


def _count(where):
    conn = sqlite3.connect(DB_PATH)
    try:
        return conn.execute(f"SELECT COUNT(*) FROM dtc_definitions WHERE locale = 'en' AND {where}").fetchone()[0]
    finally:
        conn.close()


def check_diagnostic_app():
    names, output = _run_example("docs/USAGE.md", "class DiagnosticApp")
    assert FORD_P1690 in output, f"the DiagnosticApp example does not report P1690:\n{output}"
    app = names["DiagnosticApp"]()
    output = _printed(app.diagnose_vehicle, ["P1690", "P0420"])
    assert "P0420:" in output and re.search(r"Not found.*P1690", output), \
        f"without a make, DiagnosticApp should say that P1690 is not found:\n{output}"


def check_service_center():
    names, _ = _run_example("docs/USAGE.md", "class ServiceCenter")
    center = names["ServiceCenter"]()
    center.log_repair("VIN", "P1690", 100.0, "Test", make="Ford")
    issues = {issue["code"]: issue["description"] for issue in center.get_common_issues()}
    assert issues.get("P1690") == FORD_P1690, f"ServiceCenter lists {issues}"

    # P1690 is another fault on a GM: each make has its own estimate
    center.log_repair("VIN", "P1690", 2000.0, "Test", make="GM")
    for make, cost in (("Ford", 100.0), ("ford", 100.0), ("GM", 2000.0)):
        estimate = center.estimate_repair_cost("P1690", make)
        assert (estimate["estimated"], estimate.get("based_on")) == (cost, 1), \
            f"after one repair of {cost} on a {make}, ServiceCenter estimates {estimate}"
    for make in ("Honda", None):
        estimate = center.estimate_repair_cost("P1690", make)
        assert estimate["confidence"] == "low", f"no P1690 repair with make {make}, ServiceCenter estimates {estimate}"

    # One make under its two names, and one code typed two ways, are one history
    center.log_repair("VIN", "P0420", 900.0, "Test", make="Chevrolet")
    center.log_repair("VIN", " p0420", 700.0, "Test", make="Chevy")
    center.log_repair("VIN", "P0420", 300.0, "Test", make="VW")
    for code, make, cost, count in (
        ("P0420", "Chevrolet", 800.0, 2), ("p0420 ", " chevy", 800.0, 2), ("P0420", "Volkswagen", 300.0, 1),
    ):
        estimate = center.estimate_repair_cost(code, make)
        assert (estimate["estimated"], estimate.get("based_on")) == (cost, count), \
            f"for {code!r} on a {make!r}, ServiceCenter estimates {estimate}, expected {cost} based on {count}"
    center.log_repair("VIN", "P0420", 500.0, "Test", make=" ")
    assert center.estimate_repair_cost("P0420").get("based_on") == 1, "a blank make should count as no make"
    p0420 = [(issue["code"], issue["occurrences"]) for issue in center.get_common_issues() if "0420" in issue["code"]]
    # Five: the usage lines of the example log one for a Honda
    assert p0420 == [("P0420", 5)], f"five repairs of P0420 should be one issue, ServiceCenter lists {p0420}"
    stored = center.service_db.execute("SELECT DISTINCT code, make FROM repairs ORDER BY code, make").fetchall()
    assert stored == [
        ("P0420", None), ("P0420", "CHEVY"), ("P0420", "HONDA"), ("P0420", "VOLKSWAGEN"), ("P1690", "FORD"), ("P1690", "GM"),
    ], f"ServiceCenter stores {stored}"
    center.service_db.close()


def check_fleet_manager():
    import datetime
    names, _ = _run_example("docs/USAGE.md", "class FleetManager", {"datetime": datetime.datetime})
    fleet = names["FleetManager"]()
    fleet.add_vehicle("VIN", "Ford", "F-150", 2003)
    report = fleet.scan_vehicle("VIN", ["P1690", "P9999"])
    assert [dtc.description for dtc in report["codes"]] == [FORD_P1690], f"FleetManager reports {report}"
    assert report["not_found"] == ["P9999"], f"FleetManager reports {report}"


def check_mobile_mechanic():
    names, _ = _run_example("docs/USAGE.md", "class MobileMechanic")
    mechanic = names["MobileMechanic"]()
    # P1690 lies past the first 200 Ford codes
    found = [dtc.description for dtc in mechanic.manufacturer_specific("Ford", ["P1690", "P0171", "P9999"])]
    assert found == [FORD_P1690, mechanic.db.get_description("P0171")], f"manufacturer_specific gives {found}"
    ford, gm = mechanic.quick_lookup("P1690", "Ford"), mechanic.quick_lookup("P1690", "GM")
    assert ford.description == FORD_P1690 and gm.manufacturer == "GM", f"quick_lookup gives {ford} and {gm}"


def check_insurance():
    names, output = _run_example("docs/USAGE.md", "class InsuranceProcessor")
    assert "Valid: True" in output, f"the claim example is refused:\n{output}"
    processor = names["InsuranceProcessor"]()
    claim = processor.validate_claim(["P1690"], 500, make="Ford")
    assert claim["valid"] and claim["codes"][0]["description"] == FORD_P1690, f"validate_claim gives {claim}"
    claim = processor.validate_claim(["P1690"], 500)
    assert not claim["valid"] and "Invalid code" not in claim["reason"], \
        f"a real code without a make is called invalid: {claim}"


def check_advanced_search():
    db = DTCDatabase()
    names, _ = _run_example("docs/USAGE.md", "def advanced_search", {"db": db})
    search = names["advanced_search"]
    assert len(names["results"]) == 10, f"the search example finds {len(names['results'])} codes, asked for 10"
    for filters, where in (
        ({"type": "P", "manufacturer": "FORD"}, "type = 'P' AND manufacturer = 'FORD'"),
        ({"type": "P", "keywords": ["sensor", "oxygen"]},
         "type = 'P' AND description LIKE '%sensor%' AND description LIKE '%oxygen%'"),
        ({"keywords": ["airbag"]}, "description LIKE '%airbag%'"),
    ):
        got, want = len(search(db, limit=100000, **filters)), _count(where)
        assert got == want > 0, f"advanced_search({filters}) finds {got} codes, the database has {want}"
    db.close()


def check_best_practices():
    names, _ = _run_example("docs/USAGE.md", "def safe_lookup")
    assert names["safe_lookup"]("P1690", "Ford").description == FORD_P1690

    def no_database():
        raise FileNotFoundError("no database")

    names["DTCDatabase"] = no_database
    output = _printed(names["safe_lookup"], "P0420")
    assert "no database" in output, f"safe_lookup without a database prints {output!r}"

    names, _ = _run_example("docs/USAGE.md", "class CachedDTCDatabase")
    cached = names["CachedDTCDatabase"]()
    for make, want in (("Ford", "FORD"), ("GM", "GM"), ("Ford", "FORD")):
        assert cached.get_dtc("P1690", make).manufacturer == want, f"the cache mixes up makes at {make}"


def check_python_obd():
    class Connection:
        def query(self, command):
            # The shape python-OBD documents for GET_DTC: (code, description) pairs
            return types.SimpleNamespace(value=[("P0420", "text"), ("P1690", "")])

        def close(self):
            pass

    with _stand_ins(obd={"OBD": Connection, "commands": types.SimpleNamespace(GET_DTC="GET_DTC")}):
        names, _ = _run_example("docs/USAGE.md", "def diagnose_with_obd")
        output = _printed(names["diagnose_with_obd"], "Ford")
        assert "P0420:" in output and FORD_P1690 in output, f"diagnose_with_obd prints:\n{output}"
        assert "P1690: not found" in _printed(names["diagnose_with_obd"])


def check_flask():
    class Flask:
        def __init__(self, name):
            pass

        def route(self, path):
            return lambda function: function

    request = types.SimpleNamespace(args={"make": "Ford"})
    with _stand_ins(flask={"Flask": Flask, "jsonify": lambda value: value, "request": request}):
        names, _ = _run_example("docs/USAGE.md", "Flask(__name__)")
        answer = names["get_code"]("P1690")
    assert isinstance(answer, dict) and answer["description"] == FORD_P1690, f"the Flask example answers {answer}"
    names["db"].close()


def check_integration():
    vehicle = types.SimpleNamespace(model_year=2003, make="HONDA", model="Accord")
    decoder = types.SimpleNamespace(decode_vin=lambda vin: vehicle)
    recalls = types.SimpleNamespace(get_recalls_for_vehicle=lambda make, model, year: [])
    with _stand_ins(nhtsa_vin_decoder={"NHTSAVinDecoder": lambda: decoder},
                    nhtsa_recall_lookup={"NHTSARecallLookup": lambda: recalls}):
        names, output = _run_example("INTEGRATION.md", "def full_diagnostic")
        assert "VTEC" in output, f"the example does not report the Honda code P1259:\n{output}"
        output = _printed(names["full_diagnostic"], "VIN", ["P9999"])
        assert "P9999: not found" in output, f"an unknown code is dropped without a word:\n{output}"

    # The other two languages are not run here: check that the make is passed
    text = _read("INTEGRATION.md")
    for call in ("dtcDb.getDTC(code, vehicle.make)", "dtcDb.getDTC(code, vehicle.getMake())"):
        assert call in text, f"INTEGRATION.md no longer calls {call}"
    assert "getDTC(code)" not in text, "INTEGRATION.md looks a code up without the vehicle's make"


CHECKS = [
    check_diagnostic_app, check_service_center, check_fleet_manager, check_mobile_mechanic, check_insurance,
    check_advanced_search, check_best_practices, check_python_obd, check_flask, check_integration,
]


def run_documented_examples():
    """Run every check; raises AssertionError on the first that fails."""
    with _scratch_folder():
        for check in CHECKS:
            check()
    return len(CHECKS)


if __name__ == "__main__":
    print(f"✓ {run_documented_examples()} checks of the documented examples passed")
