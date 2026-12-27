#!/usr/bin/env python3
"""
DTC Database Python Library.

Provides access to the local SQLite dataset in data/dtc_codes.db.
"""

from __future__ import annotations

import functools
import os
import sqlite3
import threading
from collections import OrderedDict
from dataclasses import dataclass
from typing import Dict, List, Optional, Tuple

# Make names an app may pass (a VIN decoder returns "CHEVROLET" and
# "MERCEDES-BENZ") that differ from the key the database stores.
# The Java and TypeScript wrappers carry the same table; tests/lookup_cases.json
# checks that all three resolve the same names.
MANUFACTURER_ALIASES = {
    "CHEVROLET": "CHEVY",
    "MERCEDES-BENZ": "MERCEDES",
    "MERCEDES BENZ": "MERCEDES",
    "VW": "VOLKSWAGEN",
}

# The characters that count as spaces around a code, a make or a keyword: the
# control characters up to the space, U+007F to the no-break space U+00A0, the
# other Unicode spaces, and the byte order mark. Written out, because strip()
# has a set of its own in every language. All four wrappers carry this set
# (docs/API.md, "Lookup Rules"); tests/lookup_cases.json checks each character.
SPACES = "".join(
    chr(c)
    for first, last in (
        (0x0000, 0x0020), (0x007F, 0x00A0), (0x1680, 0x1680), (0x2000, 0x200A),
        (0x2028, 0x2029), (0x202F, 0x202F), (0x205F, 0x205F), (0x3000, 0x3000),
        (0xFEFF, 0xFEFF),
    )
    for c in range(first, last + 1)
)


@dataclass
class DTC:
    """Diagnostic Trouble Code."""

    code: str
    description: str
    type: str  # P/B/C/U
    manufacturer: Optional[str] = None
    is_generic: bool = False
    locale: str = "en"

    def __str__(self) -> str:
        return f"{self.code} - {self.description}"

    @property
    def type_name(self) -> str:
        """Get human-readable type name."""
        types = {
            "P": "Powertrain",
            "B": "Body",
            "C": "Chassis",
            "U": "Network",
        }
        return types.get(self.type, "Unknown")


def _locked(method):
    """Let one thread at a time into this method of a DTCDatabase."""

    @functools.wraps(method)
    def wrapper(self, *args, **kwargs):
        with self._lock:
            return method(self, *args, **kwargs)

    return wrapper


class DTCDatabase:
    """
    DTC Database interface for Python applications.

    One instance can be shared between threads, as a web server does that
    answers each request in its own thread: calls take turns on one lock.
    The locale belongs to the instance, so set_locale changes it for every
    thread; use one instance per locale to serve several at once.

    After close() every lookup raises sqlite3.ProgrammingError
    ("database is closed"), whatever is asked.
    """

    def __init__(
        self,
        db_path: Optional[str] = None,
        locale: str = "en",
        cache_size: int = 100,
    ):
        if db_path is None:
            db_path = os.path.join(os.path.dirname(__file__), "..", "data", "dtc_codes.db")

        if not os.path.exists(db_path):
            raise FileNotFoundError(
                f"Database not found at {db_path}. Please ensure data/dtc_codes.db exists."
            )

        self.db_path = db_path
        self.locale = locale
        self.cache_size = cache_size
        self.cache: OrderedDict[Tuple[str, str, str], str] = OrderedDict()

        # Held for the whole of every public method, so the connection, the
        # cache and the locale are only used by one thread at a time. sqlite3
        # would otherwise refuse every thread but the one that connected.
        # Reentrant, because batch_lookup calls get_description calls get_dtc.
        self._lock = threading.RLock()
        self.conn = sqlite3.connect(db_path, check_same_thread=False)
        self.conn.row_factory = sqlite3.Row
        self._closed = False

    def _check_open(self) -> None:
        """
        First thing in every lookup: a cached code, a blank keyword or a limit
        of 0 needs no query, and would be answered on a closed database.
        """
        if self._closed:
            raise sqlite3.ProgrammingError("database is closed")

    @_locked
    def set_locale(self, locale: str) -> None:
        """Set active locale for lookups and clear cache."""
        if locale and locale != self.locale:
            self.locale = locale
            self.cache.clear()

    def _normalize_code(self, code: Optional[str]) -> str:
        """The code as stored; empty for None, which then matches no row."""
        return (code or "").strip(SPACES).upper()

    def _normalize_manufacturer(self, manufacturer: Optional[str]) -> Optional[str]:
        if manufacturer is None:
            return None
        cleaned = manufacturer.strip(SPACES).upper()
        return MANUFACTURER_ALIASES.get(cleaned, cleaned) or None

    def _cache_get(self, key: Tuple[str, str, str]) -> Optional[str]:
        if key not in self.cache:
            return None
        value = self.cache.pop(key)
        self.cache[key] = value
        return value

    def _cache_set(self, key: Tuple[str, str, str], value: str) -> None:
        if key in self.cache:
            self.cache.pop(key)
        self.cache[key] = value
        if len(self.cache) > self.cache_size:
            self.cache.popitem(last=False)

    def _row_to_dtc(self, row: sqlite3.Row) -> DTC:
        manufacturer = row["manufacturer"]
        is_generic = bool(row["is_generic"]) or manufacturer == "GENERIC"
        normalized_manufacturer: Optional[str] = None if manufacturer == "GENERIC" else manufacturer

        return DTC(
            code=row["code"],
            description=row["description"],
            type=row["type"],
            manufacturer=normalized_manufacturer,
            is_generic=is_generic,
            locale=row["locale"],
        )

    @_locked
    def get_description(self, code: Optional[str], manufacturer: Optional[str] = None) -> Optional[str]:
        """
        Get description for a single DTC code.

        Args:
            code: DTC code (e.g., 'P0171')
            manufacturer: Optional manufacturer context (e.g., 'FORD').
                Case does not matter, and the usual make names are accepted
                ('CHEVROLET', 'MERCEDES-BENZ', 'VW'). Without one, only the
                standard (generic) definition is returned; see get_dtc.

        Returns:
            Description string or None if not found.
        """
        self._check_open()
        normalized_code = self._normalize_code(code)
        normalized_manufacturer = self._normalize_manufacturer(manufacturer)
        # Not one joined text: a code or a make may hold any separator.
        cache_key = (normalized_code, normalized_manufacturer or "GENERIC", self.locale)

        cached = self._cache_get(cache_key)
        if cached is not None:
            return cached

        dtc = self.get_dtc(normalized_code, normalized_manufacturer)
        if not dtc:
            return None

        self._cache_set(cache_key, dtc.description)
        return dtc.description

    @_locked
    def get_dtc(self, code: Optional[str], manufacturer: Optional[str] = None) -> Optional[DTC]:
        """
        Get complete DTC information.

        Args:
            code: DTC code.
            manufacturer: Optional manufacturer context. If provided, lookup
                tries that manufacturer first, then falls back to generic.
                Without one, only the standard (generic) definition is
                returned: a code that means different things on different
                makes (P1690 has one meaning for Ford and another for GM)
                gives None. Use get_definitions to list every meaning.

        Returns:
            DTC object or None if not found.
        """
        self._check_open()
        normalized_code = self._normalize_code(code)
        normalized_manufacturer = self._normalize_manufacturer(manufacturer)
        cursor = self.conn.cursor()

        if normalized_manufacturer:
            cursor.execute(
                """
                SELECT code, description, type, manufacturer, is_generic, locale
                FROM dtc_definitions
                WHERE code = ? AND manufacturer = ? AND locale = ?
                LIMIT 1
                """,
                (normalized_code, normalized_manufacturer, self.locale),
            )
            row = cursor.fetchone()
            if row:
                return self._row_to_dtc(row)

        cursor.execute(
            """
            SELECT code, description, type, manufacturer, is_generic, locale
            FROM dtc_definitions
            WHERE code = ? AND manufacturer = 'GENERIC' AND locale = ?
            LIMIT 1
            """,
            (normalized_code, self.locale),
        )
        row = cursor.fetchone()
        return self._row_to_dtc(row) if row else None

    @_locked
    def get_definitions(self, code: Optional[str]) -> List[DTC]:
        """
        Get every definition of a code: the standard (generic) one first if
        there is one, then each manufacturer's, in manufacturer order.

        Use this to show what a manufacturer-specific code means on each make
        when the vehicle's make is not known.

        Args:
            code: DTC code.

        Returns:
            List of DTCs; empty if the code is not in the database.
        """
        self._check_open()
        cursor = self.conn.cursor()
        cursor.execute(
            """
            SELECT code, description, type, manufacturer, is_generic, locale
            FROM dtc_definitions
            WHERE code = ? AND locale = ?
            ORDER BY (manufacturer = 'GENERIC') DESC, manufacturer ASC
            """,
            (self._normalize_code(code), self.locale),
        )
        return [self._row_to_dtc(row) for row in cursor.fetchall()]

    @_locked
    def batch_lookup(
        self, codes: Optional[List[Optional[str]]], manufacturer: Optional[str] = None
    ) -> Dict[str, str]:
        """
        Look up multiple codes at once.

        Args:
            codes: List of DTC codes; None counts as an empty list.
            manufacturer: Optional manufacturer context, as for get_dtc.

        Returns:
            Dictionary mapping uppercase codes to descriptions. Codes with no
            definition, and None, are left out.
        """
        self._check_open()
        results: Dict[str, str] = {}
        for code in codes if codes is not None else []:
            normalized_code = self._normalize_code(code)
            desc = self.get_description(normalized_code, manufacturer)
            if desc:
                results[normalized_code] = desc
        return results

    @_locked
    def search(self, keyword: str, limit: int = 50) -> List[DTC]:
        """
        Search codes by keyword in code or description.

        Args:
            keyword: Search term. Surrounding spaces do not matter.
            limit: Maximum results.

        Returns:
            List of matching DTCs; empty for a blank keyword or a limit of 0
            or less.
        """
        self._check_open()
        cleaned = keyword.strip(SPACES) if keyword else ""
        if not cleaned or limit <= 0:
            return []

        cursor = self.conn.cursor()
        # % and _ are wildcards in LIKE; the caller means the characters.
        escaped = cleaned.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        search_term = f"%{escaped}%"
        cursor.execute(
            r"""
            SELECT code, description, type, manufacturer, is_generic, locale
            FROM dtc_definitions
            WHERE (code LIKE ? ESCAPE '\' OR description LIKE ? ESCAPE '\') AND locale = ?
            ORDER BY is_generic DESC, code ASC, manufacturer ASC
            LIMIT ?
            """,
            (search_term, search_term, self.locale, limit),
        )

        return [self._row_to_dtc(row) for row in cursor.fetchall()]

    @_locked
    def get_by_type(self, code_type: str, limit: int = 100) -> List[DTC]:
        """
        Get codes by type (P/B/C/U).

        Args:
            code_type: Single-character type.
            limit: Maximum results.

        Returns:
            List of DTCs of that type; empty for a limit of 0 or less.
        """
        self._check_open()
        if limit <= 0:
            return []

        cursor = self.conn.cursor()
        cursor.execute(
            """
            SELECT code, description, type, manufacturer, is_generic, locale
            FROM dtc_definitions
            WHERE type = ? AND locale = ?
            ORDER BY is_generic DESC, code ASC, manufacturer ASC
            LIMIT ?
            """,
            (code_type.upper(), self.locale, limit),
        )
        return [self._row_to_dtc(row) for row in cursor.fetchall()]

    @_locked
    def get_manufacturer_codes(self, manufacturer: str, limit: int = 200) -> List[DTC]:
        """
        Get manufacturer-specific codes.

        Args:
            manufacturer: Manufacturer name.
            limit: Maximum results.

        Returns:
            List of manufacturer-specific DTCs; empty for a limit of 0 or less.
        """
        self._check_open()
        if limit <= 0:
            return []

        normalized_manufacturer = self._normalize_manufacturer(manufacturer)
        if not normalized_manufacturer:
            return []

        cursor = self.conn.cursor()
        cursor.execute(
            """
            SELECT code, description, type, manufacturer, is_generic, locale
            FROM dtc_definitions
            WHERE manufacturer = ? AND locale = ?
            ORDER BY code ASC
            LIMIT ?
            """,
            (normalized_manufacturer, self.locale, limit),
        )
        return [self._row_to_dtc(row) for row in cursor.fetchall()]

    @_locked
    def get_statistics(self) -> Dict[str, int]:
        """
        Get database statistics.

        Returns:
            Dictionary with counts by type and total.
        """
        self._check_open()
        cursor = self.conn.cursor()
        stats: Dict[str, int] = {}

        cursor.execute(
            "SELECT COUNT(*) FROM dtc_definitions WHERE locale = ?",
            (self.locale,),
        )
        stats["total"] = int(cursor.fetchone()[0])

        cursor.execute(
            "SELECT COUNT(DISTINCT code) FROM dtc_definitions WHERE locale = ?",
            (self.locale,),
        )
        stats["unique_codes"] = int(cursor.fetchone()[0])

        cursor.execute(
            "SELECT COUNT(*) FROM dtc_definitions WHERE is_generic = 1 AND locale = ?",
            (self.locale,),
        )
        generic = int(cursor.fetchone()[0])
        stats["generic"] = generic
        stats["generic_codes"] = generic

        manufacturer_specific = stats["total"] - generic
        stats["manufacturer_specific"] = manufacturer_specific
        stats["manufacturer_codes"] = manufacturer_specific

        cursor.execute(
            """
            SELECT COUNT(DISTINCT manufacturer)
            FROM dtc_definitions
            WHERE manufacturer != 'GENERIC' AND locale = ?
            """,
            (self.locale,),
        )
        stats["manufacturers"] = int(cursor.fetchone()[0])

        for code_type in ["P", "B", "C", "U"]:
            cursor.execute(
                """
                SELECT COUNT(*)
                FROM dtc_definitions
                WHERE type = ? AND locale = ?
                """,
                (code_type, self.locale),
            )
            stats[f"type_{code_type}"] = int(cursor.fetchone()[0])

        return stats

    @_locked
    def close(self):
        """Close database connection. Closing twice does no harm."""
        self._closed = True
        self.conn.close()

    def __enter__(self):
        """Context manager entry."""
        return self

    def __exit__(self, exc_type, exc_val, exc_tb):
        """Context manager exit."""
        self.close()
        return False


if __name__ == "__main__":
    db = DTCDatabase()

    print(db.get_description("P0171"))

    results = db.search("oxygen sensor")
    for dtc in results[:5]:
        print(dtc)

    stats = db.get_statistics()
    print("\nDatabase Statistics:")
    print(f"Total rows: {stats['total']}")
    print(f"Unique codes: {stats['unique_codes']}")
    print(f"Generic rows: {stats['generic']}")
    print(f"Manufacturer-specific rows: {stats['manufacturer_specific']}")
    print(f"Powertrain: {stats['type_P']}")
    print(f"Body: {stats['type_B']}")
    print(f"Chassis: {stats['type_C']}")
    print(f"Network: {stats['type_U']}")

    db.close()
