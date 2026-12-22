"""One controller-side synthetic booking before a measured LT-01 plan."""
import datetime as dt
import hashlib
import os
import secrets
import time
import uuid
from urllib.parse import urlencode, urlsplit

from .infrastructure import request_json, required

SEOUL = dt.timezone(dt.timedelta(hours=9))
OPERATIONS = {'ticket', 'reservation'}
RESULTS = {'success', 'rejected', 'error'}
# Compare the normalized host without publishing the deployment address.
LIVE_HOST_SHA256 = '71ce132b5b2651946e5a2d87ec2630a802775f38365aedbe1acc15258b43b9c9'


def check_target(config):
    hosts = {urlsplit(config[k]).hostname.rstrip('.') for k in ('target_url', 'core_url')}
    if any(hashlib.sha256(host.encode()).hexdigest() == LIVE_HOST_SHA256 for host in hosts):
        raise ValueError('The live service cannot be used for load-test fixtures')
    if config['route'] == 'direct' and not hosts <= {'localhost', '127.0.0.1', '::1'}:
        raise ValueError('Direct warm-up is loopback only')


def settings(config):
    check_target(config)
    if config['route'] == 'direct' and not os.environ.get('LT_PROMETHEUS_URL'):
        return None  # Standalone local smoke runs do not include Prometheus.
    if os.environ.get('LT_ALLOW_FIXTURES') != '1' or required('LT_WARMUP_TARGET') != config['target_url']:
        raise ValueError('Authorize the exact isolated target for warm-up')
    if config['route'] == 'deployed' and (config['target_url'] != config['core_url']
                                          or not config['target_url'].startswith('https://')):
        raise ValueError('Warm-up requires a single isolated HTTPS deployment')
    if not config['queue']['worker_enabled']:
        raise ValueError('Warm-up requires an active queue worker')
    monitor = required('LT_PROMETHEUS_URL').rstrip('/')
    u = urlsplit(monitor)
    if u.scheme not in ('http', 'https') or not u.hostname or u.username or u.password or u.path or u.query or u.fragment:
        raise ValueError('Set LT_PROMETHEUS_URL to the private Prometheus base URL')
    return monitor


def samples(series, targets, now):
    """Require recent samples for every result on every instance, including idle instances."""
    values = {}
    for item in series:
        label, points = item['metric'], item['values']
        instance, op, result = (label[k] for k in ('instance', 'operation', 'result'))
        if len(points) < 2 or now - points[-1][0] > 12:
            return None
        key = (instance, op, result)
        if key in values or op not in OPERATIONS or result not in RESULTS:
            raise ValueError('Unexpected or duplicate metric labels')
        values[key] = (points[-1][0], float(points[-1][1]))
    if {key[0] for key in values} != targets or {key[1] for key in values} != OPERATIONS:
        return None
    if len(values) != len(targets) * len(RESULTS):
        return None
    for target in targets:
        labels = [(op, result) for instance, op, result in values if instance == target]
        if len({op for op, _ in labels}) != 1 or {result for _, result in labels} != RESULTS:
            return None
    return values


def check_plan(plan):
    check_target(plan['config'])
    proof = plan.get('warmup')
    if not proof and plan['config']['route'] == 'direct':
        return
    if (not proof or not proof.get('popup_id') or str(proof['popup_id']) == str(plan['popup_id'])
            or proof.get('targets', 0) < 2 or not proof.get('verified_ms')
            or plan['start_ms'] - proof['verified_ms'] < 65_000):
        raise ValueError('A separate, verified warm-up at least 65s before measurement is required')


def observed(before, after):
    if not after or before.keys() != after.keys():
        return False
    changes = dict.fromkeys(OPERATIONS, 0)
    for key, (timestamp, value) in after.items():
        old_time, old_value = before[key]
        if timestamp <= old_time or value < old_value:
            return False
        if key[2] == 'success':
            changes[key[1]] += value - old_value
    return all(delta == 1 for delta in changes.values())


def scrape(monitor):
    def query(expr):
        status, body = request_json(monitor + '/api/v1/query?' + urlencode({'query': expr}))
        if status != 200 or body.get('status') != 'success':
            raise ValueError('Prometheus query failed')
        return body['data']['result']
    targets = query('up{job="popeye"}')
    if not targets or any(float(row['value'][1]) != 1 for row in targets):
        return None
    return samples(query('popeye_api_requests_total{job="popeye"}[20s]'),
                   {t['metric']['instance'] for t in targets}, time.time())


def wait_for(check, description, timeout=35):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        value = check()
        if value:
            return value
        time.sleep(1)
    raise ValueError('Warm-up timed out: ' + description)


def warmup(config, monitor):
    core, queue = config['core_url'], config['target_url']
    before = wait_for(lambda: scrape(monitor), 'two baseline scrapes on all targets')
    marker = uuid.uuid4().hex
    account = dict(email='lt-warm-'+marker+'@example.test', password='Wm!7'+secrets.token_hex(16))
    token = None

    def post(url, body, expected, headers=None):
        status, reply = request_json(url, 'POST', body, token, headers)
        if status != expected:
            raise ValueError('Unexpected warm-up response: ' + str(status))
        return reply['data']

    post(core + '/api/auth/signup', dict(account, name='LTWarmup', birthDate='2000-01-01',
                                         gender='UNDISCLOSED', phone='01000000000'), 201)
    token = post(core + '/api/auth/login', account, 200)['accessToken']
    now = dt.datetime.now(SEOUL)
    slot = dt.datetime.combine(now.date() + dt.timedelta(days=1), dt.time(12), SEOUL)
    opening = now + dt.timedelta(seconds=4)
    popup = post(core + '/api/host/popups', dict(
        name='LT-WARM-' + marker, location='Isolated test', description='Excluded from measurement',
        operationStartDate=now.date().isoformat(), operationEndDate=slot.date().isoformat(),
        bookingOpensAt=opening.isoformat(timespec='seconds'), maxCompanions=0,
        timeSlots=[dict(startsAt=slot.isoformat(), endsAt=(slot+dt.timedelta(hours=1)).isoformat(), capacity=1)]),
        201, {'Idempotency-Key': str(uuid.UUID(marker))})
    path = '/api/popups/' + str(popup['popupId'])
    slot_id = request_json(core + path, token=token)[1]['data']['timeSlots'][0]['slotId']
    time.sleep(max(0, opening.timestamp() - time.time()))
    ticket = post(queue + path + '/queue/tickets', {}, 201)['ticket']['ticketId']

    def me():
        return request_json(queue + path + '/me', token=token)[1]

    wait_for(lambda: me()['code'] == 'QUEUE_READY', 'queue call')
    entry = post(queue + path + '/entry', {'ticketId': ticket}, 200)
    headers = {'X-Entry-Token': entry['entryToken']}
    post(queue + path + '/entry/start', {}, 200, headers)
    booking = post(core + path + '/reservations', {'slotId': str(slot_id)}, 201,
                   {**headers, 'Idempotency-Key': str(uuid.uuid4())})
    wait_for(lambda: me()['data'].get('reservationId') == booking['reservationId'], 'reservation confirmation')
    wait_for(lambda: observed(before, scrape(monitor)), 'both successful increments')
    return dict(popup_id=str(popup['popupId']), targets=len(before)//len(RESULTS), verified_ms=int(time.time()*1000))
