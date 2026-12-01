"""Read-only Gazette endpoints shared by SSH RPC and local HTTP."""
from datetime import date
import re

from rpc import Route, RpcError
from .cache import GazetteCache

PREFIX = '/api/gazette'
ENDPOINTS = (
    PREFIX + r'/latest',
    PREFIX + r'/index',
    PREFIX + r'/issues/(?P<date>.*)',
)


def valid_date(value):
    if not isinstance(value, str) or not re.fullmatch(r'[0-9]{4}-[0-9]{2}-[0-9]{2}', value):
        return False
    try:
        date.fromisoformat(value)
        return True
    except ValueError:
        return False


def valid_issue(value, selected=None):
    return (isinstance(value, dict)
            and valid_date(value.get('date'))
            and value.get('issue_id') == value['date']
            and (selected is None or selected == value['date'])
            and isinstance(value.get('generated_at'), str)
            and isinstance(value.get('estimated_minutes'), int)
            and value.get('parse_mode') in ('structured', 'fallback_raw')
            and isinstance(value.get('articles'), list)
            and bool(value['articles'])
            and all(isinstance(article, dict) and all(isinstance(article.get(key), str)
                    for key in ('id', 'category', 'title', 'tldr', 'markdown'))
                    for article in value['articles']))


def valid_index(value):
    return (isinstance(value, dict)
            and isinstance(value.get('issues'), list)
            and value.get('total') == len(value['issues']) <= 365
            and all(isinstance(entry, dict) and valid_date(entry.get('date'))
                    and isinstance(entry.get('estimated_minutes'), int)
                    and isinstance(entry.get('titles'), list)
                    and all(isinstance(title, str) for title in entry['titles'])
                    for entry in value['issues']))


def read(root, path):
    if path == ENDPOINTS[0]:
        return GazetteCache(root).get('latest.json', valid_issue)
    if path == ENDPOINTS[1]:
        return GazetteCache(root).get('index.json', valid_index)
    issue = re.fullmatch(ENDPOINTS[2], path)
    if issue:
        selected = issue['date']
        if not valid_date(selected):
            raise RpcError('报刊日期必须为有效的 YYYY-MM-DD', 400)
        return GazetteCache(root).get('issues/' + selected + '.json',
                                      lambda value: valid_issue(value, selected), historical=True)
    raise RpcError('未找到报刊接口', 404)


def rpc_read(_connection, request):
    return read(request.database.parent, request.path)


def routes():
    return [Route('system.read', 'GET', pattern, rpc_read) for pattern in ENDPOINTS]
