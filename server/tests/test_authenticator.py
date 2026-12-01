import base64
import json
import sqlite3

import pytest
from modules.authenticator.service import KEEP, KEEP_SNAPSHOTS

READ = ('authenticator.read',)
WRITE = ('authenticator.write',)
BOTH = READ + WRITE
PATH = '/authenticator/backups'
SNAPSHOTS = '/authenticator/snapshots'


def envelope(n=1):
    enc = lambda b: base64.b64encode(b).decode('ascii')
    marker = n.to_bytes(4, 'big')
    return dict(version=1, kdf='PBKDF2-HMAC-SHA256', iterations=600000,
                salt=enc(bytes(16)), nonce=enc(marker * 3), ciphertext=enc(marker * 16))


def test_backup_roundtrip_and_permissions(rpc, database):
    value = envelope()
    assert rpc(PATH, 'POST', value)['status'] == 403
    assert rpc(PATH, 'POST', value, READ)['status'] == 403
    saved = rpc(PATH, 'POST', value, WRITE)
    assert saved['status'] == 200
    ident = saved['body']['id']
    assert rpc(PATH, capabilities=WRITE)['status'] == 403
    assert rpc(PATH + '/' + ident, capabilities=READ)['body']['envelope'] == value
    items = rpc(PATH, capabilities=READ)['body']['items']
    assert len(items) == 1 and 'envelope' not in items[0]
    assert rpc(PATH, 'POST', value, WRITE)['body'] == saved['body']
    assert len(rpc(PATH, capabilities=READ)['body']['items']) == 1
    with sqlite3.connect(database) as db:
        schema = db.execute("SELECT sql FROM sqlite_master WHERE name='authenticator_backups'").fetchone()[0]
        assert 'password' not in schema and 'secret' not in schema


@pytest.mark.parametrize('field,value', [('version', True), ('version', 2), ('iterations', 1),
    ('kdf', 'plaintext'), ('salt', 'bad'), ('nonce', ''), ('ciphertext', 'a' * 140000),
    ('ciphertext', base64.b64encode(b'tiny').decode()), ('account', 'must not be accepted')])
def test_rejects_unbounded_or_plaintext_payloads(rpc, field, value):
    data = envelope()
    data[field] = value
    assert rpc(PATH, 'POST', data, WRITE)['status'] == 400
    assert rpc(PATH, capabilities=READ)['body']['items'] == []


def test_retention_and_missing(rpc):
    first = None
    for n in range(KEEP + 3):
        result = rpc(PATH, 'POST', envelope(n), WRITE)
        assert result['status'] == 200
        first = first or result['body']['id']
    assert len(rpc(PATH, capabilities=READ)['body']['items']) == KEEP
    assert rpc(PATH + '/' + first, capabilities=READ)['status'] == 404


def test_manual_version_roundtrip_and_independent_retention(rpc):
    early = envelope()
    automatic = rpc(PATH, 'POST', early, WRITE)['body']
    assert rpc(SNAPSHOTS, 'POST', early, READ)['status'] == 403
    snapshot = rpc(SNAPSHOTS, 'POST', early, WRITE)['body']
    assert snapshot['kind'] == 'snapshot' and snapshot['id'] != automatic['id']
    assert rpc(SNAPSHOTS, 'POST', early, WRITE)['body'] == snapshot
    assert 'envelope' not in snapshot
    for index in range(2, KEEP + 2):
        assert rpc(PATH, 'POST', envelope(index), WRITE)['status'] == 200
    assert rpc(PATH + '/' + automatic['id'], capabilities=READ)['status'] == 404
    assert rpc(PATH + '/' + snapshot['id'], capabilities=READ)['body']['envelope'] == early
    for index in range(2, KEEP_SNAPSHOTS + 2):
        assert rpc(SNAPSHOTS, 'POST', envelope(index), WRITE)['status'] == 200
    items = rpc(PATH, capabilities=READ)['body']['items']
    assert sum(item['kind'] == 'automatic' for item in items) == KEEP
    assert sum(item['kind'] == 'snapshot' for item in items) == KEEP_SNAPSHOTS
    assert rpc(PATH + '/' + snapshot['id'], capabilities=READ)['status'] == 404
    malformed = dict(early, name='must stay encrypted')
    assert rpc(SNAPSHOTS, 'POST', malformed, WRITE)['status'] == 400


def test_authenticator_permission_upgrade_keeps_other_features(tmp_path):
    from test_ssh_gateway import registration, key
    root, authorized = tmp_path / 'data', tmp_path / '.ssh/authorized_keys'
    ident = registration.enroll(root, authorized, key(), 'Phone', ['system.read', 'finance.read'])
    original = authorized.read_text()
    registration.enroll(root, authorized, key(), 'Android', BOTH, add_capabilities=True)
    record = json.loads((root / 'devices' / (ident + '.json')).read_text())
    assert set(record['capabilities']) == set(BOTH) | {'system.read', 'finance.read'}
    assert authorized.read_text() == original and record['name'] == 'Phone'
