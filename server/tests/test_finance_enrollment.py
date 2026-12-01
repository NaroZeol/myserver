import json
from test_ssh_gateway import registration, key


def test_finance_upgrade_preserves_existing_permissions_and_keys(tmp_path):
    root = tmp_path / 'data'
    authorized = tmp_path / '.ssh/authorized_keys'
    ident = registration.enroll(root, authorized, key(), 'Phone', ['system.read', 'inbox.read'])
    before = authorized.read_text()
    registration.enroll(root, authorized, key(), 'Android', ['finance.read', 'finance.write'], add_capabilities=True)
    record = json.loads((root / 'devices' / (ident + '.json')).read_text())
    assert record['capabilities'] == ['finance.read', 'finance.write', 'inbox.read', 'system.read']
    assert record['name'] == 'Phone' and authorized.read_text() == before
