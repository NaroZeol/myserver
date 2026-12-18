from datetime import date, timedelta
import uuid

import pytest
from database import connect, initialize
from modules.finance import service as finance
from modules.finance import rates as fx
from service import handle


@pytest.fixture
def call(database, monkeypatch):
    monkeypatch.setattr(finance, 'today', lambda: date(2026, 10, 18))
    def request(path='/finance', method='GET', body=None, capabilities=('finance.read', 'finance.write')):
        return handle(dict(path=path, method=method, body=body), capabilities, database)
    return request


def put(call, fields, ident=None):
    payload = {**dict(revision=call()['body']['revision'], date='2026-10-18', mode='total',
                      assets=100001, liabilities=20000, note=''), **fields}
    return call('/finance/snapshots/' + (ident or str(uuid.uuid4())), 'PUT', payload)


def test_private_capabilities_are_explicit(call):
    assert call(capabilities=('system.read',))['status'] == 403
    assert call(capabilities=('finance.read',))['status'] == 200
    assert call('/finance/snapshots/a', 'PUT', {}, capabilities=('finance.read',))['status'] == 403
    assert call('/finance/reminder', 'PUT', {}, capabilities=('finance.read',))['status'] == 403
    assert call('/finance', capabilities=('finance.write',))['status'] == 403
    system = call('/system', capabilities=('system.read',))['body']
    assert 'finance' not in system['modules']


def test_empty_real_database_has_sources_and_no_demo_balances(call, database):
    result = call()['body']
    assert len(result['sources']) == 9
    assert result['sources'][0]['items'] == [{'id': 'yuebao', 'name': '余额宝'}, {'id': 'funds', 'name': '基金账户'}]
    assert result['snapshots'] == [] and result['latest'] is None
    initialize(database)
    assert call()['body'] == result


@pytest.mark.parametrize('brand,name,kind', [('zabank', '众安银行', 'bank'),
                                           ('hsbc', '汇丰银行', 'bank'),
                                           ('schwab', '嘉信证券', 'investment')])
def test_new_brands_allow_named_sources_and_custom_items(call, brand, name, kind):
    initial = call()['body']
    preset = next(source for source in initial['sources'] if source['id'] == brand)
    assert (preset['name'], preset['kind'], preset['brand']) == (name, kind, brand)
    ident = str(uuid.uuid4())
    saved = call('/finance/sources/' + ident, 'PUT', dict(revision=initial['revision'],
                 name=name + '个人账户', kind=kind, brand=brand))
    assert saved['status'] == 201
    row = dict(sourceId=ident, assets=0, liabilities=0, checkedOn=None,
               items=[dict(id='cash', name='现金', assets=12345), dict(id='other', name='其他资产', assets=6789)])
    assert put(call, dict(mode='sources', rows=[row]))['status'] == 201
    latest = call()['body']['latest']
    assert latest['assets'] == 19134 and latest['rows'][0]['brand'] == brand


def test_existing_books_keep_sources_and_records_when_defaults_expand(call, database):
    put(call, dict(assets=12345))
    with connect(database) as connection, connection:
        connection.execute("DELETE FROM finance_sources WHERE id IN ('zabank','hsbc','schwab')")
        connection.execute("UPDATE finance_sources SET name='我的支付宝' WHERE id='alipay'")
    before = call()['body']
    initialize(database)
    assert call()['body'] == before


def test_totals_persist_in_server_and_allow_negative_net(call, database):
    result = put(call, {'assets': 10001, 'liabilities': 30000})
    assert result['status'] == 201
    initialize(database)
    latest = call()['body']['latest']
    assert latest['assets'] - latest['liabilities'] == -19999
    assert latest['rows'] is None and latest['mode'] == 'total'
    assert call('/finance/snapshots/' + latest['id'])['body'] == latest


def test_custom_items_sum_once_and_are_historical(call):
    row = dict(sourceId='alipay', name='支付宝', assets=999999, liabilities=123,
               checkedOn='2026-10-17', items=[dict(id='cash', name='余额宝', assets=10001),
                                            dict(id='fund', name='基金账户', assets=23002)])
    first = put(call, dict(date='2026-10-17', mode='sources', rows=[row]))['body']['id']
    row['items'][0]['name'] = '日常备用金'
    row['items'].append(dict(id='extra', name='自定义 <账户>', assets=909))
    put(call, dict(mode='sources', rows=[row]))
    result = call()['body']
    assert result['latest']['assets'] == 33912
    assert result['latest']['liabilities'] == 123
    assert result['latest']['rows'][0]['assets'] == 33912
    assert result['sources'][0]['items'][0]['name'] == '日常备用金'
    old = call('/finance/snapshots/' + first)['body']
    assert old['rows'][0]['items'][0]['name'] == '余额宝'
    assert len(old['rows'][0]['items']) == 2
    assert old['assets'] == 33003


def test_other_source_types_and_custom_source_can_split(call):
    revision = call()['body']['revision']
    assert call('/finance/sources/custom', 'PUT', dict(revision=revision, name='我的账户', kind='custom', brand=None))['status'] == 201
    rows = [dict(sourceId=ident, assets=999, liabilities=0, checkedOn=None,
                 items=[dict(id='one', name='第一项', assets=100), dict(id='two', name='第二项', assets=201)])
            for ident in ('wechat', 'cmb', 'eastmoney', 'binance', 'custom')]
    assert put(call, dict(mode='sources', rows=rows))['status'] == 201
    assert call()['body']['latest']['assets'] == 1505


def test_source_rename_and_item_removal_never_rewrite_old_snapshots(call):
    row = dict(sourceId='cmb', name='招商银行', assets=100, liabilities=0, checkedOn=None,
               items=[dict(id='card', name='工资卡', assets=100)])
    first = put(call, dict(date='2026-10-17', mode='sources', rows=[row]))['body']['id']
    assert call('/finance/sources/cmb', 'PUT', dict(revision=call()['body']['revision'], name='我的招行', kind='bank', brand='cmb'))['status'] == 200
    row.update(name='我的招行', assets=0, items=[])
    put(call, dict(mode='sources', rows=[row]))
    old = call('/finance/snapshots/' + first)['body']['rows'][0]
    assert old['name'] == '招商银行' and old['items'][0]['name'] == '工资卡'
    assert call()['body']['latest']['assets'] == 0


def test_same_date_conflicts_and_revision_guards_are_atomic(call, database):
    original_revision = call()['body']['revision']
    first = put(call, {})['body']['id']
    original = call()['body']
    stale = call('/finance/snapshots/' + first, 'PUT', dict(revision=original_revision,
                 date='2026-10-18', mode='total', assets=1, liabilities=0))
    assert stale['status'] == 409
    assert put(call, {})['status'] == 409
    assert call()['body'] == original
    updated = put(call, dict(assets=12345), first)
    assert updated['status'] == 200 and len(call()['body']['snapshots']) == 1
    with connect(database) as connection:
        assert connection.execute('SELECT count(*) FROM finance_snapshots').fetchone()[0] == 1


@pytest.mark.parametrize('bad', [True, -1, 1.2, '100', None, 1_000_000_000_001])
def test_invalid_money_cannot_change_data(call, bad):
    before = call()['body']
    assert put(call, dict(assets=bad))['status'] == 400
    assert call()['body'] == before


@pytest.mark.parametrize('changes', [dict(date='2026-10-19'), dict(date='2026-02-30'),
                                    dict(mode='unknown'), dict(note='x' * 201)])
def test_invalid_snapshot_values(call, changes):
    assert put(call, changes)['status'] == 400


@pytest.mark.parametrize('parts', [[dict(id='a', name='same', assets=1), dict(id='b', name='same', assets=2)],
                                 [dict(id='a', name='a', assets=1), dict(id='a', name='b', assets=2)],
                                 [dict(id='a', name='  ', assets=1)],
                                 [dict(id='a', name='a', assets=-1)]])
def test_invalid_or_duplicate_items_are_rejected(call, parts):
    row = dict(sourceId='wechat', assets=0, liabilities=0, checkedOn=None, items=parts)
    assert put(call, dict(mode='sources', rows=[row]))['status'] == 400
    assert call()['body']['snapshots'] == []


def test_reminder_anchor_survives_february_and_late_updates(call):
    result = call('/finance/reminder', 'PUT', dict(revision=call()['body']['revision'], interval='monthly',
                  next_due_on='2026-01-31', notifications=True))
    assert result['status'] == 200
    put(call, dict(date='2026-02-28'))
    assert call()['body']['reminder']['next_due_on'] == '2026-03-31'
    put(call, dict(date='2026-04-01'))
    assert call()['body']['reminder']['next_due_on'] == '2026-04-30'
    put(call, dict(date='2026-04-30'))
    assert call()['body']['reminder']['next_due_on'] == '2026-05-31'


def test_totals_do_not_borrow_old_source_allocation_and_old_edits_keep_current_templates(call):
    rows = [dict(sourceId='alipay', assets=100, liabilities=0, checkedOn=None,
                 items=[dict(id='a', name='旧名称', assets=100)])]
    ident = put(call, dict(date='2026-09-30', mode='sources', rows=rows))['body']['id']
    rows[0]['items'][0]['name'] = '新名称'
    put(call, dict(date='2026-10-17', mode='sources', rows=rows))
    put(call, dict(mode='total'))
    result = call()['body']
    assert result['latest']['rows'] is None
    assert result['latest_detailed']['date'] == '2026-10-17'
    rows[0]['items'][0]['name'] = '补改历史'
    put(call, dict(date='2026-09-30', mode='sources', rows=rows), ident)
    assert call()['body']['sources'][0]['items'][0]['name'] == '新名称'


def test_history_paging_and_delete(call, database):
    from datetime import timedelta
    for index in range(62):
        put(call, dict(date=(date(2026, 8, 1) + timedelta(days=index)).isoformat()))
    result = call()['body']
    assert len(result['snapshots']) == 60 and result['has_more']
    older = call('/finance/snapshots?before=' + result['snapshots'][-1]['date'])['body']
    assert len(older['items']) == 2 and not older['has_more']
    ident = result['latest']['id']
    assert call('/finance/snapshots/' + ident, 'DELETE', dict(revision=result['revision']))['status'] == 200
    assert call('/finance/snapshots/' + ident)['status'] == 404


def test_only_finance_state_is_in_shared_database_backup(call, database, tmp_path):
    from cli import backup
    put(call, {})
    target = tmp_path / 'financial-backup.sqlite'
    backup(database, target)
    assert handle(dict(path='/finance', method='GET'), ['finance.read'], target)['body'] == call()['body']


def test_simultaneous_device_writes_have_one_winner(call):
    from concurrent.futures import ThreadPoolExecutor
    revision = call()['body']['revision']
    def save(index):
        return call('/finance/snapshots/' + str(uuid.uuid4()), 'PUT',
                    dict(revision=revision, date=f'2026-10-{17 + index}', mode='total', assets=100 + index, liabilities=0))
    with ThreadPoolExecutor(max_workers=2) as workers:
        replies = list(workers.map(save, (0, 1)))
    assert sorted(reply['status'] for reply in replies) == [201, 409]
    assert len(call()['body']['snapshots']) == 1


@pytest.mark.parametrize('path,body', [('/finance/sources/new', dict(name='test', kind=[], brand=None)),
                                     ('/finance/sources/new', dict(name='test', kind='bank', brand={})),
                                     ('/finance/reminder', dict(interval={}, next_due_on='2026-11-01', notifications=True))])
def test_invalid_field_types_are_client_errors(call, path, body):
    before = call()['body']
    assert call(path, 'PUT', dict(revision=before['revision'], **body))['status'] == 400
    assert call()['body'] == before


def test_weekly_and_off_reminders_and_deleted_account_history(call):
    assert call('/finance/reminder', 'PUT', dict(revision=call()['body']['revision'], interval='weekly',
                next_due_on='2026-10-01', notifications=False))['status'] == 200
    ident = put(call, dict(date='2026-10-17', mode='sources', rows=[dict(sourceId='wechat', assets=101, liabilities=0, checkedOn=None)]))['body']['id']
    assert call()['body']['reminder']['next_due_on'] == '2026-10-22'
    assert call()['body']['reminder']['notifications'] is False
    assert call('/finance/sources/wechat', 'DELETE', dict(revision=call()['body']['revision']))['status'] == 409
    assert put(call, dict(mode='sources', rows=[dict(sourceId='wechat', assets=0, liabilities=0, checkedOn=None)]))['status'] == 201
    assert call('/finance/sources/wechat', 'DELETE', dict(revision=call()['body']['revision']))['status'] == 200
    assert not any(source['id'] == 'wechat' for source in call()['body']['sources'])
    assert not any(source['id'] == 'wechat' for source in call()['body']['archived_sources'])
    assert call('/finance/snapshots/' + ident)['body']['rows'][0]['assets'] == 101
    assert call('/finance/reminder', 'PUT', dict(revision=call()['body']['revision'], interval='off',
                next_due_on='2026-01-01', notifications=True))['status'] == 200
    put(call, dict(date='2026-10-17', assets=10), ident)
    assert call()['body']['reminder']['next_due_on'] == '2026-01-01'


def test_foreign_original_amounts_and_debt_convert_exactly(call):
    row = dict(sourceId='hsbc', currency='USD', rate='7.12345678', native_assets=10001,
               native_liabilities=123, assets=0, liabilities=0, checkedOn=None)
    assert put(call, dict(fx_version=1, mode='sources', rows=[row]))['status'] == 201
    latest = call()['body']['latest']
    saved = latest['rows'][0]
    assert saved['native_assets'] == 10001 and saved['native_liabilities'] == 123
    assert saved['rate'] == '7.12345678' and saved['currency'] == 'USD'
    assert latest['assets'] == 71242 and latest['liabilities'] == 876


def test_one_source_can_mix_currencies_and_pin_historical_rates(call):
    row = dict(sourceId='hsbc', assets=0, liabilities=0, checkedOn=None, items=[
        dict(id='usd', name='美元', assets=0, native_assets=10001, currency='USD', rate='7.2'),
        dict(id='hkd', name='港元', assets=0, native_assets=20002, currency='HKD', rate='0.9'),
        dict(id='cny', name='人民币', assets=30003)])
    first = put(call, dict(fx_version=1, date='2026-10-17', mode='sources', rows=[row]))['body']['id']
    assert call()['body']['latest']['assets'] == 120012
    row['items'][0]['rate'] = '7.3'
    put(call, dict(fx_version=1, mode='sources', rows=[row]))
    assert call()['body']['latest']['assets'] == 121012
    old = call('/finance/snapshots/' + first)['body']
    assert old['assets'] == 120012 and old['rows'][0]['items'][0]['rate'] == '7.2'
    assert old['rows'][0]['items'][0]['native_assets'] == 10001
    assert old['rows'][0]['items'][0]['assets'] == 72007
    assert old['rows'][0]['items'][0]['cny_assets'] == 72007


@pytest.mark.parametrize('currency,rate', [('USD', '0'), ('USD', '-1'), ('USD', 'NaN'),
    ('USD', 7.2), ('USD', '1.000000001'), ('CNY', '7.2'), ('BTC', '7'), ('HKD', None)])
def test_invalid_exchange_rates_do_not_change_records(call, currency, rate):
    row = dict(sourceId='zabank', currency=currency, rate=rate, native_assets=100,
               native_liabilities=0, assets=0, liabilities=0, checkedOn=None)
    before = call()['body']
    assert put(call, dict(fx_version=1, mode='sources', rows=[row]))['status'] == 400
    assert call()['body'] == before


def test_exchange_rounding_is_per_item_and_never_double_converts(call):
    row = dict(sourceId='schwab', assets=999999, liabilities=0, checkedOn=None, items=[
        dict(id='one', name='一', assets=0, native_assets=1, currency='USD', rate='0.5'),
        dict(id='two', name='二', assets=0, native_assets=1, currency='HKD', rate='0.5')])
    ident = put(call, dict(fx_version=1, mode='sources', rows=[row]))['body']['id']
    saved = call('/finance/snapshots/' + ident)['body']
    assert saved['assets'] == 2
    assert put(call, dict(fx_version=1, mode='sources', rows=saved['rows']), ident)['status'] == 200
    assert call()['body']['latest']['assets'] == 2


def test_old_clients_cannot_overwrite_foreign_records(call):
    row = dict(sourceId='hsbc', assets=0, liabilities=0, checkedOn=None,
               items=[dict(id='usd', name='美元', assets=0, native_assets=100, currency='USD', rate='7')])
    ident = put(call, dict(fx_version=1, mode='sources', rows=[row]))['body']['id']
    before = call()['body']
    assert put(call, dict(mode='sources', rows=[dict(sourceId='hsbc', assets=100, liabilities=0, checkedOn=None)]), ident)['status'] == 409
    assert call()['body'] == before


def test_old_clients_can_edit_cny_without_stale_native_amounts_winning(call):
    rows = [dict(sourceId='wechat', assets=100, liabilities=10, checkedOn=None),
            dict(sourceId='alipay', assets=0, liabilities=20, checkedOn=None,
                 items=[dict(id='cash', name='余额宝', assets=200)])]
    ident = put(call, dict(mode='sources', rows=rows))['body']['id']
    # Old clients copy unknown response fields, then update only their known amounts.
    saved = call('/finance/snapshots/' + ident)['body']['rows']
    saved[0].update(assets=300, liabilities=30)
    saved[1]['items'][0]['assets'] = 400
    saved[1]['liabilities'] = 40
    assert put(call, dict(mode='sources', rows=saved), ident)['status'] == 200
    latest = call()['body']['latest']
    assert latest['assets'] == 700 and latest['liabilities'] == 70
    assert latest['rows'][0]['native_assets'] == 300
    assert latest['rows'][1]['items'][0]['native_assets'] == 400


@pytest.fixture
def rate_feed(monkeypatch):
    from decimal import Decimal
    requests = []
    def fetch(day):
        requests.append(day)
        return [dict(base='CNY', quote='USD', rate=Decimal('0.125'), date=day),
                dict(base='CNY', quote='HKD', rate=Decimal('1.25'), date='2026-10-16'),
                dict(base='CNY', quote='USDT', rate=Decimal('0.126'), date=day)]
    monkeypatch.setattr(fx, 'fetch', fetch)
    return requests


def test_automatic_rates_convert_direction_and_cache_without_changing_ledger(call, rate_feed):
    before = call()['body']
    result = call('/finance/rates?date=2026-10-18')['body']
    assert result['source'] == 'Frankfurter' and result['base'] == 'CNY'
    assert result['rates']['USD'] == dict(rate='8.00000000', date='2026-10-18')
    assert result['rates']['HKD'] == dict(rate='0.80000000', date='2026-10-16')
    assert result['rates']['USDT']['rate'] == '7.93650794'
    assert result['rates']['CNY']['rate'] == '1'
    assert result['stale'] is False
    assert call('/finance/rates')['body'] == result
    assert rate_feed == ['2026-10-18']
    assert call()['body'] == before


def test_rates_use_recording_date_and_keep_dates_separate(call, rate_feed):
    assert call('/finance/rates?date=2026-10-17')['status'] == 200
    assert call('/finance/rates')['status'] == 200
    assert rate_feed == ['2026-10-17', '2026-10-18']
    assert call('/finance/rates?date=2026-10-17')['body']['requested_on'] == '2026-10-17'
    assert len(rate_feed) == 2


def test_expired_rate_cache_refreshes_and_offline_uses_only_same_date(call, rate_feed, monkeypatch):
    from datetime import datetime, timedelta, timezone
    current = datetime(2026, 10, 18, tzinfo=timezone.utc)
    monkeypatch.setattr(fx, 'clock', lambda: current)
    original = call('/finance/rates')['body']
    current += timedelta(hours=7)
    assert call('/finance/rates')['body']['fetched_at'] != original['fetched_at']
    assert len(rate_feed) == 2
    current += timedelta(hours=7)
    def offline(day):
        raise OSError('offline')
    monkeypatch.setattr(fx, 'fetch', offline)
    fallback = call('/finance/rates')['body']
    assert fallback['stale'] is True and fallback['rates'] == original['rates']
    assert call('/finance/rates?date=2026-10-17')['status'] == 503


@pytest.mark.parametrize('query', ['date=2026-10-19', 'date=2026-02-30', 'date=', 'date=not-a-date'])
def test_bad_rate_dates_never_reach_provider(call, rate_feed, query):
    assert call('/finance/rates?' + query)['status'] == 400
    assert not rate_feed


def test_rate_read_permission_checked_before_any_external_request(call, rate_feed):
    assert call('/finance/rates', capabilities=('system.read',))['status'] == 403
    assert not rate_feed
    assert call('/finance/rates', capabilities=('finance.read',))['status'] == 200


@pytest.mark.parametrize('data', [None, [], {}, [None],
    [dict(base='USD', quote='USD', rate=1, date='2026-10-18')],
    [dict(base='CNY', quote='USD', rate=0, date='2026-10-18')],
    [dict(base='CNY', quote='USD', rate=True, date='2026-10-18')],
    [dict(base='CNY', quote='USD', rate='NaN', date='2026-10-18')],
    [dict(base='CNY', quote='USD', rate=1, date='2026-10-19')],
    [dict(base='CNY', quote='USD', rate=1, date='invalid')],
    [dict(base='CNY', quote='BTC', rate=1, date='2026-10-18')]])
def test_invalid_rate_provider_data_is_a_retryable_failure(call, monkeypatch, data):
    monkeypatch.setattr(fx, 'fetch', lambda day: data)
    before = call()['body']
    assert call('/finance/rates')['status'] == 503
    assert call()['body'] == before


def test_automatic_quote_provenance_and_history_survive_new_rates(call, rate_feed, monkeypatch):
    quote = call('/finance/rates?date=2026-10-17')['body']['rates']['USD']
    row = dict(sourceId='hsbc', currency='USD', rate=quote['rate'], rate_source='Frankfurter',
               rate_date=quote['date'], native_assets=100, native_liabilities=0, checkedOn=None,
               items=[dict(id='cash', name='美元现金', currency='USD', rate=quote['rate'],
                           native_assets=100, rate_source='Frankfurter', rate_date=quote['date'])])
    ident = put(call, dict(fx_version=1, date='2026-10-17', mode='sources', rows=[row]))['body']['id']
    original = call('/finance/snapshots/' + ident)['body']
    assert original['assets'] == 800
    assert original['rows'][0]['rate_date'] == '2026-10-17'
    assert original['rows'][0]['items'][0]['rate_source'] == 'Frankfurter'
    monkeypatch.setattr(fx, 'fetch', lambda day: [dict(base='CNY', quote='USD', rate=1, date=day)])
    call('/finance/rates')
    assert call('/finance/snapshots/' + ident)['body'] == original
    row['rate_date'] = '2026-10-18'
    assert put(call, dict(fx_version=1, date='2026-10-17', mode='sources', rows=[row]), ident)['status'] == 400


def test_rate_fetch_uses_fixed_public_query_and_bounded_decimal_response(monkeypatch):
    from decimal import Decimal
    from urllib.parse import urlsplit, parse_qs
    class Response:
        def __enter__(self):
            return self
        def __exit__(self, *args):
            pass
        def read(self, limit):
            assert limit == 65537
            return b'[{"base":"CNY","quote":"USD","date":"2026-10-18","rate":0.125}]'
    def open_request(request, timeout):
        url = urlsplit(request.full_url)
        assert url.scheme == 'https' and url.netloc == 'api.frankfurter.dev' and url.path == '/v2/rates'
        query = parse_qs(url.query)
        assert set(query) == {'base', 'quotes', 'date'}
        assert query['base'] == ['CNY'] and query['date'] == ['2026-10-18']
        assert set(query['quotes'][0].split(',')) == fx.CURRENCIES - {'CNY'}
        assert request.data is None and timeout == 6
        return Response()
    monkeypatch.setattr(fx, 'urlopen', open_request)
    assert fx.fetch('2026-10-18')[0]['rate'] == Decimal('0.125')


def test_delete_account_removes_configuration_and_preserves_editable_history(call, database):
    row = dict(sourceId='binance', assets=0, liabilities=0, checkedOn=None,
               items=[dict(id='cash', name='闲置资金', assets=1234)])
    older = put(call, dict(date='2026-10-17', mode='sources', rows=[row]))['body']['id']
    row['items'][0]['assets'] = 0
    current = put(call, dict(mode='sources', rows=[row]))['body']['id']
    original = call('/finance/snapshots/' + older)['body']
    assert call('/finance/sources/binance', 'DELETE', dict(revision=call()['body']['revision']))['status'] == 200
    state = call()['body']
    assert not any(source['id'] == 'binance' for source in state['sources'] + state['archived_sources'])
    with connect(database) as connection:
        assert connection.execute("SELECT 1 FROM finance_sources WHERE id='binance'").fetchone() is None
    assert call('/finance/snapshots/' + older)['body'] == original
    assert call('/finance/snapshots/' + current)['body']['assets'] == 0
    # Editing an original snapshot may use its deleted account, with its own saved identity.
    assert put(call, dict(date='2026-10-17', mode='sources', rows=original['rows'], note='补充备注'), older)['status'] == 200
    assert call('/finance/snapshots/' + older)['body']['rows'] == original['rows']
    # A deleted ID cannot be smuggled into a new record, or another existing record.
    assert put(call, dict(date='2026-10-16', mode='sources', rows=original['rows']))['status'] == 400
    other = put(call, dict(date='2026-10-15', mode='sources', rows=[dict(sourceId='wechat', assets=1, liabilities=0)]))['body']['id']
    assert put(call, dict(date='2026-10-15', mode='sources', rows=original['rows']), other)['status'] == 400
    initialize(database)
    assert not any(source['id'] == 'binance' for source in call()['body']['sources'])


@pytest.mark.parametrize('assets,debt', [(100, 0), (0, 100), (100, 100)])
def test_nonzero_accounts_cannot_be_silently_deleted(call, assets, debt):
    put(call, dict(mode='sources', rows=[dict(sourceId='binance', assets=assets, liabilities=debt, checkedOn=None)]))
    before = call()['body']
    assert call('/finance/sources/binance', 'DELETE', dict(revision=before['revision']))['status'] == 409
    assert call()['body'] == before


@pytest.mark.parametrize('split', [False, True])
def test_nonzero_original_amount_that_rounds_to_zero_still_blocks_delete(call, split):
    row = dict(sourceId='hsbc', currency='USD', rate='0.0001', native_assets=1,
               native_liabilities=0, checkedOn=None)
    if split:
        row['items'] = [dict(id='tiny', name='零头', currency='USD', rate='0.0001', native_assets=1)]
    assert put(call, dict(fx_version=1, mode='sources', rows=[row]))['status'] == 201
    assert call()['body']['latest']['assets'] == 0
    assert call('/finance/sources/hsbc', 'DELETE', dict(revision=call()['body']['revision']))['status'] == 409


def test_deleted_foreign_account_can_be_edited_in_original_history_only(call):
    row = dict(sourceId='hsbc', currency='USD', rate='7.2', native_assets=12345,
               native_liabilities=12, checkedOn=None)
    earlier = put(call, dict(date='2026-10-17', fx_version=1, mode='sources', rows=[row]))['body']['id']
    frozen = call('/finance/snapshots/' + earlier)['body']
    zero = dict(row, native_assets=0, native_liabilities=0)
    assert put(call, dict(fx_version=1, mode='sources', rows=[zero]))['status'] == 201
    assert call('/finance/sources/hsbc', 'DELETE', dict(revision=call()['body']['revision']))['status'] == 200
    assert put(call, dict(date='2026-10-17', fx_version=1, mode='sources', rows=frozen['rows'], note='备注'), earlier)['status'] == 200
    assert call('/finance/snapshots/' + earlier)['body']['rows'] == frozen['rows']
    assert put(call, dict(date='2026-10-16', fx_version=1, mode='sources', rows=frozen['rows']))['status'] == 400


def test_shared_catalog_presets_are_accepted_without_creating_default_accounts(call):
    from modules.finance.catalog import CATALOG
    assert len(CATALOG) == 94
    assert any(entry['id'] == 'firstrade' and entry['name'] == '第一证券' for entry in CATALOG)
    assert len(call()['body']['sources']) == 9
    for entry in CATALOG:
        result = call('/finance/sources/catalog-test', 'PUT', dict(revision=call()['body']['revision'],
            name=entry['name'] + '测试', kind=entry['kind'], brand=entry['id']))
        assert result['status'] in (200, 201), entry['id']
    assert call()['body']['latest'] is None


def test_trend_preserves_recorded_values_and_distinguishes_gaps(call):
    parts = [
        dict(id='cash', name='美元活期', currency='USD', rate='7.2', native_assets=10000),
        dict(id='fund', name='港元基金', currency='HKD', rate='0.9', native_assets=2000),
    ]
    row = dict(sourceId='wechat', assets=0, liabilities=0, currency='USD',
               rate='7.2', native_liabilities=1000, items=parts)
    assert put(call, dict(date='2026-10-15', mode='sources', fx_version=1, rows=[row]), 'first')['status'] == 201
    assert put(call, dict(date='2026-10-16'), 'total')['status'] == 201
    row['items'] = [dict(parts[0], name='美元储蓄', rate='7.1', native_assets=0)]
    row['native_liabilities'] = 0
    assert put(call, dict(date='2026-10-17', mode='sources', fx_version=1, rows=[row]), 'changed')['status'] == 201
    assert put(call, dict(mode='sources', fx_version=1,
                          rows=[dict(sourceId='cmb', assets=100, liabilities=0)]), 'other')['status'] == 201

    base = '/finance/trends/wechat'
    assert call(base, capabilities=('system.read',))['status'] == 403
    assert call(base + '?item=bad%20id')['status'] == 400
    values = call(base, capabilities=('finance.read',))['body']['points']
    assert [(point['id'], point['amount']) for point in values] == [
        ('other', None), ('changed', 0), ('total', None), ('first', 66600)]
    assert values[-1]['native'] == {'USD': 9000, 'HKD': 2000}
    cash = call(base + '?item=cash&through=2026-10-17')['body']['points']
    assert [(point['amount'], point.get('native')) for point in cash] == [
        (0, {'USD': 0}), (None, None), (72000, {'USD': 10000})]
    fund = call(base + '?item=fund&before=2026-10-16')['body']['points']
    assert [(point['id'], point['amount']) for point in fund] == [('first', 1800)]


def test_trend_pages_dates_without_overlap(call, database):
    dates = [(date(2026, 10, 18) - timedelta(days=offset)).isoformat() for offset in range(501)]
    with connect(database) as connection, connection:
        connection.executemany('INSERT INTO finance_snapshots VALUES(?,?,?,?,?,?,?,?)',
                               [(f'r{offset}', day, 'total', 0, 0, None, '', day)
                                for offset, day in enumerate(dates)])
    path = '/finance/trends/wechat'
    first = call(path)['body']
    assert first['has_more'] and [point['date'] for point in first['points']] == dates[:500]
    older = call(path + '?before=' + first['points'][-1]['date'])['body']
    assert older == dict(points=[dict(id='r500', date=dates[-1], amount=None)], has_more=False)
