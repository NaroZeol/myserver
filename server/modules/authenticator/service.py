"""The server never receives OTP seeds, account labels or backup passwords."""
import base64
import binascii
import hashlib
import json

from database import now
from rpc import Reply, Route, RpcError

CAPABILITIES = {'authenticator.read', 'authenticator.write'}
KEEP = 500
KEEP_SNAPSHOTS = 500
MAX_CIPHERTEXT = 64 * 1024 + 16


def initialize(connection):
    connection.execute('''CREATE TABLE IF NOT EXISTS authenticator_backups(
        id TEXT PRIMARY KEY, created_at TEXT NOT NULL, envelope TEXT NOT NULL,
        bytes INTEGER NOT NULL)''')
    # A separate retention window also leaves the legacy backup table writable after a rollback.
    connection.execute('''CREATE TABLE IF NOT EXISTS authenticator_snapshots(
        id TEXT PRIMARY KEY, created_at TEXT NOT NULL, envelope TEXT NOT NULL,
        bytes INTEGER NOT NULL)''')
    connection.commit()


def status(connection):
    row = connection.execute('''SELECT count(*) AS backups,max(created_at) AS latest_at
        FROM (SELECT created_at FROM authenticator_backups
              UNION ALL SELECT created_at FROM authenticator_snapshots)''').fetchone()
    return dict(row)


def routes():
    return [Route('authenticator.read', 'GET', '/authenticator/backups', listing),
            Route('authenticator.read', 'GET', r'/authenticator/backups/(?P<ident>[a-f0-9]{64})', detail),
            Route('authenticator.write', 'POST', '/authenticator/backups', save),
            Route('authenticator.write', 'POST', '/authenticator/snapshots', snapshot)]


def validate(payload):
    if set(payload) != {'version', 'kdf', 'iterations', 'salt', 'nonce', 'ciphertext'} or \
            type(payload['version']) is not int or payload['version'] != 1 or \
            payload['kdf'] != 'PBKDF2-HMAC-SHA256' or \
            type(payload['iterations']) is not int or payload['iterations'] != 600000:
        raise RpcError('加密备份格式不受支持')
    for field, minimum, maximum in [('salt', 16, 16), ('nonce', 12, 12), ('ciphertext', 16, MAX_CIPHERTEXT)]:
        value = payload[field]
        if not isinstance(value, str) or len(value) > (maximum + 2) // 3 * 4:
            raise RpcError('加密备份大小无效')
        try:
            raw = base64.b64decode(value, validate=True)
        except (ValueError, binascii.Error):
            raise RpcError('加密备份编码无效') from None
        if not minimum <= len(raw) <= maximum or base64.b64encode(raw).decode('ascii') != value:
            raise RpcError('加密备份大小或编码无效')
    return json.dumps(payload, sort_keys=True, separators=(',', ':'), ensure_ascii=True)


def metadata(row, kind):
    return dict(id=row['id'], created_at=row['created_at'], bytes=row['bytes'], kind=kind)


def listing(connection, request):
    return Reply(dict(items=[metadata(row, row['kind']) for row in connection.execute('''
        SELECT id,created_at,bytes,'automatic' AS kind,rowid AS sequence FROM authenticator_backups
        UNION ALL
        SELECT id,created_at,bytes,'snapshot' AS kind,rowid AS sequence FROM authenticator_snapshots
        ORDER BY created_at DESC,kind DESC,sequence DESC''')]))


def detail(connection, request):
    ident = request.params['ident']
    row = connection.execute('''SELECT *,'automatic' AS kind FROM authenticator_backups WHERE id=?
        UNION ALL SELECT *,'snapshot' AS kind FROM authenticator_snapshots WHERE id=?''',
                             (ident, ident)).fetchone()
    if row is None:
        raise RpcError('备份已不存在，请刷新', 404)
    return Reply(dict(**metadata(row, row['kind']), envelope=json.loads(row['envelope'])))


def save(connection, request):
    return save_version(connection, request, manual=False)


def snapshot(connection, request):
    return save_version(connection, request, manual=True)


def save_version(connection, request, manual):
    encoded = validate(request.payload())
    table = 'authenticator_snapshots' if manual else 'authenticator_backups'
    # Preserve existing automatic backup IDs; a manual copy has its own ID and retention.
    prefix = b'snapshot\0' if manual else b''
    ident = hashlib.sha256(prefix + encoded.encode('ascii')).hexdigest()
    with connection:
        connection.execute(f'INSERT OR IGNORE INTO {table} VALUES(?,?,?,?)',
                           (ident, now(), encoded, len(encoded)))
        connection.execute(f'''DELETE FROM {table} WHERE id NOT IN
            (SELECT id FROM {table} ORDER BY created_at DESC,rowid DESC LIMIT ?)''',
                           (KEEP_SNAPSHOTS if manual else KEEP,))
        row = connection.execute(f'SELECT * FROM {table} WHERE id=?', (ident,)).fetchone()
    if row is None:
        raise RpcError('备份窗口已更新，请重新备份', 409)
    return Reply(metadata(row, 'snapshot' if manual else 'automatic'))
