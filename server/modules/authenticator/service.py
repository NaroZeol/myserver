"""The server never receives OTP seeds, account labels or backup passwords."""
import base64
import binascii
import hashlib
import json
import re
from datetime import datetime, timezone

from database import now
from rpc import Reply, Route, RpcError

CAPABILITIES = {'authenticator.read', 'authenticator.write'}
VERSION_TABLES = {'automatic': 'authenticator_backups', 'snapshot': 'authenticator_snapshots'}
PAGE_SIZE = 50
LEGACY_DISPLAY = 1000
MAX_LIMIT = 2**31 - 1
MAX_CIPHERTEXT = 64 * 1024 + 16


def initialize(connection):
    connection.execute('''CREATE TABLE IF NOT EXISTS authenticator_backups(
        id TEXT PRIMARY KEY, created_at TEXT NOT NULL, envelope TEXT NOT NULL,
        bytes INTEGER NOT NULL)''')
    # A separate retention window also leaves the legacy backup table writable after a rollback.
    connection.execute('''CREATE TABLE IF NOT EXISTS authenticator_snapshots(
        id TEXT PRIMARY KEY, created_at TEXT NOT NULL, envelope TEXT NOT NULL,
        bytes INTEGER NOT NULL)''')
    connection.execute("""CREATE TABLE IF NOT EXISTS authenticator_retention(
        id INTEGER PRIMARY KEY CHECK(id=1), automatic INTEGER, snapshots INTEGER)""")
    for table in VERSION_TABLES.values():
        connection.execute(f'CREATE INDEX IF NOT EXISTS {table}_chronology ON {table}(created_at DESC,id DESC)')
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
            Route('authenticator.write', 'POST', '/authenticator/snapshots', snapshot),
            Route('authenticator.read', 'GET', '/authenticator/versions', versions),
            Route('authenticator.read', 'GET', '/authenticator/retention', retention),
            Route('authenticator.write', 'PUT', '/authenticator/retention', set_retention)]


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


def history_rows(connection, kinds, limit, filters=(), values=()):
    predicate = ' WHERE ' + ' AND '.join(filters) if filters else ''
    rows = []
    for kind in kinds:
        table = VERSION_TABLES[kind]
        rows.extend(connection.execute(
            f"SELECT id,created_at,bytes,? AS kind FROM {table}{predicate}"
            " ORDER BY created_at DESC,id DESC LIMIT ?",
            (kind, *values, limit)))
    return sorted(rows, key=lambda row: (row['created_at'], row['id']), reverse=True)[:limit]


def listing(connection, request):
    rows = history_rows(connection, VERSION_TABLES, LEGACY_DISPLAY)
    return Reply(dict(items=[metadata(row, row['kind']) for row in rows]))


def utc_timestamp(value):
    try:
        # Java Instant uses Z; Python 3.10 accepts the equivalent numeric offset.
        if value.endswith('Z'):
            value = value[:-1] + '+00:00'
        timestamp = datetime.fromisoformat(value)
        if timestamp.tzinfo is None:
            raise ValueError()
        return timestamp.astimezone(timezone.utc).isoformat(timespec='milliseconds')
    except (ValueError, OverflowError):
        raise RpcError('备份日期无效') from None


def versions(connection, request):
    kind = request.query.get('kind', 'all')
    if kind != 'all' and kind not in VERSION_TABLES:
        raise RpcError('备份类型无效')
    kinds = VERSION_TABLES if kind == 'all' else (kind,)
    filters, values = [], []
    start = utc_timestamp(request.query['from']) if 'from' in request.query else None
    end = utc_timestamp(request.query['until']) if 'until' in request.query else None
    if start is not None and end is not None and start >= end:
        raise RpcError('备份日期范围无效')
    if start is not None:
        filters.append('created_at>=?')
        values.append(start)
    if end is not None:
        filters.append('created_at<?')
        values.append(end)
    if 'before' in request.query:
        date, _, ident = request.query['before'].partition(',')
        if not re.fullmatch('[a-f0-9]{64}', ident):
            raise RpcError('备份分页位置无效')
        filters.append('(created_at,id)<(?,?)')
        values.extend((utc_timestamp(date), ident))
    rows = history_rows(connection, kinds, PAGE_SIZE + 1, filters, values)
    items = [metadata(row, row['kind']) for row in rows[:PAGE_SIZE]]
    cursor = ','.join((items[-1]['created_at'], items[-1]['id'])) if len(rows) > PAGE_SIZE else None
    return Reply(dict(items=items, next=cursor))


def retention_limits(connection):
    row = connection.execute('SELECT automatic,snapshots FROM authenticator_retention WHERE id=1').fetchone()
    return dict(row) if row else dict(automatic=None, snapshots=None)


def retention(connection, request):
    return Reply(dict(limits=retention_limits(connection)))


def prune(connection, table, limit):
    if limit is None:
        return
    connection.execute(f"""DELETE FROM {table} WHERE id IN
        (SELECT id FROM {table} ORDER BY created_at DESC,rowid DESC LIMIT -1 OFFSET ?)""", (limit,))


def set_retention(connection, request):
    limits = request.payload()
    if set(limits) != {'automatic', 'snapshots'}:
        raise RpcError('请同时设置自动备份和手动快照的保留数量')
    for value in limits.values():
        if value is not None and (type(value) is not int or not 1 <= value <= MAX_LIMIT):
            raise RpcError('保留数量必须是正整数')
    automatic, snapshots = limits['automatic'], limits['snapshots']
    with connection:
        connection.execute("""INSERT INTO authenticator_retention VALUES(1,?,?)
            ON CONFLICT(id) DO UPDATE SET automatic=excluded.automatic,snapshots=excluded.snapshots""",
                           (automatic, snapshots))
        prune(connection, VERSION_TABLES['automatic'], automatic)
        prune(connection, VERSION_TABLES['snapshot'], snapshots)
    return Reply(dict(limits=limits))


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
    kind = 'snapshot' if manual else 'automatic'
    table = VERSION_TABLES[kind]
    # Preserve existing automatic backup IDs; a manual copy has its own ID and retention.
    prefix = b'snapshot\0' if manual else b''
    ident = hashlib.sha256(prefix + encoded.encode('ascii')).hexdigest()
    with connection:
        connection.execute(f'INSERT OR IGNORE INTO {table} VALUES(?,?,?,?)',
                           (ident, now(), encoded, len(encoded)))
        prune(connection, table, retention_limits(connection)['snapshots' if manual else 'automatic'])
        row = connection.execute(f'SELECT * FROM {table} WHERE id=?', (ident,)).fetchone()
    if row is None:
        raise RpcError('备份窗口已更新，请重新备份', 409)
    return Reply(metadata(row, kind))
