"""Owner-published Android updates backed by immutable, backed-up inbox objects."""
from argparse import Namespace
from contextlib import contextmanager, redirect_stdout
import fcntl
import io
import json
from pathlib import Path
import re

from database import connect, now
from rpc import Reply, RpcError

MAX_APK = 128 * 1024 * 1024


@contextmanager
def owner_operation(database):
    from modules.inbox.cli import operation
    with operation(database), (Path(database).resolve().parent / 'updates.lock').open('a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        yield


def initialize(connection):
    connection.execute('''CREATE TABLE IF NOT EXISTS app_updates(
        id TEXT PRIMARY KEY, branch TEXT NOT NULL, version_code INTEGER NOT NULL,
        metadata TEXT NOT NULL, item_id TEXT NOT NULL, file_id TEXT NOT NULL,
        UNIQUE(branch,version_code))''')
    connection.commit()


def metadata(raw):
    if not isinstance(raw, dict):
        raise ValueError('更新清单无效')
    result = {name: raw.get(name) for name in ('schema', 'source', 'branch', 'version_code',
              'version_name', 'min_sdk', 'package_name', 'sha256', 'size', 'certificate_sha256')}
    if result['schema'] != 2 or result['source'] != 'server' or result['package_name'] != 'app.thoughts.mobile':
        raise ValueError('更新清单的来源或包名无效')
    for field in ('branch', 'version_name'):
        value = result[field]
        if not isinstance(value, str) or not value.strip() or len(value) > (255 if field == 'branch' else 100) or any(ord(c) < 32 for c in value):
            raise ValueError('更新分支或版本名称无效')
    for field, low, high in [('version_code', 1, 2_100_000_000), ('size', 1, MAX_APK), ('min_sdk', 26, 100)]:
        if type(result[field]) is not int or not low <= result[field] <= high:
            raise ValueError('更新版本、大小或系统要求无效')
    for field in ('sha256', 'certificate_sha256'):
        if not isinstance(result[field], str) or not re.fullmatch('[0-9a-f]{64}', result[field]):
            raise ValueError('更新摘要或签名信息无效')
    result['id'] = result['sha256']
    return result


def catalog(connection, request):
    rows = connection.execute('''SELECT u.metadata FROM app_updates u
        JOIN inbox_items i ON i.id=u.item_id JOIN inbox_files f ON f.id=u.file_id AND f.item_id=i.id
        WHERE i.state='ready' ORDER BY u.version_code DESC LIMIT 100''').fetchall()
    return Reply(dict(items=[json.loads(row['metadata']) for row in rows]))


def transfer_header(raw):
    if not isinstance(raw, dict) or set(raw) != {'op', 'release', 'offset', 'length'} or raw['op'] != 'update-download':
        raise RpcError('更新下载请求无效')
    if not isinstance(raw['release'], str) or not re.fullmatch('[0-9a-f]{64}', raw['release']):
        raise RpcError('更新标识无效')
    if type(raw['offset']) is not int or type(raw['length']) is not int or raw['offset'] < 0 or not 1 <= raw['length'] <= 4 * 1024 * 1024:
        raise RpcError('更新下载范围无效')
    return raw


def transfer(connection, database, header, source, output, reply):
    from modules.inbox.service import transfer as inbox_transfer
    data = transfer_header(header)
    row = connection.execute('SELECT * FROM app_updates WHERE id=?', (data['release'],)).fetchone()
    if row is None:
        raise RpcError('此更新已撤回，请重新检查', 404)
    inbox_transfer(connection, database, dict(op='download', item=row['item_id'], file=row['file_id'],
                   offset=data['offset'], length=data['length']), source, output, reply)


def pinned(connection, item_id):
    return connection.execute('SELECT 1 FROM app_updates WHERE item_id=? LIMIT 1', (item_id,)).fetchone() is not None


def publish(database, apk, manifest):
    from modules.inbox.cli import put
    from modules.inbox.service import file_hash, locked
    value = metadata(json.loads(Path(manifest).read_text()))
    apk = Path(apk)
    if not apk.is_file() or apk.stat().st_size != value['size'] or file_hash(apk) != value['sha256']:
        raise ValueError('安装包与更新清单不一致')
    with owner_operation(database):
        with connect(database) as connection:
            existing = connection.execute('SELECT metadata FROM app_updates WHERE id=?', (value['id'],)).fetchone()
            if existing:
                saved = json.loads(existing['metadata'])
                if any(saved.get(k) != v for k, v in value.items()):
                    raise ValueError('相同安装包已有不同的发布清单')
                return saved
            conflict = connection.execute('SELECT 1 FROM app_updates WHERE branch=? AND version_code=?',
                                          (value['branch'], value['version_code'])).fetchone()
            if conflict:
                raise ValueError('同一分支的版本号已发布其他安装包')
            signers = [json.loads(row['metadata'])['certificate_sha256']
                       for row in connection.execute('SELECT metadata FROM app_updates')]
            if any(signer != value['certificate_sha256'] for signer in signers):
                raise ValueError('更新签名与已发布版本不一致，请使用现有签名证书')
        with redirect_stdout(io.StringIO()):
            item = put(Namespace(files=[apk], text='', note='', source='app-update',
                       title=('myserver ' + value['version_name'] + ' · ' + value['branch'])[:240]), database)
        entry = item['files'][0]
        if entry['sha256'] != value['sha256'] or entry['size'] != value['size']:
            raise ValueError('发布期间安装包已变化，请重新发布')
        value['published_at'] = now()
        # Share the inbox commit/delete lock so publication pins a ready object atomically.
        with locked(database), connect(database) as connection, connection:
            ready = connection.execute("SELECT 1 FROM inbox_items WHERE id=? AND state='ready'", (item['id'],)).fetchone()
            if not ready:
                raise ValueError('安装包已移除，请重新发布')
            connection.execute('INSERT INTO app_updates VALUES(?,?,?,?,?,?)', (value['id'], value['branch'],
                               value['version_code'], json.dumps(value, separators=(',', ':')), item['id'], item['files'][0]['id']))
    return value


def configure(parser):
    commands = parser.add_subparsers(dest='update_command', required=True)
    release = commands.add_parser('publish', help='Publish a signed APK with its locally verified manifest')
    release.add_argument('apk', type=Path)
    release.add_argument('manifest', type=Path)
    commands.add_parser('list')
    withdraw = commands.add_parser('withdraw', help='Withdraw a release without deleting its attachment')
    withdraw.add_argument('id')


def run(args, database):
    from modules.inbox.cli import operation
    if args.update_command == 'publish':
        result = publish(database, args.apk, args.manifest)
    elif args.update_command == 'list':
        with connect(database) as connection:
            result = [json.loads(row['metadata']) for row in connection.execute('SELECT metadata FROM app_updates ORDER BY version_code DESC')]
    else:
        if not re.fullmatch('[0-9a-f]{64}', args.id):
            raise ValueError('更新标识无效')
        from modules.inbox.service import locked
        with owner_operation(database), locked(database), connect(database) as connection, connection:
            connection.execute('DELETE FROM app_updates WHERE id=?', (args.id,))
        result = dict(withdrawn=args.id)
    print(json.dumps(result, ensure_ascii=False, indent=2))
