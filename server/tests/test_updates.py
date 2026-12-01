from argparse import Namespace
from contextlib import contextmanager
import hashlib
import io
import json

import pytest

from database import connect
from service import handle
import ssh_gateway
import updates


@pytest.fixture
def package(tmp_path):
    apk = tmp_path / 'myserver.apk'
    apk.write_bytes(b'PK\x03\x04owned signed artifact\x00\xff\n' * 100)
    value = dict(schema=2, source='server', branch='main', version_code=100034, version_name='1.14.0',
                 min_sdk=26, package_name='app.thoughts.mobile', size=apk.stat().st_size,
                 sha256=hashlib.sha256(apk.read_bytes()).hexdigest(), certificate_sha256='a' * 64)
    manifest = tmp_path / 'update.json'
    manifest.write_text(json.dumps(value))
    return apk, manifest, value


def request(database, path='/system/updates', method='GET', body=None, capabilities=('system.read',)):
    return handle(dict(path=path, method=method, body=body), capabilities, database)


def test_server_catalog_is_explicit_private_and_idempotent(database, package):
    apk, manifest, value = package
    assert request(database)['body'] == dict(items=[])
    saved = updates.publish(database, apk, manifest)
    assert request(database)['body']['items'] == [saved]
    assert saved['id'] == value['sha256'] and 'published_at' in saved
    assert updates.publish(database, apk, manifest) == saved
    with connect(database) as connection:
        assert connection.execute("SELECT count(*) FROM inbox_items WHERE state='ready'").fetchone()[0] == 1
    assert request(database, capabilities=('inbox.read',))['status'] == 403
    assert request(database, method='POST', body=value)['status'] == 403


@pytest.mark.parametrize('changes', [dict(source='github'), dict(schema=1), dict(package_name='foreign.app'),
    dict(size=-1), dict(version_code=True), dict(version_code=0), dict(min_sdk=1), dict(branch=''),
    dict(branch='a\nb'), dict(certificate_sha256='invalid'), dict(sha256='../outside')])
def test_invalid_manifests_never_create_update_or_inbox_data(database, package, changes):
    apk, manifest, value = package
    manifest.write_text(json.dumps(dict(value, **changes)))
    with pytest.raises(ValueError):
        updates.publish(database, apk, manifest)
    assert request(database)['body']['items'] == []
    with connect(database) as connection:
        assert connection.execute('SELECT count(*) FROM inbox_items').fetchone()[0] == 0


def test_artifact_hash_and_duplicate_version_cannot_be_replaced(database, package):
    apk, manifest, value = package
    updates.publish(database, apk, manifest)
    apk.write_bytes(apk.read_bytes() + b'replaced')
    with pytest.raises(ValueError, match='不一致'):
        updates.publish(database, apk, manifest)
    manifest.write_text(json.dumps(dict(value, size=apk.stat().st_size, sha256=hashlib.sha256(apk.read_bytes()).hexdigest())))
    with pytest.raises(ValueError, match='版本号'):
        updates.publish(database, apk, manifest)
    assert len(request(database)['body']['items']) == 1


def test_published_attachment_is_pinned_until_owner_withdraws(database, package):
    apk, manifest, value = package
    release = updates.publish(database, apk, manifest)
    with connect(database) as connection:
        row = connection.execute('SELECT * FROM app_updates').fetchone()
    path = '/inbox/items/' + row['item_id']
    assert request(database, path, 'DELETE', capabilities=('inbox.write',))['status'] == 409
    updates.run(Namespace(update_command='withdraw', id=release['id']), database)
    assert request(database)['body']['items'] == []
    assert request(database, path, 'DELETE', capabilities=('inbox.write',))['status'] == 200


def test_server_updates_cannot_accidentally_change_signing_identity(database, package):
    apk, manifest, value = package
    updates.publish(database, apk, manifest)
    apk.write_bytes(apk.read_bytes() + b'new build')
    manifest.write_text(json.dumps(dict(value, version_code=value['version_code'] + 1,
        size=apk.stat().st_size, sha256=hashlib.sha256(apk.read_bytes()).hexdigest(), certificate_sha256='b' * 64)))
    with pytest.raises(ValueError, match='签名'):
        updates.publish(database, apk, manifest)
    assert len(request(database)['body']['items']) == 1


def test_apk_changed_during_import_cannot_enter_catalog(database, package, monkeypatch):
    from modules.inbox import cli
    apk, manifest, value = package
    original = cli.put
    def change_then_put(args, target):
        apk.write_bytes(apk.read_bytes() + b'concurrent replacement')
        return original(args, target)
    monkeypatch.setattr(cli, 'put', change_then_put)
    with pytest.raises(ValueError, match='已变化'):
        updates.publish(database, apk, manifest)
    assert request(database)['body']['items'] == []


def test_binary_update_download_uses_only_published_artifacts_and_system_read(database, package, monkeypatch):
    apk, manifest, value = package
    release = updates.publish(database, apk, manifest)
    capabilities = ['system.read']
    @contextmanager
    def authorized(device):
        yield dict(capabilities=capabilities)
    monkeypatch.setattr(ssh_gateway, 'authorized_operation', authorized)
    monkeypatch.setattr(ssh_gateway, 'database_path', lambda: database)
    def transfer(header):
        output = io.BytesIO()
        ssh_gateway.process_transfer('device', io.BytesIO(json.dumps(header).encode() + b'\n'), output)
        reply, _, data = output.getvalue().partition(b'\n')
        return json.loads(reply), data
    header = dict(op='update-download', release=release['id'], offset=11, length=123)
    reply, data = transfer(header)
    assert reply['status'] == 200 and reply['body']['offset'] == 11 and reply['body']['sha256'] == value['sha256']
    assert data == apk.read_bytes()[11:134]
    capabilities[:] = ['inbox.read']
    assert transfer(header)[0]['status'] == 403
    capabilities[:] = ['system.read']
    assert transfer(dict(header, release='b' * 64))[0]['status'] == 404
    assert transfer(dict(header, release='../outside'))[0]['status'] == 400
    assert transfer(dict(header, length=4 * 1024 * 1024 + 1))[0]['status'] == 400
    assert transfer(dict(header, length=True))[0]['status'] == 400
    assert transfer(dict(header, offset=value['size'], length=1))[0]['status'] == 416


def test_full_backup_restores_catalog_and_downloadable_published_apk(database, package, tmp_path):
    from backups import full_backup, unpack_backup
    apk, manifest, value = package
    release = updates.publish(database, apk, manifest)
    archive = tmp_path / 'backup.tar'
    full_backup(database, archive)
    restored = unpack_backup(archive, tmp_path / 'restored')
    target = restored / 'myserver.sqlite'
    assert request(target)['body']['items'] == [release]
    output = io.BytesIO()
    with connect(target) as connection:
        updates.transfer(connection, target, dict(op='update-download', release=release['id'], offset=0,
                         length=value['size']), io.BytesIO(), output, lambda body: None)
    assert output.getvalue() == apk.read_bytes()
