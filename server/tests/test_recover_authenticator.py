import base64
import importlib.util
import json
import os
from pathlib import Path
from cryptography.hazmat.primitives.ciphers.aead import AESGCM


def _load_recover():
    path = Path(__file__).resolve().parents[2] / 'deploy' / 'recover-authenticator.py'
    spec = importlib.util.spec_from_file_location('recover_authenticator', path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def test_open_envelope_and_format_plain():
    mod = _load_recover()
    salt = os.urandom(16)
    nonce = os.urandom(12)
    password = 'synthetic recovery password'
    salt_b64 = base64.b64encode(salt).decode('ascii')
    key = mod.derive_key(password, salt)
    payload = {
        'version': 1,
        'accounts': [
            {
                'id': '00000000-0000-0000-0000-000000000001',
                'issuer': 'GitHub',
                'name': 'alice',
                'secret': 'GEZDGNBVGY3TQOJQ',
                'type': 'totp',
                'algorithm': 'SHA1',
                'digits': 6,
                'period': 30,
                'counter': 0,
            }
        ],
        'secrets': [
            {
                'id': '00000000-0000-0000-0000-000000000002',
                'title': 'Wallet Seed',
                'note': 'Hardware backup',
                'updated_at': 1700000000000,
                'fields': [
                    {'id': '00000000-0000-0000-0000-000000000003', 'label': 'Seed', 'kind': 'words', 'words': ['alpha', 'bravo']},
                    {'id': '00000000-0000-0000-0000-000000000004', 'label': 'Codes', 'kind': 'checklist', 'items': [{'value': '1111-2222', 'used': True}]},
                    {
                        'id': '00000000-0000-0000-0000-000000000005',
                        'label': 'Card',
                        'kind': 'kv',
                        'rows': [
                            {'k': '卡号', 'v': '6222 0001', 'mask': True},
                            {'k': '安全码', 'v': '342', 'mask': True},
                        ],
                    },
                    {
                        'id': '00000000-0000-0000-0000-000000000006',
                        'label': 'Key',
                        'kind': 'block',
                        'value': '-----BEGIN KEY-----\nLINE1\n-----END KEY-----',
                    },
                ],
            }
        ],
        'cards': [
            {
                'id': '00000000-0000-0000-0000-000000000007',
                'title': 'HSBC Pulse',
                'bank_id': 'hsbc',
                'network': 'unionpay',
                'note': 'HKD',
                'updated_at': 1700000000000,
                'pan': '6214430000001234',
                'expiry': '08/29',
                'cvv': '456',
                'pin': '',
                'phone': '',
            }
        ],
        'documents': [
            {
                'id': '00000000-0000-0000-0000-000000000008',
                'kind': 'passport',
                'title': '中国护照',
                'holder': '张三',
                'holder_en': 'ZHANG SAN',
                'number': 'E12345678',
                'expiry': '2030-05-01',
                'scans': [
                    {
                        'id': '00000000-0000-0000-0000-000000000009',
                        'label': '资料页',
                        'cipher_sha256': 'a' * 64,
                        'cipher_bytes': 1024,
                    }
                ],
            }
        ],
    }
    aad = f'myserver-authenticator-backup-v1|PBKDF2-HMAC-SHA256|600000|{salt_b64}'.encode('utf-8')
    ct = AESGCM(key).encrypt(nonce, json.dumps(payload).encode('utf-8'), aad)
    envelope = {
        'version': 1,
        'kdf': 'PBKDF2-HMAC-SHA256',
        'iterations': 600000,
        'salt': salt_b64,
        'nonce': base64.b64encode(nonce).decode('ascii'),
        'ciphertext': base64.b64encode(ct).decode('ascii'),
    }
    opened = mod.open_envelope(envelope, password)
    assert opened == payload
    summary = mod.format_plain(opened)
    assert 'GitHub / alice' in summary
    assert '1:alpha 2:bravo' in summary
    assert '[x] 1111-2222' in summary
    assert '卡号: 6222 0001' in summary
    assert '安全码: 342' in summary
    assert '-----BEGIN KEY-----' in summary
    assert 'LINE1' in summary
    assert 'HSBC Pulse (hsbc unionpay)' in summary
    assert 'pan: 6214430000001234' in summary
    assert 'expiry: 08/29' in summary
    assert 'cvv: 456' in summary
    assert '中国护照 (passport)' in summary
    assert 'number: E12345678' in summary
    assert '[scan: 资料页]' in summary


def test_kdf_vector_matches_android():
    mod = _load_recover()
    key = mod.derive_key('这是仅用于测试的备份口令12', bytes(16))
    assert key.hex() == '4d0c0d0ab86513b6a6cce9cb7b4cbdb7983ed383b724994e48b0585b4d3393d9'
