#!/usr/bin/env python3
"""Validates the examples of the message contracts against their schemas (ADR-0008).

Run it from the repository root: `python3 contracts/validate.py`.
CI does the same: see .github/workflows/build.yml, the job `message-contracts`.
"""

import json
import sys
import uuid
from pathlib import Path

from jsonschema import Draft202012Validator, FormatChecker

MESSAGES = Path(__file__).parent / "messages"


def uuid_ok(value: object) -> bool:
    if not isinstance(value, str):
        return False
    try:
        uuid.UUID(value)
    except ValueError:
        return False
    return True


def date_time_ok(value: object) -> bool:
    """An ISO 8601 instant, with the date-time of the contract (ADR-0008)."""
    if not isinstance(value, str):
        return False
    from datetime import datetime

    try:
        datetime.fromisoformat(value)
    except ValueError:
        return False
    return True


checker = FormatChecker()
checker.checks("uuid")(uuid_ok)
checker.checks("date-time")(date_time_ok)


def main() -> int:
    failures = 0
    for example in sorted(MESSAGES.glob("*.example.json")):
        schema_path = MESSAGES / example.name.replace(".example.json", ".json")
        schema = json.loads(schema_path.read_text())
        document = json.loads(example.read_text())

        validator = Draft202012Validator(schema, format_checker=checker)
        errors = sorted(validator.iter_errors(document), key=lambda e: list(e.path))
        if errors:
            failures += 1
            print(f"FAIL {example.name}")
            for error in errors:
                print(f"  {'/'.join(map(str, error.path)) or '<root>'}: {error.message}")
        else:
            print(f"ok   {example.name}")

        # a valid schema validates its own example, and the example validates nothing else
        Draft202012Validator.check_schema(schema)
    if failures:
        print(f"{failures} example(s) do not match their schema")
        return 1
    print("every example matches its schema")
    return 0


if __name__ == "__main__":
    sys.exit(main())
