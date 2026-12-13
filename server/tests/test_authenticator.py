import base64
import hashlib
import json
import sqlite3
from urllib.parse import urlencode

import pytest

from database import initialize
from modules.authenticator.service import LEGACY_DISPLAY, PAGE_SIZE

READ = ('authenticator.read',)
WRITE = ('authenticator.write',)
BOTH = READ + WRITE
PATH = '/authenticator/backups'
SNAPSHOTS = '/authenticator/snapshots'
RETENTION = '/authenticator/retention'
VERSIONS = '/authenticator/versions'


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


def test_unlimited_storage_and_bounded_legacy_history(rpc):
    assert rpc(RETENTION, capabilities=READ)['body']['limits'] == dict(automatic=None, snapshots=None)
    for path in (PATH, SNAPSHOTS):
        oldest = rpc(path, 'POST', envelope(), WRITE)['body']['id']
        for n in range(2, 502):
            assert rpc(path, 'POST', envelope(n), WRITE)['status'] == 200
        assert rpc(PATH + '/' + oldest, capabilities=READ)['status'] == 200
    legacy = rpc(PATH, capabilities=READ)['body']['items']
    assert len(legacy) == LEGACY_DISPLAY
    assert all('envelope' not in item for item in legacy)


def test_initialize_preserves_existing_backups_and_retention(database, rpc):
    version = rpc(PATH, 'POST', envelope(), WRITE)['body']
    with sqlite3.connect(database) as db:
        db.execute('DROP TABLE authenticator_retention')
    initialize(database)
    assert rpc(RETENTION, capabilities=READ)['body']['limits'] == dict(automatic=None, snapshots=None)
    assert rpc(PATH, capabilities=READ)['body']['items'] == [version]

    limits = dict(automatic=None, snapshots=80)
    assert rpc(RETENTION, 'PUT', limits, WRITE)['status'] == 200
    initialize(database)
    assert rpc(RETENTION, capabilities=READ)['body']['limits'] == limits
    assert rpc(PATH, capabilities=READ)['body']['items'] == [version]


def test_manual_version_and_retention_permissions(rpc, monkeypatch):
    from modules.authenticator import service
    moment = iter(f'2026-01-01T00:00:{i:02}.000+00:00' for i in range(10))
    monkeypatch.setattr(service, 'now', lambda: next(moment))
    early = envelope()
    automatic = rpc(PATH, 'POST', early, WRITE)['body']
    assert rpc(SNAPSHOTS, 'POST', early, READ)['status'] == 403
    snapshot = rpc(SNAPSHOTS, 'POST', early, WRITE)['body']
    assert snapshot['kind'] == 'snapshot' and snapshot['id'] != automatic['id']
    assert rpc(SNAPSHOTS, 'POST', early, WRITE)['body'] == snapshot
    assert 'envelope' not in snapshot

    limits = dict(automatic=1, snapshots=None)
    assert rpc(RETENTION, 'PUT', limits, READ)['status'] == 403
    assert rpc(RETENTION, capabilities=WRITE)['status'] == 403
    for invalid in (True, 0, -1, 2**31, 3.5, '500'):
        assert rpc(RETENTION, 'PUT', dict(automatic=invalid, snapshots=None), WRITE)['status'] == 400
    assert rpc(RETENTION, 'PUT', dict(automatic=1), WRITE)['status'] == 400
    assert rpc(PATH + '/' + automatic['id'], capabilities=READ)['status'] == 200
    rpc(PATH, 'POST', envelope(2), WRITE)
    assert rpc(RETENTION, 'PUT', limits, WRITE)['body']['limits'] == limits
    assert rpc(PATH + '/' + automatic['id'], capabilities=READ)['status'] == 404
    assert rpc(PATH + '/' + snapshot['id'], capabilities=READ)['body']['envelope'] == early
    rpc(PATH, 'POST', envelope(3), WRITE)
    rpc(SNAPSHOTS, 'POST', envelope(2), WRITE)
    items = rpc(PATH, capabilities=READ)['body']['items']
    assert [item['kind'] for item in items].count('automatic') == 1
    assert [item['kind'] for item in items].count('snapshot') == 2
    assert rpc(RETENTION, 'PUT', dict(automatic=None, snapshots=1), WRITE)['status'] == 200
    assert rpc(PATH + '/' + snapshot['id'], capabilities=READ)['status'] == 404
    assert rpc(SNAPSHOTS, 'POST', envelope(3), WRITE)['status'] == 200
    assert rpc(PATH, 'POST', envelope(4), WRITE)['status'] == 200
    items = rpc(PATH, capabilities=READ)['body']['items']
    assert [item['kind'] for item in items].count('automatic') == 2
    assert [item['kind'] for item in items].count('snapshot') == 1
    assert rpc(SNAPSHOTS, 'POST', dict(early, name='must stay encrypted'), WRITE)['status'] == 400


def test_retention_keeps_latest_insert_at_same_timestamp(rpc, monkeypatch):
    from modules.authenticator import service
    monkeypatch.setattr(service, 'now', lambda: '2026-01-01T17:00:00.000+00:00')
    assert rpc(RETENTION, 'PUT', dict(automatic=1, snapshots=None), WRITE)['status'] == 200
    earlier, later = sorted((envelope(1), envelope(2)), key=lambda value:
        hashlib.sha256(service.validate(value).encode('ascii')).hexdigest(), reverse=True)
    assert rpc(PATH, 'POST', earlier, WRITE)['status'] == 200
    saved = rpc(PATH, 'POST', later, WRITE)
    assert saved['status'] == 200
    assert rpc(PATH, capabilities=READ)['body']['items'] == [saved['body']]


def test_versions_page_with_ties_and_local_date_filter(rpc, monkeypatch):
    from modules.authenticator import service
    monkeypatch.setattr(service, 'now', lambda: '2026-01-01T17:00:00.000+00:00')
    for n in range(PAGE_SIZE + 2):
        assert rpc(SNAPSHOTS if n % 2 else PATH, 'POST', envelope(n), WRITE)['status'] == 200
    first = rpc(VERSIONS, capabilities=READ)['body']
    assert len(first['items']) == PAGE_SIZE and first['next']
    monkeypatch.setattr(service, 'now', lambda: '2026-01-02T00:00:00.000+00:00')
    rpc(PATH, 'POST', envelope(PAGE_SIZE + 2), WRITE)
    next_page = rpc(VERSIONS + '?' + urlencode({'before': first['next']}), capabilities=READ)['body']
    assert len(next_page['items']) == 2 and next_page['next'] is None
    assert len({item['id'] for item in first['items'] + next_page['items']}) == PAGE_SIZE + 2
    filtered = rpc(VERSIONS + '?' + urlencode({
        'kind': 'snapshot', 'from': '2026-01-02T00:00:00+08:00', 'until': '2026-01-02T02:00:00+08:00',
    }), capabilities=READ)['body']
    assert len(filtered['items']) == (PAGE_SIZE + 2) // 2
    assert all(item['kind'] == 'snapshot' for item in filtered['items'])
    utc = rpc(VERSIONS + '?' + urlencode({
        'kind': 'snapshot', 'from': '2026-01-01T16:00:00Z', 'until': '2026-01-01T18:00:00Z',
    }), capabilities=READ)['body']
    assert filtered == utc
    assert rpc(VERSIONS + '?' + urlencode({'from': '2026-01-02T00:00:00'}), capabilities=READ)['status'] == 400
    assert rpc(VERSIONS + '?' + urlencode({
        'from': '2026-01-02T00:00:00Z', 'until': '2026-01-01T00:00:00Z',
    }), capabilities=READ)['status'] == 400
    assert rpc(VERSIONS + '?before=broken', capabilities=READ)['status'] == 400
    assert rpc(VERSIONS + '?kind=other', capabilities=READ)['status'] == 400


def test_authenticator_permission_upgrade_keeps_other_features(tmp_path):
    from test_ssh_gateway import registration, key
    root, authorized = tmp_path / 'data', tmp_path / '.ssh/authorized_keys'
    ident = registration.enroll(root, authorized, key(), 'Phone', ['system.read', 'finance.read'])
    original = authorized.read_text()
    registration.enroll(root, authorized, key(), 'Android', BOTH, add_capabilities=True)
    record = json.loads((root / 'devices' / (ident + '.json')).read_text())
    assert set(record['capabilities']) == set(BOTH) | {'system.read', 'finance.read'}
    assert authorized.read_text() == original and record['name'] == 'Phone'


def test_encrypted_media_missing_upload_download_and_permissions(rpc, database, tmp_path):
    import io
    from modules.authenticator import service as auth_service
    from rpc import RpcError
    from database import connect

    payload = b'\x01\x02encrypted-scan-blob' * 64
    digest = hashlib.sha256(payload).hexdigest()
    assert rpc('/authenticator/media/missing', 'POST', dict(ids=[digest]), WRITE)['status'] == 403
    assert rpc('/authenticator/media/missing', 'POST', dict(ids=[digest]), READ)['body']['missing'] == [digest]
    assert rpc('/authenticator/media/missing', 'POST', dict(ids=['bad']), READ)['status'] == 400

    up_hdr = dict(op='vault-media-upload', id=digest, size=len(payload), offset=0, length=len(payload))
    dl_hdr = dict(op='vault-media-download', id=digest, offset=0, length=len(payload))
    assert auth_service.transfer_header(up_hdr)['id'] == digest
    assert auth_service.transfer_header(dl_hdr)['id'] == digest

    replies = []
    with connect(database) as db:
        auth_service.transfer(db, database, up_hdr, io.BytesIO(payload), io.BytesIO(), replies.append)
    assert replies[-1]['done'] is True and replies[-1]['bytes'] == len(payload)
    assert rpc('/authenticator/media/missing', 'POST', dict(ids=[digest]), READ)['body']['missing'] == []

    # Re-uploading an already-present blob is idempotent.
    replies2 = []
    with connect(database) as db:
        auth_service.transfer(db, database, up_hdr, io.BytesIO(payload), io.BytesIO(), replies2.append)
    assert replies2[-1]['done'] is True

    out = io.BytesIO()
    dl_replies = []
    with connect(database) as db:
        auth_service.transfer(db, database, dl_hdr, io.BytesIO(), out, dl_replies.append)
    assert dl_replies[0]['sha256'] == digest and out.getvalue() == payload

    # Corrupt digest rejected cleanly.
    bad_digest = 'b' * 64
    bad_hdr = dict(op='vault-media-upload', id=bad_digest, size=len(payload), offset=0, length=len(payload))
    with connect(database) as db:
        with pytest.raises(RpcError):
            auth_service.transfer(db, database, bad_hdr, io.BytesIO(payload), io.BytesIO(), lambda _: None)


def _cn_id18_with_check(prefix17: str) -> str:
    weights = (7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2)
    check = '10X98765432'[sum(int(prefix17[i]) * weights[i] for i in range(17)) % 11]
    return prefix17 + check


def _mrz_cd(data: str) -> str:
    weights = (7, 3, 1)
    total = 0
    for i, ch in enumerate(data):
        v = 0 if ch == '<' else int(ch) if ch.isdigit() else ord(ch) - 55
        total += v * weights[i % 3]
    return str(total % 10)


def test_doc_ocr_chinese_gov_documents():
    from modules.authenticator import doc_ocr

    id_num = _cn_id18_with_check('11010119900307123')
    id_res = doc_ocr.parse_lines([
        '中华人民共和国居民身份证',
        '姓名张三',
        '性别男 民族汉',
        '出生1990年3月7日',
        '住址北京市东城区',
        '景山前街4号',
        '公民身份号码' + id_num,
        '签发机关北京市公安局东城分局',
        '有效期限2020.03.07-2040.03.07',
    ])
    assert id_res['kind'] == 'id_card'
    assert id_res['title'] == '居民身份证'
    assert id_res['holder'] == '张三'
    assert id_res['number'] == id_num
    assert id_res['birth_date'] == '1990-03-07'
    assert id_res['issued'] == '2020-03-07'
    assert id_res['expiry'] == '2040-03-07'
    assert id_res['authority'] == '北京市公安局东城分局'
    extras = {e['k']: e['v'] for e in id_res['extras']}
    assert extras['性别'] == '男' and extras['民族'] == '汉'
    assert extras['住址'] == '北京市东城区景山前街4号'

    # Long-term Chinese ID card back side
    long_res = doc_ocr.parse_lines([
        '中华人民共和国居民身份证',
        '签发机关上海市公安局浦东分局',
        '有效期限2018.01.01-长期',
    ])
    assert long_res['kind'] == 'id_card'
    assert long_res['issued'] == '2018-01-01' and long_res['expiry'] == '长期'

    # Chinese passport with TD3 MRZ
    doc9, dob6, exp6 = 'EA1234567', '920512', '320815'
    l1 = 'P<CHNZHANG<<SAN' + '<' * (44 - 15)
    l2_prefix = f'{doc9}{_mrz_cd(doc9)}CHN{dob6}{_mrz_cd(dob6)}M{exp6}{_mrz_cd(exp6)}'
    l2 = l2_prefix + '<' * (44 - len(l2_prefix))
    p_res = doc_ocr.parse_lines([
        '中华人民共和国护照',
        '姓名 张三',
        '签发日期 15 AUG 2022',
        '签发机关 国家移民管理局',
        l1,
        l2,
    ])
    assert p_res['kind'] == 'passport'
    assert p_res['title'] == '中国护照'
    assert p_res['number'] == doc9
    assert p_res['holder'] == '张三'
    assert p_res['holder_en'] == 'ZHANG SAN'
    assert p_res['birth_date'] == '1992-05-12'
    assert p_res['issued'] == '2022-08-15'
    assert p_res['expiry'] == '2032-08-15'
    assert p_res['authority'] == '国家移民管理局'

    # HK/Macao Travel Permit with TD1 MRZ
    tnum = 'C12345678'
    td1 = f'CSCHN{tnum}{_mrz_cd(tnum)}' + '<' * 15
    td2 = f'{dob6}{_mrz_cd(dob6)}F{exp6}{_mrz_cd(exp6)}CHN' + '<' * 11 + '0'
    td3 = 'LI<<SI' + '<' * 24
    tp_res = doc_ocr.parse_lines([
        '往来港澳通行证',
        '姓名 李四',
        '有效期限 2022.08.15-2032.08.15',
        '签发机关 中华人民共和国出入境管理局',
        td1,
        td2,
        td3,
    ])
    assert tp_res['kind'] == 'travel_permit'
    assert tp_res['title'] == '往来港澳通行证'
    assert tp_res['number'] == tnum
    assert tp_res['holder'] == '李四'
    assert tp_res['holder_en'] == 'LI SI'
    assert tp_res['issued'] == '2022-08-15'
    assert tp_res['expiry'] == '2032-08-15'

    # Driver license
    dl_res = doc_ocr.parse_lines([
        '中华人民共和国机动车驾驶证',
        '证号 ' + id_num,
        '姓名 王五',
        '出生日期 1990-03-07',
        '初次领证日期 2015-06-01',
        '准驾车型 C1',
        '有效期限 2021-06-01至2031-06-01',
        '档案编号 110100123456',
    ])
    assert dl_res['kind'] == 'driver_license'
    assert dl_res['title'] == '驾驶证'
    assert dl_res['number'] == id_num
    assert dl_res['holder'] == '王五'
    dl_extras = {e['k']: e['v'] for e in dl_res['extras']}
    assert dl_extras['准驾车型'] == 'C1'
    assert dl_extras['初次领证'] == '2015-06-01'
    assert dl_extras['档案编号'] == '110100123456'

    # Social security card
    ssc_res = doc_ocr.parse_lines([
        '中华人民共和国社会保障卡',
        '姓名赵六',
        '社会保障号码' + id_num,
        '卡号 A12345678',
    ])
    assert ssc_res['kind'] == 'other' and ssc_res['title'] == '社会保障卡'
    assert ssc_res['number'] == id_num and ssc_res['holder'] == '赵六'
    assert {e['k']: e['v'] for e in ssc_res['extras']}['卡号'] == 'A12345678'


def test_vault_doc_ocr_transfer_and_permissions(database, monkeypatch):
    import contextlib
    import io
    from modules.authenticator import doc_ocr, service as auth_service
    from rpc import RpcError
    import ssh_gateway

    assert auth_service.transfer_header(dict(op='vault-doc-ocr', length=128)) == dict(op='vault-doc-ocr', length=128)
    with pytest.raises(RpcError):
        auth_service.transfer_header(dict(op='vault-doc-ocr', length=0))
    with pytest.raises(RpcError):
        auth_service.transfer_header(dict(op='vault-doc-ocr', length=auth_service.OCR_MAX_BYTES + 1))

    fake_parsed = {'kind': 'id_card', 'title': '居民身份证', 'holder': '张三', 'number': '110101199003071234'}
    seen = {}

    def fake_run_ocr(image_bytes, db_path):
        seen['bytes'] = image_bytes
        seen['db_path'] = db_path
        return fake_parsed

    monkeypatch.setattr(doc_ocr, 'run_ocr', fake_run_ocr)
    monkeypatch.setattr(ssh_gateway, 'database_path', lambda: database)

    img = b'\xff\xd8\xff\xe0synthetic-jpeg'
    req = (json.dumps({'op': 'vault-doc-ocr', 'length': len(img)}) + '\n').encode()

    # authenticator.read alone cannot invoke OCR
    @contextlib.contextmanager
    def read_only(_did):
        yield {'capabilities': READ}

    monkeypatch.setattr(ssh_gateway, 'authorized_operation', read_only)
    out_denied = io.BytesIO()
    ssh_gateway.process_transfer('0' * 64, io.BytesIO(req + img), out_denied)
    assert json.loads(out_denied.getvalue().splitlines()[-1])['status'] == 403

    # authenticator.write succeeds and returns ready + parsed result
    @contextlib.contextmanager
    def with_write(_did):
        yield {'capabilities': WRITE}

    monkeypatch.setattr(ssh_gateway, 'authorized_operation', with_write)
    out_ok = io.BytesIO()
    ssh_gateway.process_transfer('0' * 64, io.BytesIO(req + img), out_ok)
    frames = [json.loads(line) for line in out_ok.getvalue().splitlines()]
    assert len(frames) == 2
    assert frames[0] == {'status': 200, 'body': {'offset': 0}}
    assert frames[1] == {'status': 200, 'body': {'ok': True, 'parsed': fake_parsed}}
    assert seen['bytes'] == img

