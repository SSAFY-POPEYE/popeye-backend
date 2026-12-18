"""Pure validation and verdict rules, independent of k6 and infrastructure."""
import math
from urllib.parse import urlsplit

K6_VERSION = '2.4.0'


def positive(value, name):
    if type(value) is not int or value < 1:
        raise ValueError(f'{name}: positive integer required')
    return value


def validate_config(source):
    allowed = {'target_url', 'core_url', 'route', 'rate', 'duration_seconds', 'node_count',
               'preallocated_vus', 'max_vus', 'request_timeout_seconds', 'graceful_stop_seconds', 'queue'}
    if set(source) - allowed: raise ValueError('Unknown config keys; credentials belong in environment variables')
    c = dict(source)
    for field in ('target_url', 'core_url'):
        u = urlsplit(str(c.get(field, '')))
        if (u.scheme not in ('http', 'https') or not u.hostname or u.username or u.password
                or u.path not in ('', '/') or u.query or u.fragment):
            raise ValueError(f'{field}: use scheme://host[:port], without credentials or /api')
        c[field] = c[field].rstrip('/')
    if c.get('route') not in ('direct', 'deployed'):
        raise ValueError('route: direct or deployed required')
    for field in ('rate', 'duration_seconds', 'node_count', 'preallocated_vus', 'max_vus',
                  'request_timeout_seconds', 'graceful_stop_seconds'):
        positive(c.get(field), field)
    if c['max_vus'] < c['preallocated_vus']:
        raise ValueError('max_vus must be >= preallocated_vus (per node)')
    if c['graceful_stop_seconds'] < c['request_timeout_seconds']:
        raise ValueError('graceful_stop_seconds must be >= request_timeout_seconds')
    q = c.get('queue')
    if not isinstance(q, dict) or type(q.get('worker_enabled')) is not bool:
        raise ValueError('explicit queue settings and worker_enabled required')
    if set(q) - {'worker_enabled', 'global_capacity', 'popup_capacity', 'call_batch_size', 'worker_interval_seconds'}:
        raise ValueError('Unknown queue settings')
    for field in ('global_capacity', 'popup_capacity', 'call_batch_size', 'worker_interval_seconds'):
        positive(q.get(field), 'queue.' + field)
    partition(c['rate'], c['duration_seconds'], c['node_count'])
    return c


def partition(rate, duration, count):
    for value in (rate, duration, count): positive(value, 'partition')
    if count > rate: raise ValueError('node_count must not exceed rate')
    nodes, offset = [], 0
    for i in range(count):
        node_rate = rate // count + (1 if i < rate % count else 0)
        n = dict(index=i, rate=node_rate, offset=offset, count=node_rate * duration)
        nodes.append(n); offset += n['count']
    return nodes


def percentile(values, quantile):
    """Linear interpolation on the combined sorted samples, never average node p99s."""
    if not values: return None
    values = sorted(values)
    position = (len(values) - 1) * quantile
    low, high = math.floor(position), math.ceil(position)
    return values[low] + (values[high] - values[low]) * (position - low)


def judge(events, c, audit=None, *, start_ms):
    expected = c['rate'] * c['duration_seconds']
    load_issues, failures = [], []
    if len(events) != expected: load_issues.append('request_result_count_mismatch')
    for field in ('memberId', 'index'):
        if len({e.get(field) for e in events}) != len(events):
            load_issues.append('duplicate_' + field)
    if any(not start_ms <= e.get('startedMs', -1) < start_ms + c['duration_seconds'] * 1000 for e in events):
        load_issues.append('request_outside_shared_window')
    valid, delays = 0, []
    for e in events:
        good = (e.get('ok') is True and e.get('status') == 201
                and e.get('code') in ('QUEUE_WAITING', 'QUEUE_READY')
                and isinstance(e.get('ticketId'), str) and bool(e['ticketId'])
                and type(e.get('number')) is int and e['number'] > 0)
        delay = e.get('elapsedMs')
        if not isinstance(delay, (int, float)) or not math.isfinite(delay) or delay < 0:
            good = False
        if good: valid += 1; delays.append(delay)
    failed = len(events) - valid
    if failed: failures.append('invalid_first_response')
    p99 = percentile(delays, .99)
    if p99 is None or p99 >= 1000: failures.append('latency_p99_not_below_1000ms')
    for field in ('ticketId', 'number'):
        values = [e.get(field) for e in events if e.get('ok')]
        if len(set(values)) != len(values): failures.append('duplicate_' + field)
    if audit is not None and audit.get('passed') is not True: failures.append('redis_audit_failed')
    verdict = 'INVALID' if load_issues else 'FAIL' if failures else 'INCOMPLETE' if audit is None else 'PASS'
    return dict(verdict=verdict, expected=expected, completed=len(events), succeeded=valid,
                failed=failed, p99_ms=p99, p95_ms=percentile(delays, .95),
                average_ms=sum(delays) / len(delays) if delays else None,
                max_ms=max(delays) if delays else None, load_issues=load_issues,
                failures=failures, audit_complete=audit is not None,
                lt01_achieved=verdict == 'PASS' and c['rate'] == 20000 and c['duration_seconds'] == 10,
                scope='LT-01 first issuance only; not reservation or instantaneous slot-limit proof')
