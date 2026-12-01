"""Lazy pulls shared across independent SSH processes and the loopback HTTP listener."""
import fcntl
from hashlib import sha256
import json
import os
from pathlib import Path
import subprocess
import sys
from tempfile import NamedTemporaryFile
import time
from urllib.parse import urlsplit

from rpc import Reply, RpcError
from .upstream import NOT_FOUND

DEFAULT_BASE = 'https://narozeol.github.io/daily-tech-gazette/public'
UPSTREAM_TIMEOUT = 5
FAILURE_TTL = 15


def read_json(path):
    try:
        return json.loads(path.read_text(encoding='utf-8'))
    except (FileNotFoundError, ValueError):
        return None


def atomic_json(path, value):
    with NamedTemporaryFile(mode='w', encoding='utf-8', dir=path.parent, delete=False) as stream:
        temp = Path(stream.name)
        try:
            json.dump(value, stream, ensure_ascii=True, separators=(',', ':'), allow_nan=False)
            stream.close()
            temp.replace(path)
        finally:
            temp.unlink(missing_ok=True)


def decode_constant(_value):
    raise ValueError('Invalid JSON constant')


def fetch(url):
    try:
        result = subprocess.run(
            [sys.executable, '-IS', str(Path(__file__).with_name('upstream.py')), url],
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            timeout=UPSTREAM_TIMEOUT,
        )
        if result.returncode == NOT_FOUND:
            return None, 404
        if result.returncode != 0:
            return None, 502
        value = json.loads(result.stdout, parse_constant=decode_constant)
        # Validate that the parsed JSON can be serialized by the RPC gateway.
        json.dumps(value, ensure_ascii=False, allow_nan=False).encode('utf-8')
        return value, 200
    except subprocess.TimeoutExpired:
        return None, 503
    except (OSError, ValueError, RecursionError):
        return None, 502


def reply(entry, state):
    return Reply(entry['body'], headers={'X-Gazette-Cache': state})


def failure(status):
    if status == 404:
        raise RpcError('未找到这期报刊', 404)
    raise RpcError('报刊来源暂时不可用，请稍后重试', status)


class GazetteCache:
    def __init__(self, root):
        local = read_json(root / 'config' / 'gazette.json') or {}
        try:
            if not isinstance(local, dict):
                raise ValueError
            base = os.environ.get('GAZETTE_BASE_URL') or local.get('base_url') or DEFAULT_BASE
            if not isinstance(base, str):
                raise ValueError
            self.base = base.rstrip('/')
            url = urlsplit(self.base)
            if url.scheme not in ('http', 'https') or not url.hostname or url.username or url.query or url.fragment:
                raise ValueError
            self.ttl = int(os.environ.get('GAZETTE_CACHE_TTL_SECONDS', local.get('cache_ttl_seconds', 3600)))
            if self.ttl < 0:
                raise ValueError
        except (ValueError, TypeError):
            raise RpcError('报刊来源配置无效，请检查服务端配置', 503) from None
        self.directory = root / 'gazette-cache'

    def get(self, path, valid, historical=False):
        ttl = 86400 if historical else self.ttl
        key = sha256((self.base + '/' + path).encode()).hexdigest()
        self.directory.mkdir(mode=0o700, parents=True, exist_ok=True)
        target = self.directory / (key + '.json')
        # A fixed set of locks and retry records bounds disk use for failed requests.
        family = path.split('/', 1)[0].removesuffix('.json')
        bucket = self.directory / (family + '-' + key[:2])
        old = read_json(target)
        if old and time.time() - old['fetched_at'] < ttl:
            return reply(old, 'HIT')
        requested = time.time()
        with bucket.with_suffix('.lock').open('a') as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            old = read_json(target)
            if old and (time.time() - old['fetched_at'] < ttl or old['fetched_at'] >= requested):
                return reply(old, 'HIT')
            retry_path = bucket.with_suffix('.retry.json')
            retry = read_json(retry_path)
            if retry and retry['key'] == key and time.time() < retry['until']:
                if old:
                    return reply(old, 'STALE')
                failure(retry['status'])

            body, status = fetch(self.base + '/' + path)
            if status == 200 and valid(body):
                entry = {'fetched_at': time.time(), 'body': body}
                atomic_json(target, entry)
                if retry and retry['key'] == key:
                    retry_path.unlink(missing_ok=True)
                return reply(entry, 'MISS')
            if status == 200 or status == 404 and not historical:
                status = 502
            atomic_json(retry_path, {'key': key, 'status': status, 'until': time.time() + FAILURE_TTL})
            if old:
                return reply(old, 'STALE')
            failure(status)
