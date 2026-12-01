"""Amounts are integer cents; historical source names/items belong to each snapshot."""
from calendar import monthrange
from datetime import date, datetime, timedelta, timezone
import json
import re
from decimal import Decimal, ROUND_HALF_UP

from database import now
from rpc import Reply, Route, RpcError
from . import rates
from .rates import CURRENCIES
from .catalog import BRANDS

CAPABILITIES = {'finance.read', 'finance.write'}
MAX_AMOUNT = 1_000_000_000_000
MAX_SOURCES = 32
MAX_ITEMS = 20
KINDS = {'wallet', 'bank', 'investment', 'custom'}

DEFAULT_SOURCES = [('alipay', '支付宝', 'wallet'), ('wechat', '微信', 'wallet'),
                   ('cmb', '招商银行', 'bank'), ('icbc', '工商银行', 'bank'),
                   ('eastmoney', '东方财富', 'investment'), ('binance', '币安', 'investment'),
                   ('zabank', '众安银行', 'bank'), ('hsbc', '汇丰银行', 'bank'),
                   ('schwab', '嘉信证券', 'investment')]


def today():
    return datetime.now(timezone(timedelta(hours=8))).date()


def encode(value):
    return json.dumps(value, ensure_ascii=False, separators=(',', ':'))


def initialize(connection):
    connection.executescript('''
        CREATE TABLE IF NOT EXISTS finance_state(
            singleton INTEGER PRIMARY KEY CHECK(singleton=1), revision INTEGER NOT NULL,
            reminder TEXT NOT NULL);
        CREATE TABLE IF NOT EXISTS finance_sources(
            id TEXT PRIMARY KEY, name TEXT NOT NULL, kind TEXT NOT NULL, brand TEXT,
            items TEXT NOT NULL, position INTEGER NOT NULL, active INTEGER NOT NULL DEFAULT 1);
        CREATE TABLE IF NOT EXISTS finance_snapshots(
            id TEXT PRIMARY KEY, date TEXT NOT NULL UNIQUE, mode TEXT NOT NULL,
            assets INTEGER NOT NULL, liabilities INTEGER NOT NULL, rows TEXT,
            note TEXT NOT NULL, updated_at TEXT NOT NULL);
        CREATE INDEX IF NOT EXISTS finance_dates ON finance_snapshots(date DESC);
        CREATE TABLE IF NOT EXISTS finance_fx_cache(
            requested_on TEXT PRIMARY KEY, payload TEXT NOT NULL);
    ''')
    with connection:
        day = today()
        due = (day.replace(day=28) + timedelta(days=4)).replace(day=1).isoformat()
        inserted = connection.execute('INSERT OR IGNORE INTO finance_state VALUES(1,0,?)',
                                      (encode(dict(interval='monthly', next_due_on=due,
                                                   notifications=True, day_of_month=1)),)).rowcount
        if inserted:
            for position, (ident, name, kind) in enumerate(DEFAULT_SOURCES):
                items = [dict(id='yuebao', name='余额宝'), dict(id='funds', name='基金账户')] if ident == 'alipay' else []
                connection.execute('INSERT INTO finance_sources VALUES(?,?,?,?,?,?,1)',
                                   (ident, name, kind, ident, encode(items), position))


def status(connection):
    row = connection.execute('SELECT count(*) AS records,max(date) AS latest_on FROM finance_snapshots').fetchone()
    return dict(records=row['records'], latest_on=row['latest_on'])


def routes():
    ident = r'(?P<ident>[a-z0-9_-]{1,64})'
    return [Route('finance.read', 'GET', '/finance', overview),
            Route('finance.read', 'GET', '/finance/rates', get_rates),
            Route('finance.read', 'GET', '/finance/snapshots', history),
            Route('finance.read', 'GET', '/finance/snapshots/' + ident, detail),
            Route('finance.read', 'GET', '/finance/trends/' + ident, trend),
            Route('finance.write', 'PUT', '/finance/snapshots/' + ident, save_snapshot),
            Route('finance.write', 'DELETE', '/finance/snapshots/' + ident, delete_snapshot),
            Route('finance.write', 'PUT', '/finance/sources/' + ident, save_source),
            Route('finance.write', 'DELETE', '/finance/sources/' + ident, delete_source),
            Route('finance.read', 'GET', '/finance/reminder', get_reminder),
            Route('finance.write', 'PUT', '/finance/reminder', save_reminder)]


def identifier(value):
    if not isinstance(value, str) or not re.fullmatch('[a-z0-9_-]{1,64}', value):
        raise RpcError('标识无效')
    return value


def text(value, maximum=40, required=True):
    if not isinstance(value, str) or len(value) > maximum or any(ord(c) < 32 for c in value):
        raise RpcError('名称或备注无效')
    result = value.strip()
    if required and not result:
        raise RpcError('请填写名称')
    return result


def amount(value):
    if type(value) is not int or not 0 <= value <= MAX_AMOUNT:
        raise RpcError('金额必须是非负整数分且不能超出范围')
    return value


def day(value):
    if not isinstance(value, str) or not re.fullmatch(r'\d{4}-\d{2}-\d{2}', value):
        raise RpcError('日期无效')
    try:
        parsed = date.fromisoformat(value)
    except ValueError:
        raise RpcError('日期无效') from None
    if not 1900 <= parsed.year <= 2100:
        raise RpcError('日期超出范围')
    return parsed


def get_rates(connection, request):
    requested_on = day(request.query.get('date', today().isoformat()))
    if requested_on > today():
        raise RpcError('汇率日期不能晚于今天')
    return Reply(rates.load(connection, requested_on.isoformat()))


def rate_metadata(raw, recorded_on):
    source = raw.get('rate_source', 'manual')
    if source not in ('manual', rates.SOURCE):
        raise RpcError('汇率来源无效')
    if source == 'manual':
        return dict(rate_source='manual', rate_date=None)
    quoted_on = day(raw.get('rate_date'))
    if quoted_on > recorded_on:
        raise RpcError('汇率日期不能晚于记录日期')
    return dict(rate_source=source, rate_date=quoted_on.isoformat())


def exchange(raw, default_currency='CNY', default_rate='1'):
    currency = raw.get('currency', default_currency)
    rate = raw.get('rate', default_rate if currency == default_currency else None)
    if not isinstance(currency, str) or currency not in CURRENCIES:
        raise RpcError('币种无效')
    if not isinstance(rate, str) or not re.fullmatch(r'[0-9]{1,6}(\.[0-9]{1,8})?', rate) or not Decimal('0') < Decimal(rate) <= Decimal('100000'):
        raise RpcError('请填写有效汇率：1 原币折合多少人民币，最多八位小数')
    if currency == 'CNY' and Decimal(rate) != 1:
        raise RpcError('人民币汇率必须为 1')
    return currency, rate


def converted(value, rate):
    return amount(int((Decimal(amount(value)) * Decimal(rate)).quantize(Decimal('1'), rounding=ROUND_HALF_UP)))


def items(value, with_amounts=False, currency='CNY', rate='1', use_native=True, recorded_on=None):
    if not isinstance(value, list) or len(value) > MAX_ITEMS:
        raise RpcError('每个来源最多 20 个细分项')
    result, names, ids = [], set(), set()
    for raw in value:
        if not isinstance(raw, dict):
            raise RpcError('细分项无效')
        entry = dict(id=identifier(raw.get('id')), name=text(raw.get('name')))
        if entry['id'] in ids or entry['name'] in names:
            raise RpcError('同一来源的细分项不能重名或重复')
        ids.add(entry['id']); names.add(entry['name'])
        if with_amounts:
            entry['currency'], entry['rate'] = exchange(raw, currency, rate)
            if entry['currency'] != 'CNY' and 'native_assets' not in raw:
                raise RpcError('外币细分请提供原币金额')
            entry['native_assets'] = amount(raw.get('native_assets', raw.get('assets')) if use_native else raw.get('assets'))
            entry['assets'] = converted(entry['native_assets'], entry['rate'])
            entry['cny_assets'] = entry['assets']
            entry.update(rate_metadata(raw, recorded_on))
        result.append(entry)
    return result


def source_dict(row):
    return dict(id=row['id'], name=row['name'], kind=row['kind'], brand=row['brand'],
                items=json.loads(row['items']), active=bool(row['active']))


def snapshot_dict(row, full=True):
    result = dict(row)
    if full:
        result['rows'] = json.loads(result['rows']) if result['rows'] is not None else None
    else:
        result.pop('rows', None)
    return result


def state(connection):
    row = connection.execute('SELECT * FROM finance_state WHERE singleton=1').fetchone()
    return row['revision'], json.loads(row['reminder'])


def begin(connection, payload):
    connection.execute('BEGIN IMMEDIATE')
    revision, reminder = state(connection)
    if type(payload.get('revision')) is not int or payload['revision'] != revision:
        raise RpcError('记录已在其他设备更新，请刷新后重试', 409)
    return reminder


def finish(connection):
    connection.execute('UPDATE finance_state SET revision=revision+1 WHERE singleton=1')


def overview(connection, request):
    # One read transaction keeps totals, history, templates and revision consistent.
    with connection:
        connection.execute('BEGIN')
        revision, reminder = state(connection)
        sources = [source_dict(row) for row in connection.execute('SELECT * FROM finance_sources WHERE active=1 ORDER BY position,id')]
        archived = [source_dict(row) for row in connection.execute('SELECT * FROM finance_sources WHERE active=0 ORDER BY position,id')]
        newest = connection.execute('SELECT * FROM finance_snapshots ORDER BY date DESC LIMIT 1').fetchone()
        detailed = connection.execute("SELECT * FROM finance_snapshots WHERE mode='sources' ORDER BY date DESC LIMIT 1").fetchone()
        records = connection.execute('SELECT * FROM finance_snapshots ORDER BY date DESC LIMIT 61').fetchall()
        return Reply(dict(revision=revision, sources=sources, archived_sources=archived, reminder=reminder,
                          latest=snapshot_dict(newest) if newest else None,
                          latest_detailed=snapshot_dict(detailed) if detailed else None,
                          snapshots=[snapshot_dict(row, False) for row in records[:60]], has_more=len(records) > 60))


def history(connection, request):
    before = request.query.get('before', '2101-01-01')
    if before != '2101-01-01':
        day(before)
    records = connection.execute('SELECT * FROM finance_snapshots WHERE date<? ORDER BY date DESC LIMIT 61', (before,)).fetchall()
    return Reply(dict(items=[snapshot_dict(row, False) for row in records[:60]], has_more=len(records) > 60))


def detail(connection, request):
    row = connection.execute('SELECT * FROM finance_snapshots WHERE id=?', (request.params['ident'],)).fetchone()
    if row is None:
        raise RpcError('记录不存在', 404)
    return Reply(snapshot_dict(row))


def trend(connection, request):
    source_id = request.params['ident']
    item_id = identifier(request.query['item']) if 'item' in request.query else None
    through = day(request.query.get('through', today().isoformat())).isoformat()
    before = day(request.query['before']).isoformat() if 'before' in request.query else None
    limit = 500
    records = connection.execute('''SELECT id,date,rows FROM finance_snapshots
        WHERE date<=? AND date<? ORDER BY date DESC LIMIT ?''',
        (through, before or '2101-01-01', limit + 1))
    points = []
    for record in records:
        if len(points) == limit:
            return Reply(dict(points=points, has_more=True))
        account = next((row for row in json.loads(record['rows'] or '[]')
                        if row['sourceId'] == source_id), None)
        value = account
        if account is not None and item_id is not None:
            value = next((item for item in account.get('items') or [] if item['id'] == item_id), None)
        point = dict(id=record['id'], date=record['date'], amount=None)
        if value is not None:
            currency = value.get('currency', 'CNY')
            positions = value.get('items') or [value]
            native = {}
            for position in positions:
                code = position.get('currency', currency)
                native[code] = native.get(code, 0) + position.get('native_assets', position['assets'])
            liability = value.get('native_liabilities', value.get('liabilities', 0))
            if liability:
                native[currency] = native.get(currency, 0) - liability
            point.update(amount=value['assets'] - value.get('liabilities', 0),
                         native={code: amount for code, amount in native.items() if code != 'CNY'})
        points.append(point)
    return Reply(dict(points=points, has_more=False))


def normalize_snapshot(payload, connection, historical_rows=None):
    recorded_on = day(payload.get('date'))
    if recorded_on > today():
        raise RpcError('记录日期不能晚于今天')
    mode = payload.get('mode')
    rows = None
    if mode == 'sources':
        use_native = payload.get('fx_version') == 1
        raw_rows = payload.get('rows')
        if not isinstance(raw_rows, list) or not 1 <= len(raw_rows) <= MAX_SOURCES:
            raise RpcError('来源数量无效')
        rows, seen = [], set()
        for raw in raw_rows:
            if not isinstance(raw, dict):
                raise RpcError('来源金额无效')
            ident = identifier(raw.get('sourceId'))
            known = connection.execute('SELECT * FROM finance_sources WHERE id=?', (ident,)).fetchone()
            if known is None:
                known = next((row for row in historical_rows or [] if row['sourceId'] == ident), None)
            if known is None or ident in seen:
                raise RpcError('来源不存在或重复')
            seen.add(ident)
            currency, rate = exchange(raw)
            if currency != 'CNY' and ('native_liabilities' not in raw or not raw.get('items') and 'native_assets' not in raw):
                raise RpcError('外币账户请提供原币资产和负债金额')
            parts = items(raw.get('items', []), True, currency, rate, use_native, recorded_on)
            native_assets = amount(raw.get('native_assets', raw.get('assets')) if use_native else raw.get('assets')) if not parts else None
            native_liabilities = amount(raw.get('native_liabilities', raw.get('liabilities')) if use_native else raw.get('liabilities'))
            assets = sum(part['cny_assets'] for part in parts) if parts else converted(native_assets, rate)
            amount(assets)
            checked = raw.get('checkedOn')
            if checked is not None and day(checked) > recorded_on:
                raise RpcError('核对日期不能晚于记录日期')
            row = dict(sourceId=ident, name=text(raw.get('name', known['name'])),
                       kind=known['kind'], brand=known['brand'], assets=assets,
                       liabilities=converted(native_liabilities, rate), checkedOn=checked,
                       currency=currency, rate=rate, native_assets=native_assets, native_liabilities=native_liabilities)
            row.update(rate_metadata(raw, recorded_on))
            if parts:
                row['items'] = parts
            rows.append(row)
        assets, liabilities = sum(row['assets'] for row in rows), sum(row['liabilities'] for row in rows)
        amount(assets); amount(liabilities)
    elif mode == 'total':
        assets, liabilities = amount(payload.get('assets')), amount(payload.get('liabilities'))
    else:
        raise RpcError('记录方式无效')
    return dict(date=recorded_on.isoformat(), mode=mode, assets=assets, liabilities=liabilities,
                rows=rows, note=text(payload.get('note', ''), 200, False))


def advance(reminder, recorded_on):
    due = date.fromisoformat(reminder['next_due_on'])
    while reminder['interval'] != 'off' and due <= recorded_on:
        if reminder['interval'] == 'weekly':
            due += timedelta(days=7)
        else:
            month = due.month % 12 + 1
            year = due.year + (due.month == 12)
            due = date(year, month, min(reminder.get('day_of_month', due.day), monthrange(year, month)[1]))
    reminder['next_due_on'] = due.isoformat()


def has_foreign(rows):
    if not isinstance(rows, list):
        return False
    for row in rows:
        if not isinstance(row, dict):
            continue
        currency = row.get('currency', 'CNY')
        parts = row.get('items', [])
        if currency != 'CNY' or isinstance(parts, list) and any(
                isinstance(part, dict) and part.get('currency', currency) != 'CNY' for part in parts):
            return True
    return False


def save_snapshot(connection, request):
    payload = request.payload()
    ident = request.params['ident']
    with connection:
        reminder = begin(connection, payload)
        if payload.get('mode') == 'sources' and payload.get('fx_version') != 1:
            latest = connection.execute("SELECT rows FROM finance_snapshots WHERE mode='sources' ORDER BY date DESC LIMIT 1").fetchone()
            existing = connection.execute('SELECT rows FROM finance_snapshots WHERE id=?', (ident,)).fetchone()
            if has_foreign(payload.get('rows')) or any(record and record['rows'] and has_foreign(json.loads(record['rows'])) for record in (latest, existing)):
                raise RpcError('请更新 App 后编辑多币种记录', 409)
        previous = connection.execute('SELECT rows FROM finance_snapshots WHERE id=?', (ident,)).fetchone()
        historical_rows = json.loads(previous['rows']) if previous and previous['rows'] else []
        value = normalize_snapshot(payload, connection, historical_rows)
        existing_date = connection.execute('SELECT id FROM finance_snapshots WHERE date=?', (value['date'],)).fetchone()
        if existing_date and existing_date['id'] != ident:
            raise RpcError('这个日期已有记录，请编辑当日记录', 409)
        existed = connection.execute('SELECT id FROM finance_snapshots WHERE id=?', (ident,)).fetchone()
        connection.execute('''INSERT INTO finance_snapshots VALUES(?,?,?,?,?,?,?,?)
            ON CONFLICT(id) DO UPDATE SET date=excluded.date,mode=excluded.mode,assets=excluded.assets,
            liabilities=excluded.liabilities,rows=excluded.rows,note=excluded.note,updated_at=excluded.updated_at''',
                           (ident, value['date'], value['mode'], value['assets'], value['liabilities'],
                            encode(value['rows']) if value['rows'] is not None else None, value['note'], now()))
        latest_date = connection.execute("SELECT max(date) FROM finance_snapshots WHERE mode='sources'").fetchone()[0]
        if value['rows'] is not None and value['date'] == latest_date:
            for row in value['rows']:
                definitions = [dict(id=item['id'], name=item['name']) for item in row.get('items', [])]
                connection.execute('UPDATE finance_sources SET items=? WHERE id=?', (encode(definitions), row['sourceId']))
        advance(reminder, date.fromisoformat(value['date']))
        connection.execute('UPDATE finance_state SET reminder=? WHERE singleton=1', (encode(reminder),))
        finish(connection)
    return Reply(dict(id=ident, revision=state(connection)[0]), 200 if existed else 201)


def delete_snapshot(connection, request):
    with connection:
        begin(connection, request.payload())
        if not connection.execute('DELETE FROM finance_snapshots WHERE id=?', (request.params['ident'],)).rowcount:
            raise RpcError('记录不存在', 404)
        finish(connection)
    return Reply(dict(ok=True, revision=state(connection)[0]))


def save_source(connection, request):
    payload = request.payload()
    name, kind, brand = text(payload.get('name')), payload.get('kind'), payload.get('brand')
    if not isinstance(kind, str) or kind not in KINDS or brand is not None and (not isinstance(brand, str) or brand not in BRANDS):
        raise RpcError('来源类型或图标无效')
    ident = request.params['ident']
    with connection:
        begin(connection, payload)
        old = connection.execute('SELECT * FROM finance_sources WHERE id=?', (ident,)).fetchone()
        if connection.execute('SELECT 1 FROM finance_sources WHERE active=1 AND name=? AND id!=?', (name, ident)).fetchone():
            raise RpcError('已有同名来源', 409)
        if (old is None or not old['active']) and connection.execute('SELECT count(*) FROM finance_sources WHERE active=1').fetchone()[0] >= MAX_SOURCES:
            raise RpcError('最多添加 32 个来源')
        definitions = items(payload.get('items', json.loads(old['items']) if old else []))
        position = old['position'] if old else connection.execute('SELECT coalesce(max(position),-1)+1 FROM finance_sources').fetchone()[0]
        connection.execute('''INSERT INTO finance_sources VALUES(?,?,?,?,?,?,1) ON CONFLICT(id) DO UPDATE SET
            name=excluded.name,kind=excluded.kind,brand=excluded.brand,items=excluded.items,active=1''',
                           (ident, name, kind, brand, encode(definitions), position))
        finish(connection)
    return Reply(dict(id=ident, revision=state(connection)[0]), 200 if old else 201)


def delete_source(connection, request):
    with connection:
        begin(connection, request.payload())
        latest = connection.execute("SELECT rows FROM finance_snapshots WHERE mode='sources' ORDER BY date DESC LIMIT 1").fetchone()
        if latest:
            balance = next((row for row in json.loads(latest['rows']) if row['sourceId'] == request.params['ident']), None)
            if balance and any(balance.get(key) for key in ('assets', 'liabilities', 'native_assets', 'native_liabilities')):
                raise RpcError('账户仍有余额，请先更新为零再删除', 409)
            if balance and any(item.get('native_assets', item.get('assets', 0)) for item in balance.get('items', [])):
                raise RpcError('账户仍有余额，请先更新为零再删除', 409)
        if not connection.execute('DELETE FROM finance_sources WHERE id=?', (request.params['ident'],)).rowcount:
            raise RpcError('来源不存在', 404)
        finish(connection)
    return Reply(dict(ok=True, revision=state(connection)[0]))


def get_reminder(connection, request):
    revision, reminder = state(connection)
    return Reply(dict(revision=revision, reminder=reminder))


def save_reminder(connection, request):
    payload = request.payload()
    interval, due, notifications = payload.get('interval'), day(payload.get('next_due_on')), payload.get('notifications')
    if not isinstance(interval, str) or interval not in {'monthly', 'weekly', 'off'} or type(notifications) is not bool:
        raise RpcError('提醒设置无效')
    value = dict(interval=interval, next_due_on=due.isoformat(), notifications=notifications, day_of_month=due.day)
    with connection:
        begin(connection, payload)
        connection.execute('UPDATE finance_state SET reminder=? WHERE singleton=1', (encode(value),))
        finish(connection)
    return Reply(dict(revision=state(connection)[0], reminder=value))
