#!/usr/bin/env python3
"""Offline recovery tool for myserver authenticator & recovery-credential backups."""
import argparse
import base64
import getpass
import hashlib
import json
from pathlib import Path
import subprocess
import sys

ITERATIONS = 600000


def derive_key(password: str, salt: bytes) -> bytes:
    encoded = password.encode('utf-8')
    if len(salt) != 16 or not 12 <= len(encoded) <= 256 and not 12 <= len(password) <= 256:
        raise ValueError('Backup passphrase must be 12-256 characters.')
    return hashlib.pbkdf2_hmac('sha256', encoded, salt, ITERATIONS, dklen=32)


def open_envelope(envelope: dict, password: str) -> dict:
    try:
        from cryptography.hazmat.primitives.ciphers.aead import AESGCM
    except ImportError as exc:
        raise RuntimeError(
            'Missing Python package "cryptography". Install with: pip install cryptography'
        ) from exc

    if (
        envelope.get('version') != 1
        or envelope.get('kdf') != 'PBKDF2-HMAC-SHA256'
        or envelope.get('iterations') != ITERATIONS
    ):
        raise ValueError('Unsupported backup envelope format.')

    salt_b64 = envelope['salt']
    salt = base64.b64decode(salt_b64, validate=True)
    nonce = base64.b64decode(envelope['nonce'], validate=True)
    ciphertext = base64.b64decode(envelope['ciphertext'], validate=True)
    if len(salt) != 16 or len(nonce) != 12 or len(ciphertext) < 16:
        raise ValueError('Invalid backup envelope lengths.')

    aad = f'myserver-authenticator-backup-v1|PBKDF2-HMAC-SHA256|{ITERATIONS}|{salt_b64}'.encode('utf-8')
    key = hashlib.pbkdf2_hmac('sha256', password.encode('utf-8'), salt, ITERATIONS, dklen=32)
    plain = AESGCM(key).decrypt(nonce, ciphertext, aad)
    return json.loads(plain.decode('utf-8'))


def fetch_from_ssh(target: str, version_id: str | None) -> dict:
    if target.startswith('-'):
        raise ValueError('Invalid SSH target.')
    if not version_id:
        listing = subprocess.check_output(
            [
                'ssh',
                target,
                'python3 -S ~/.local/share/myserver/app/cli.py authenticator list 2>/dev/null || '
                'python3 -S -c "import json, sqlite3; from pathlib import Path; '
                'db = sqlite3.connect(Path.home() / \'.local/share/myserver/data/myserver.db\'); '
                'rows = db.execute(\'SELECT id, created_at, kind FROM (SELECT id, created_at, \'automatic\' AS kind FROM authenticator_backups UNION ALL SELECT id, created_at, \'snapshot\' AS kind FROM authenticator_snapshots) ORDER BY created_at DESC LIMIT 1\').fetchall(); '
                'print(json.dumps(rows))"',
            ],
            text=True,
        )
        rows = json.loads(listing)
        if not rows:
            raise RuntimeError('No authenticator backup found on server.')
        version_id = rows[0][0]
    raw = subprocess.check_output(
        [
            'ssh',
            target,
            f'python3 -S -c "import json, sqlite3; from pathlib import Path; '
            f'db = sqlite3.connect(Path.home() / \'.local/share/myserver/data/myserver.db\'); '
            f'row = db.execute(\'SELECT envelope FROM authenticator_backups WHERE id = ? UNION ALL SELECT envelope FROM authenticator_snapshots WHERE id = ? LIMIT 1\', ({version_id!r}, {version_id!r})).fetchone(); '
            f'print(row[0])"',
        ],
        text=True,
    )
    return json.loads(raw)


def format_plain(data: dict) -> str:
    lines = []
    accounts = data.get('accounts', [])
    secrets = data.get('secrets', [])
    lines.append(f'=== 2FA Accounts ({len(accounts)}) ===')
    for acc in accounts:
        title = f"{acc.get('issuer', '')} / {acc.get('name', '')}".strip(' /')
        lines.append(
            f"- {title} [{acc.get('type', 'totp')} {acc.get('algorithm', 'SHA1')} "
            f"{acc.get('digits', 6)}d/{acc.get('period', 30)}s] secret={acc.get('secret')}"
        )
    lines.append('')
    lines.append(f'=== Recovery Secrets ({len(secrets)}) ===')
    for entry in secrets:
        lines.append(f"* {entry.get('title', '')}")
        if entry.get('note'):
            lines.append(f"  note: {entry['note']}")
        for field in entry.get('fields', []):
            kind = field.get('kind')
            label = field.get('label', '')
            if kind == 'secret':
                lines.append(f"  [{label}] {field.get('value', '')}")
            elif kind == 'checklist':
                lines.append(f"  [{label}]")
                for item in field.get('items', []):
                    mark = 'x' if item.get('used') else ' '
                    lines.append(f"    [{mark}] {item.get('value', '')}")
            elif kind == 'words':
                words = [f"{i + 1}:{w}" for i, w in enumerate(field.get('words', []))]
                lines.append(f"  [{label}] " + ' '.join(words))
            elif kind == 'kv':
                lines.append(f"  [{label}]")
                for row in field.get('rows', []):
                    lines.append(f"    {row.get('k', '')}: {row.get('v', '')}")
            elif kind == 'block':
                lines.append(f"  [{label}]")
                for block_line in str(field.get('value', '')).splitlines():
                    lines.append(f"    {block_line}")
    cards = data.get('cards', [])
    if cards:
        lines.append('')
        lines.append(f'=== Bank Cards ({len(cards)}) ===')
        for card in cards:
            header = card.get('title', '')
            meta = ' '.join(p for p in (card.get('bank_id', ''), card.get('network', '')) if p)
            if meta:
                header = f'{header} ({meta})'
            lines.append(f'* {header}')
            if card.get('pan'):
                lines.append(f"  pan: {card['pan']}")
            if card.get('expiry'):
                lines.append(f"  expiry: {card['expiry']}")
            if card.get('cvv'):
                lines.append(f"  cvv: {card['cvv']}")
            if card.get('pin'):
                lines.append(f"  pin: {card['pin']}")
            if card.get('phone'):
                lines.append(f"  phone: {card['phone']}")
            if card.get('note'):
                lines.append(f"  note: {card['note']}")
            for row in card.get('extras', []):
                lines.append(f"  {row.get('k', '')}: {row.get('v', '')}")
    docs = data.get('documents', [])
    if docs:
        lines.append('')
        lines.append(f'=== Documents ({len(docs)}) ===')
        for doc in docs:
            header = doc.get('title', '')
            if doc.get('kind'):
                header = f"{header} ({doc['kind']})"
            lines.append(f'* {header}')
            for key in ('holder', 'holder_en', 'number', 'birth_date', 'issued', 'expiry', 'authority', 'note'):
                if doc.get(key):
                    lines.append(f'  {key}: {doc[key]}')
            for row in doc.get('extras', []):
                lines.append(f"  {row.get('k', '')}: {row.get('v', '')}")
            for scan in doc.get('scans', []):
                lines.append(f"  [scan: {scan.get('label', '')}] sha256={scan.get('cipher_sha256', '')} ({scan.get('cipher_bytes', 0)} bytes)")
    return '\n'.join(lines)


def main() -> int:
    parser = argparse.ArgumentParser(description='Decrypt a myserver authenticator backup locally.')
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument('--file', type=Path, help='Path to a downloaded backup envelope JSON file.')
    source.add_argument('--ssh', help='SSH target host to fetch the latest backup envelope from.')
    parser.add_argument('--id', help='Specific backup SHA-256 ID when using --ssh.')
    parser.add_argument('--json', action='store_true', help='Output decrypted JSON instead of summary text.')
    args = parser.parse_args()

    if args.file:
        envelope = json.loads(args.file.read_text(encoding='utf-8'))
        if 'envelope' in envelope and isinstance(envelope['envelope'], dict):
            envelope = envelope['envelope']
    else:
        envelope = fetch_from_ssh(args.ssh, args.id)

    password = getpass.getpass('Backup passphrase: ')
    data = open_envelope(envelope, password)
    if args.json:
        print(json.dumps(data, ensure_ascii=False, indent=2))
    else:
        print(format_plain(data))
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
