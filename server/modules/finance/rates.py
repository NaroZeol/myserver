"""Public reference quotes only: no account names or balances leave the server."""
from datetime import date, datetime, timedelta, timezone
from decimal import Decimal, InvalidOperation, ROUND_HALF_UP
import json
from urllib.error import URLError
from urllib.parse import urlencode
from urllib.request import Request, urlopen

from rpc import RpcError

CURRENCIES = {'CNY', 'USD', 'HKD', 'EUR', 'GBP', 'JPY', 'SGD', 'AUD', 'CAD', 'CHF', 'USDT', 'USDC'}
SOURCE = 'Frankfurter'
CACHE_AGE = timedelta(hours=6)


def clock():
    return datetime.now(timezone.utc)


def fetch(requested_on):
    query = urlencode(dict(base='CNY', quotes=','.join(sorted(CURRENCIES - {'CNY'})), date=requested_on))
    request = Request('https://api.frankfurter.dev/v2/rates?' + query,
                      headers={'Accept': 'application/json', 'User-Agent': 'myserver-finance/1'})
    with urlopen(request, timeout=6) as response:
        data = response.read(64 * 1024 + 1)
    if len(data) > 64 * 1024:
        raise ValueError('Oversized exchange-rate response')
    return json.loads(data, parse_float=Decimal)


def normalize(data, requested_on):
    if not isinstance(data, list) or len(data) > len(CURRENCIES):
        raise ValueError('Invalid exchange-rate response')
    quotes = {'CNY': dict(rate='1', date=requested_on)}
    for row in data:
        if not isinstance(row, dict) or row.get('base') != 'CNY':
            raise ValueError('Invalid exchange-rate base')
        code, quoted_on, value = row.get('quote'), row.get('date'), row.get('rate')
        if not isinstance(code, str) or code not in CURRENCIES - {'CNY'} or code in quotes:
            raise ValueError('Invalid exchange-rate currency')
        if not isinstance(quoted_on, str) or date.fromisoformat(quoted_on).isoformat() != quoted_on or quoted_on > requested_on:
            raise ValueError('Invalid exchange-rate date')
        if isinstance(value, bool) or not isinstance(value, (int, Decimal)):
            raise ValueError('Invalid exchange-rate value')
        value = Decimal(value)
        if not value.is_finite() or value <= 0:
            raise ValueError('Invalid exchange-rate value')
        # The provider quotes CNY -> original; the ledger stores original -> CNY.
        inverse = (Decimal(1) / value).quantize(Decimal('0.00000001'), rounding=ROUND_HALF_UP)
        if not 0 < inverse <= 100000:
            raise ValueError('Exchange rate out of range')
        quotes[code] = dict(rate=format(inverse, 'f'), date=quoted_on)
    if len(quotes) == 1:
        raise ValueError('No exchange rates available')
    return quotes


def load(connection, requested_on):
    cached = connection.execute('SELECT payload FROM finance_fx_cache WHERE requested_on=?', (requested_on,)).fetchone()
    previous = json.loads(cached['payload']) if cached else None
    current = clock()
    if previous and timedelta(0) <= current - datetime.fromisoformat(previous['fetched_at']) < CACHE_AGE:
        return dict(previous, stale=False)
    try:
        quotes = normalize(fetch(requested_on), requested_on)
    except (URLError, OSError, ValueError, InvalidOperation, ArithmeticError):
        if previous:
            return dict(previous, stale=True)
        raise RpcError('暂时无法获取汇率，请重试或手动填写', 503) from None
    result = dict(base='CNY', requested_on=requested_on, source=SOURCE,
                  fetched_at=current.isoformat(), rates=quotes)
    with connection:
        connection.execute('INSERT INTO finance_fx_cache VALUES(?,?) ON CONFLICT(requested_on) DO UPDATE SET payload=excluded.payload',
                           (requested_on, json.dumps(result, separators=(',', ':'))))
    return dict(result, stale=False)
