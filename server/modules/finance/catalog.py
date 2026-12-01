"""Shared source presets, also bundled into the Android APK at build time."""
import json
from pathlib import Path
import re

CATALOG = json.loads(Path(__file__).with_name('sources.json').read_text())
if not isinstance(CATALOG, list) or not CATALOG:
    raise ValueError('Financial source catalog must be a nonempty list')
seen = set()
for entry in CATALOG:
    if (not isinstance(entry, dict) or not re.fullmatch(r'[a-z0-9_-]{1,64}', entry.get('id', ''))
            or entry['id'] in seen or not isinstance(entry.get('name'), str) or not entry['name'].strip()
            or entry.get('kind') not in {'wallet', 'bank', 'investment', 'custom'}
            or not isinstance(entry.get('aliases'), list)
            or any(not isinstance(alias, str) or not alias.strip() for alias in entry['aliases'])):
        raise ValueError('Invalid or duplicate financial source preset')
    seen.add(entry['id'])
BRANDS = frozenset(seen)
