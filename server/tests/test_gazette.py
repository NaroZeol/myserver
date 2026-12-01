from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import subprocess
import sys
from threading import Barrier, Thread
import time
from urllib.error import HTTPError
from urllib.request import build_opener, ProxyHandler

import pytest

from modules.gazette.http_api import listener

FIXTURES = Path(__file__).resolve().parents[2] / 'daily-tech-gazette' / 'public'
ISSUE = json.loads((FIXTURES / 'latest.json').read_text(encoding='utf-8'))
INDEX = json.loads((FIXTURES / 'index.json').read_text(encoding='utf-8'))
LATEST = '/api/gazette/latest'
ARCHIVE = '/api/gazette/index'
ISSUE_PATH = '/api/gazette/issues/' + ISSUE['date']


@contextmanager
def running(server):
    with server:
        worker = Thread(target=server.serve_forever, daemon=True)
        worker.start()
        try:
            yield 'http://127.0.0.1:' + str(server.server_port)
        finally:
            server.shutdown()
            worker.join()


@pytest.fixture
def source(monkeypatch):
    replies = {'/latest.json': ISSUE, '/index.json': INDEX, '/issues/' + ISSUE['date'] + '.json': ISSUE}
    calls, delays = [], {}

    class Source(BaseHTTPRequestHandler):
        def do_GET(self):
            calls.append(self.path)
            value = replies.get(self.path)
            if value is None:
                self.send_error(404)
                return
            self.send_response(200)
            self.end_headers()
            try:
                self.wfile.write(b' ')
                self.wfile.flush()
                time.sleep(delays.get(self.path, 0))
                self.wfile.write(json.dumps(value).encode())
            except OSError:
                pass

    with running(ThreadingHTTPServer(('127.0.0.1', 0), Source)) as address:
        monkeypatch.setenv('GAZETTE_BASE_URL', address)
        monkeypatch.setenv('GAZETTE_CACHE_TTL_SECONDS', '0')
        monkeypatch.setenv('no_proxy', '127.0.0.1,localhost')
        yield calls, delays, replies


def get(base, route):
    opener = build_opener(ProxyHandler({}))
    try:
        result = opener.open(base + route, timeout=10)
    except HTTPError as result:
        result.close()
        return result.code, {}, None
    with result:
        return result.status, result.headers, json.load(result)


def test_normal_http_and_rpc_share_cache(database, rpc, source, monkeypatch):
    calls, _, _ = source
    monkeypatch.setenv('GAZETTE_CACHE_TTL_SECONDS', '3600')
    first = rpc(LATEST)
    assert first == {'status': 200, 'body': ISSUE, 'headers': {'X-Gazette-Cache': 'MISS'}}
    with running(listener(database.parent, 0)) as base:
        status, headers, body = get(base, LATEST)
        assert (status, headers['X-Gazette-Cache'], body) == (200, 'HIT', ISSUE)
        assert get(base, ARCHIVE)[2] == INDEX
        assert get(base, ISSUE_PATH)[2] == ISSUE
        assert get(base, ISSUE_PATH)[1]['X-Gazette-Cache'] == 'HIT'
        assert get(base, '/api/gazette/issues/2026-11-21')[0] == 404
    assert calls == ['/latest.json', '/index.json', '/issues/' + ISSUE['date'] + '.json',
                     '/issues/2026-11-21.json']
    assert rpc(LATEST, capabilities=('thoughts',))['status'] == 403


@pytest.mark.parametrize('date', ['../latest', '%2e%2e%2Flatest', '', '2026-2-02', '2026-02-30', '0000-01-01'])
def test_invalid_date_is_400_without_upstream(database, rpc, source, date):
    route = '/api/gazette/issues/' + date
    assert rpc(route)['status'] == 400
    with running(listener(database.parent, 0)) as base:
        assert get(base, route)[0] == 400
    assert source[0] == []


def test_five_second_total_timeout_stale_and_cold(database, rpc, source):
    calls, delays, _ = source
    assert rpc(LATEST)['status'] == 200
    delays.update({'/latest.json': 20, '/index.json': 20})
    with running(listener(database.parent, 0)) as base, ThreadPoolExecutor(2) as pool:
        start = time.monotonic()
        warm = pool.submit(get, base, LATEST)
        cold = pool.submit(get, base, ARCHIVE)
        status, headers, body = warm.result()
        assert (status, headers['X-Gazette-Cache'], body) == (200, 'STALE', ISSUE)
        assert cold.result()[0] == 503
        assert 4.5 <= time.monotonic() - start <= 9
        assert rpc(LATEST)['headers']['X-Gazette-Cache'] == 'STALE'
        assert rpc(ARCHIVE)['status'] == 503
    assert sorted(calls) == ['/index.json', '/latest.json', '/latest.json']


def test_singleflight_across_gateway_processes(database, source):
    calls, delays, _ = source
    delays['/latest.json'] = 0.6
    code = """
import json
import sys
from service import handle
print(json.dumps(handle({'path': '/api/gazette/latest', 'method': 'GET'}, ['system.read'], sys.argv[1])))
"""
    gate = Barrier(5)

    def via_gateway_process():
        gate.wait(timeout=5)
        return json.loads(subprocess.check_output(
            [sys.executable, '-S', '-c', code, str(database)],
            cwd=Path(__file__).resolve().parents[1], timeout=10,
        ))

    with ThreadPoolExecutor(5) as pool:
        results = list(pool.map(lambda _index: via_gateway_process(), range(5)))
    assert calls == ['/latest.json']
    assert all(result['status'] == 200 and result['body'] == ISSUE for result in results)
    assert sum(result['headers']['X-Gazette-Cache'] == 'MISS' for result in results) == 1


def test_invalid_upstream_is_502(database, rpc, source):
    source[2]['/latest.json'] = {'articles': []}
    assert rpc(LATEST)['status'] == 502
