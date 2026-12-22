#!/usr/bin/env python3
"""Compare the Lurk settings in a patched APK with the stored copy, tests/shared/registry/<app>.json.

Usage: python3 tests/verify_registry.py <app> <patched.apk>

The host checks (test_settings, test_strings) read the stored copy, so a copy that is behind the patches lets a text
without a translation pass. A default that changes for people who already use the setting is the other thing this
catches: shipped defaults stay (AGENTS.md). For each setting the APK has:
  - a default that differs from the stored one fails, by name;
  - any other difference, or a setting the copy doesn't have, fails with the command that refreshes it.
Settings only the copy has are fine: the APK may have been patched with a selection.
"""
import json
import sys
import zipfile
from pathlib import Path

sys.dont_write_bytecode = True
ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'tests/shared'))
from test_settings import registry_from_apk  # noqa: E402


def compare(app, built, stored):
    """The problems, as lines."""
    known = {entry['key']: entry for entry in stored['settings']}
    problems, stale = [], []
    for entry in built['settings']:
        old = known.get(entry['key'])
        if old is None:
            stale.append(f'{entry["key"]} is new')
        elif old['default'] != entry['default']:
            problems.append(f'{app} {entry["key"]}: the default changed from {old["default"]!r} to {entry["default"]!r}. '
                            'Shipped defaults stay; if this one was decided, refresh the stored copy')
        elif old != entry:
            fields = sorted(name for name in {*old, *entry} if old.get(name) != entry.get(name))
            stale.append(f'{entry["key"]}: {", ".join(fields)}')
    if stale:
        problems.append(f'{app}: tests/shared/registry/{app}.json is behind the patches ({"; ".join(stale)}). '
                        'Run: python3 tests/shared/test_settings.py --update <apk with every patch>')
    return problems


def main(argv):
    if len(argv) != 2:
        raise SystemExit(__doc__.strip().split('\n\n')[1])
    app, apk = argv
    try:
        built = json.loads(registry_from_apk(apk))
    except (zipfile.BadZipFile, OSError) as e:
        raise SystemExit(f'{apk}: {e}')
    stored = json.loads((ROOT / f'tests/shared/registry/{app}.json').read_text(encoding='utf-8'))
    problems = compare(app, built, stored)
    if problems:
        raise SystemExit('\n'.join(problems))
    print(f'PASS {app}: {len(built["settings"])} settings and their defaults match the stored registry')


if __name__ == '__main__':
    main(sys.argv[1:])
