"""The server never receives OTP seeds, account labels or backup passwords."""
import base64
import binascii
from contextlib import contextmanager
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
from datetime import datetime, timezone

from database import now
from rpc import Reply, Route, RpcError

CAPABILITIES = {'authenticator.read', 'authenticator.write'}
VERSION_TABLES = {'automatic': 'authenticator_backups', 'snapshot': 'authenticator_snapshots'}
PAGE_SIZE = 50
LEGACY_DISPLAY = 1000
MAX_LIMIT = 2**31 - 1
MAX_CIPHERTEXT = 64 * 1024 + 16
MEDIA_MAX_BYTES = 8 * 1024 * 1024
MEDIA_CHUNK = 4 * 1024 * 1024
MEDIA_QUOTA = 512 * 1024 * 1024
MEDIA_MIN_FREE = 64 * 1024 * 1024
OCR_MAX_BYTES = 4 * 1024 * 1024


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
    connection.execute('''CREATE TABLE IF NOT EXISTS authenticator_media(
        id TEXT PRIMARY KEY, bytes INTEGER NOT NULL, created_at TEXT NOT NULL)''')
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
            Route('authenticator.write', 'PUT', '/authenticator/retention', set_retention),
            Route('authenticator.read', 'POST', '/authenticator/media/missing', missing_media)]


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


def _media_id(value):
    if not isinstance(value, str) or not re.fullmatch('[a-f0-9]{64}', value):
        raise RpcError('加密媒体标识无效')
    return value


def _media_root(database):
    directory = Path(database).resolve().parent / 'authenticator_media'
    directory.mkdir(mode=0o700, exist_ok=True)
    for name in ('objects', 'uploads'):
        (directory / name).mkdir(mode=0o700, exist_ok=True)
    return directory


@contextmanager
def _media_lock(database, exclusive=True):
    directory = _media_root(database)
    descriptor = os.open(directory / 'storage.lock', os.O_CREAT | os.O_RDWR, 0o600)
    with os.fdopen(descriptor, 'a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX if exclusive else fcntl.LOCK_SH)
        yield directory


def _media_quota():
    raw = os.environ.get('MYSERVER_AUTH_MEDIA_QUOTA_BYTES')
    if raw is None:
        return MEDIA_QUOTA
    try:
        value = int(raw)
    except ValueError:
        raise RpcError('媒体配额配置无效', 500) from None
    if value < 1:
        raise RpcError('媒体配额配置无效', 500)
    return value


def missing_media(connection, request):
    data = request.payload()
    if set(data) != {'ids'} or not isinstance(data['ids'], list) or len(data['ids']) > 512:
        raise RpcError('媒体清单无效')
    ids = [_media_id(item) for item in data['ids']]
    missing = []
    seen = set()
    with _media_lock(request.database, False) as directory:
        for ident in ids:
            if ident in seen:
                continue
            seen.add(ident)
            row = connection.execute('SELECT bytes FROM authenticator_media WHERE id=?', (ident,)).fetchone()
            path = directory / 'objects' / ident
            if not row or not path.is_file() or path.stat().st_size != row['bytes']:
                missing.append(ident)
    return Reply(dict(missing=missing))


def transfer_header(value):
    if not isinstance(value, dict) or value.get('op') not in ('vault-media-upload', 'vault-media-download', 'vault-doc-ocr'):
        raise RpcError('传输头无效')
    if value['op'] == 'vault-doc-ocr':
        if set(value) != {'op', 'length'}:
            raise RpcError('传输头无效')
        length = value['length']
        if type(length) is not int or not 1 <= length <= OCR_MAX_BYTES:
            raise RpcError('证件识别图片大小无效')
        return value
    ident = _media_id(value.get('id'))
    if value['op'] == 'vault-media-upload':
        if set(value) != {'op', 'id', 'size', 'offset', 'length'}:
            raise RpcError('传输头无效')
        size, offset, length = value['size'], value['offset'], value['length']
        if type(size) is not int or not 1 <= size <= MEDIA_MAX_BYTES:
            raise RpcError('加密媒体大小超出上限')
        if type(offset) is not int or type(length) is not int or offset < 0 or not 0 <= length <= MEDIA_CHUNK or offset + length > size:
            raise RpcError('加密媒体传输范围无效')
    else:
        if set(value) != {'op', 'id', 'offset', 'length'}:
            raise RpcError('传输头无效')
        offset, length = value['offset'], value['length']
        if type(offset) is not int or type(length) is not int or offset < 0 or not 0 <= length <= MEDIA_CHUNK:
            raise RpcError('加密媒体传输范围无效')
    return value


def transfer(connection, database, header, source, output, reply):
    data = transfer_header(header)
    if data['op'] == 'vault-doc-ocr':
        reply(dict(offset=0))
        buf = bytearray()
        remaining = data['length']
        while remaining:
            block = source.read(min(65536, remaining))
            if not block:
                raise RpcError('识别图片不完整，请重试', 400)
            buf.extend(block)
            remaining -= len(block)
        from modules.authenticator.doc_ocr import run_ocr
        try:
            parsed = run_ocr(bytes(buf), database)
        except Exception as exc:
            raise RpcError('证件自动识别失败，请检查服务端 OCR 环境或重试', 503) from exc
        reply(dict(ok=True, parsed=parsed))
        return
    ident = data['id']
    with _media_lock(database, data['op'] == 'vault-media-upload') as directory:
        obj = directory / 'objects' / ident
        if data['op'] == 'vault-media-upload':
            if obj.is_file():
                existing_size = obj.stat().st_size
                if existing_size != data['size']:
                    raise RpcError('加密媒体大小冲突', 409)
                reply(dict(offset=data['offset']))
                remaining = data['length']
                while remaining:
                    block = source.read(min(65536, remaining))
                    if not block:
                        raise RpcError('媒体块不完整，请重试', 400)
                    remaining -= len(block)
                with connection:
                    connection.execute('INSERT OR IGNORE INTO authenticator_media VALUES(?,?,?)',
                                       (ident, data['size'], now()))
                next_offset = data['offset'] + data['length']
                reply(dict(offset=next_offset, done=next_offset == data['size'], id=ident, bytes=data['size']))
                return
            used = connection.execute('SELECT coalesce(sum(bytes),0) FROM authenticator_media').fetchone()[0]
            if used + data['size'] > _media_quota():
                raise RpcError('加密媒体存储配额不足', 507)
            if shutil.disk_usage(Path(database).parent).free < data['length'] + MEDIA_MIN_FREE:
                raise RpcError('服务器空间不足，请释放空间后重试', 507)
            part = directory / 'uploads' / (ident + '.part')
            if data['offset'] == 0:
                fd = os.open(part, os.O_CREAT | os.O_TRUNC | os.O_RDWR, 0o600)
                os.close(fd)
            elif not part.is_file() or part.stat().st_size != data['offset']:
                raise RpcError('上传位置已变化，请重试', 409)
            reply(dict(offset=data['offset']))
            with part.open('r+b') as target:
                target.seek(data['offset'])
                try:
                    remaining = data['length']
                    while remaining:
                        block = source.read(min(65536, remaining))
                        if not block:
                            raise RpcError('媒体块不完整，请重试', 400)
                        target.write(block)
                        remaining -= len(block)
                    target.flush()
                    os.fsync(target.fileno())
                except BaseException:
                    target.truncate(data['offset'])
                    raise
            next_offset = data['offset'] + data['length']
            if next_offset == data['size']:
                digest = hashlib.sha256()
                with part.open('rb') as check:
                    for chunk in iter(lambda: check.read(65536), b''):
                        digest.update(chunk)
                if digest.hexdigest() != ident:
                    part.unlink(missing_ok=True)
                    raise RpcError('加密媒体校验失败', 400)
                os.chmod(part, 0o600)
                os.replace(part, obj)
                with connection:
                    connection.execute('INSERT OR IGNORE INTO authenticator_media VALUES(?,?,?)',
                                       (ident, data['size'], now()))
                reply(dict(offset=next_offset, done=True, id=ident, bytes=data['size']))
            else:
                reply(dict(offset=next_offset, done=False))
        else:
            row = connection.execute('SELECT bytes FROM authenticator_media WHERE id=?', (ident,)).fetchone()
            if not row or not obj.is_file() or obj.stat().st_size != row['bytes']:
                raise RpcError('加密媒体不存在', 404)
            if data['offset'] + data['length'] > row['bytes']:
                raise RpcError('媒体传输范围超出大小', 416)
            reply(dict(length=data['length'], size=row['bytes'], offset=data['offset'], sha256=ident))
            with obj.open('rb') as handle:
                handle.seek(data['offset'])
                remaining = data['length']
                while remaining:
                    block = handle.read(min(65536, remaining))
                    if not block:
                        raise OSError('Unexpected EOF')
                    output.write(block)
                    remaining -= len(block)
                output.flush()
