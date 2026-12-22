"""Manual LT-01 preparation, execution, evidence collection and audit. Python 3.12+."""
import argparse
import collections
import datetime as dt
import gzip
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import threading
import time
import uuid

from lib import warmup
from lib.contract import K6_VERSION, judge, partition, validate_config
from lib.infrastructure import database, read_json, redis_connection, request_json, required, write_json

ROOT = Path(__file__).resolve().parent
UTC = dt.timezone.utc
SEOUL = dt.timezone(dt.timedelta(hours=9))


def fingerprint(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(',', ':')).encode()).hexdigest()


def verify_accounts(users, needed, valid_until):
    import jwt
    if len(users) < needed: raise ValueError('Insufficient distinct accounts for requested load')
    key = Path(required('LT_PUBLIC_KEY_PATH')).read_text(encoding='utf-8')
    seen, tokens = set(), set()
    for u in users[:needed]:
        try:
            claims = jwt.decode(u['accessToken'], key, algorithms=['RS256'], issuer='popeye-auth',
                                audience='popeye-api', options={'require': ['sub', 'iss', 'aud', 'exp', 'iat', 'jti']})
        except (jwt.PyJWTError, KeyError): raise ValueError('Invalid account JWT signature/claims') from None
        member = str(u.get('memberId', ''))
        if (not re.fullmatch(r'[1-9][0-9]*', member) or claims['sub'] != member
                or claims['exp'] <= valid_until or member in seen or u['accessToken'] in tokens):
            raise ValueError('Duplicate account/token, wrong subject or insufficient JWT lifetime')
        u['exp'] = claims['exp']; seen.add(member); tokens.add(u['accessToken'])


def prepare(args):
    import bcrypt
    if os.environ.get('LT_ALLOW_FIXTURES') != '1':
        raise ValueError('LT_ALLOW_FIXTURES=1 required for writes to the dedicated test database')
    if not re.fullmatch(r'[a-z0-9-]{1,40}', args.namespace): raise ValueError('Invalid fixture namespace')
    if args.count < 1: raise ValueError('count must be positive')
    c = validate_config(read_json(args.config))
    warmup.check_target(c)
    password = required('LT_TEST_PASSWORD')
    if not 8 <= len(password.encode()) <= 72 or not password.isascii() or any(ch.isspace() for ch in password):
        raise ValueError('Fixture password must be 8..72 ASCII bytes without spaces')
    encoded = bcrypt.hashpw(password.encode(), bcrypt.gensalt(rounds=10, prefix=b'2b')).decode()
    # One shared dummy password hash is intentional: password hashing is outside LT-01.
    with database() as db:
        with db.cursor() as cur:
            for first in range(0, args.count, 1000):
                rows = [(f'lt-{args.namespace}-{i}@example.test', encoded, f'LT {args.namespace} {i}')
                        for i in range(first, min(first + 1000, args.count))]
                cur.executemany("""INSERT INTO users(email,password_hash,name,birth_date,gender,phone)
                    VALUES(%s,%s,%s,'2000-01-01','UNDISCLOSED','01000000000')
                    ON DUPLICATE KEY UPDATE email=users.email""", rows)
        db.commit()
    users = []
    partial = Path(args.output).with_suffix('.partial.json')
    for i in range(args.count):
        email = f'lt-{args.namespace}-{i}@example.test'
        status, response = request_json(c['core_url'] + '/api/auth/login', 'POST',
                                        dict(email=email, password=password))
        if status != 200 or response.get('code') != 'LOGIN_COMPLETED': raise ValueError('Fixture login failed')
        data = response['data']
        users.append(dict(memberId=data['member']['memberId'], accessToken=data['accessToken']))
        if (i + 1) % 1000 == 0: write_json(partial, users, private=True)
    verify_accounts(users, args.count, time.time() + 60)
    write_json(args.output, users, private=True)
    partial.unlink(missing_ok=True)
    print(f'Prepared {len(users)} accounts by real login; tokens were not printed')


def preflight(r, popup_id=None):
    generation = r.get('{popeye-queue}:generation')
    if not generation: raise ValueError('Redis generation missing: explicit operator reconciliation/resume required')
    root = '{popeye-queue}:' + generation + ':'
    if r.scard(root + 'active'): raise ValueError('Active slots from previous work remain; audit/retire that run first')
    for popup in r.zrange(root + 'popups', 0, -1):
        end = r.hget(root + 'meta:' + popup, 'endSec')
        if end and int(end) > time.time() and r.zcard(root + 'waiting:' + popup):
            raise ValueError('A previous popup still has callable work; retire its audited run first')
    if popup_id and (r.hlen(root + 'tickets:' + popup_id) or r.hlen(root + 'current:' + popup_id)):
        raise ValueError('Popup already has queue tickets')
    return generation


def plan(args):
    c = validate_config(read_json(args.config))
    monitor = warmup.settings(c)
    run_id = args.run_id or (dt.datetime.now(UTC).strftime('%Y%m%dT%H%M%SZ-') + uuid.uuid4().hex[:8])
    if not re.fullmatch(r'[A-Za-z0-9_-]{1,70}', run_id): raise ValueError('Invalid run id')
    output = ROOT / 'results' / run_id
    if output.exists(): raise ValueError('Run id already exists; never overwrite evidence')
    users = read_json(args.accounts)
    if args.lead_seconds < 15: raise ValueError('Allow >=15 seconds for common-start preparation')
    start = int((time.time() + args.lead_seconds) * 1000)
    needed = c['rate'] * c['duration_seconds']
    verify_accounts(users, needed, start / 1000 + c['duration_seconds'] + c['graceful_stop_seconds'])
    r = redis_connection(); generation = preflight(r)
    with database() as db:
        with db.cursor() as cur:
            cur.execute('SELECT generation,running FROM queue_control WHERE id=1'); control = cur.fetchone()
            if not control or not control['running'] or control['generation'] != generation:
                raise ValueError('Core queue is paused or generation mismatch; explicit manual resume required')
    proof = None
    if monitor:
        proof = warmup.warmup(c, monitor)
        if preflight(r) != generation:
            raise ValueError('Generation changed during warm-up')
        # Keep the preceding 60-second report window free of warm-up requests.
        start = int((time.time() + max(65, args.lead_seconds)) * 1000)
        if any(u['exp'] <= start / 1000 + c['duration_seconds'] + c['graceful_stop_seconds']
               for u in users[:needed]):
            raise ValueError('Refresh accounts after warm-up')
    now = dt.datetime.now(SEOUL)
    tomorrow = now.date() + dt.timedelta(days=1)
    slot = dt.datetime.combine(tomorrow, dt.time(12), SEOUL)
    opening = now + dt.timedelta(seconds=3)
    body = dict(name='LT-' + run_id, location='Dedicated load-test fixture', description='LT-01 first issuance',
                operationStartDate=now.date().isoformat(), operationEndDate=tomorrow.isoformat(),
                bookingOpensAt=opening.isoformat(timespec='seconds'), maxCompanions=0,
                timeSlots=[dict(startsAt=slot.isoformat(), endsAt=(slot + dt.timedelta(hours=1)).isoformat(), capacity=10)])
    status, response = request_json(c['core_url'] + '/api/host/popups', 'POST', body, users[0]['accessToken'],
                                    {'Idempotency-Key': str(uuid.uuid5(uuid.NAMESPACE_URL, 'popeye-load:' + run_id))})
    if status != 201 or response.get('code') != 'POPUP_CREATED': raise ValueError('Fresh popup creation failed')
    popup_id = str(response['data']['popupId'])
    preflight(r, popup_id)
    with database() as db:
        with db.cursor() as cur:
            cur.execute('SELECT COUNT(*) AS n FROM reservations WHERE popup_id=%s', (popup_id,))
            if cur.fetchone()['n']: raise ValueError('Fresh popup already has reservations')
    nodes = partition(c['rate'], c['duration_seconds'], c['node_count'])
    # Tokens live only in private input files, not the public manifest or raw metrics.
    for node in nodes:
        subset = users[node['offset']:node['offset'] + node['count']]
        write_json(ROOT / 'data' / run_id / f'node-{node["index"]}.json', subset, private=True)
    commit = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT.parent, text=True).strip()
    value = dict(run_id=run_id, config=c, nodes=nodes, start_ms=start, popup_id=popup_id,
                 generation=generation, k6_version=K6_VERSION, commit=commit,
                 prepared_at=dt.datetime.now(UTC).isoformat(), owner_id=users[0]['memberId'],
                 account_members=[str(u['memberId']) for u in users[:needed]],
                 limitations=['Instantaneous G/C violation proof not instrumented',
                              'Reservation correctness is outside first-issuance scope'])
    if proof:
        value['warmup'] = proof
    warmup.check_plan(value)
    sources = [ROOT / 'loadtest.py', ROOT / 'requirements.txt',
               *sorted((ROOT / 'lib').glob('*.py')), *sorted((ROOT / 'scenarios').glob('*.js'))]
    value['source_hashes'] = {str(f.relative_to(ROOT)).replace('\\', '/'): hashlib.sha256(f.read_bytes().replace(b'\r\n', b'\n')).hexdigest()
                              for f in sources}
    value['plan_hash'] = fingerprint(value)
    write_json(output / 'manifest.json', value)
    print(str(output / 'manifest.json'))


def verify_plan(path):
    p = read_json(path); expected = p.pop('plan_hash')
    if fingerprint(p) != expected: raise ValueError('Plan was modified after creation')
    p['plan_hash'] = expected
    validate_config(p['config'])
    return p


def observe(stop, output, p, process):
    import psutil
    local = psutil.Process(process.pid)
    r = redis_connection()
    with Path(output).open('w', encoding='utf-8') as f:
        while not stop.is_set():
            record = dict(at=dt.datetime.now(UTC).isoformat(), host_cpu_percent=psutil.cpu_percent(),
                          host_memory_percent=psutil.virtual_memory().percent,
                          network=psutil.net_io_counters()._asdict(),
                          unavailable=['JVM/connection-pool metrics: configure existing external collector',
                                       'ALB/Nginx metrics: attach separately for deployed route'])
            try: record['k6'] = dict(rss=local.memory_info().rss, cpu_percent=local.cpu_percent(),
                                      io=local.io_counters()._asdict())
            except psutil.Error: pass
            try:
                info = r.info()
                record['redis'] = {k: info.get(k) for k in ('used_memory', 'connected_clients',
                    'instantaneous_ops_per_sec', 'evicted_keys', 'total_commands_processed', 'used_cpu_sys', 'used_cpu_user')}
                root = '{popeye-queue}:' + p['generation'] + ':'
                record['sampled_slots'] = dict(global_count=r.scard(root + 'active'),
                                               popup_count=r.scard(root + 'active:' + p['popup_id']))
            except Exception: record['redis'] = {'unavailable': True}
            try:
                with database() as db:
                    with db.cursor() as cur:
                        cur.execute('SHOW GLOBAL STATUS')
                        record['mysql'] = {v['Variable_name']: v['Value'] for v in cur.fetchall()
                            if v['Variable_name'] in ('Threads_connected', 'Threads_running', 'Questions',
                                'Slow_queries', 'Innodb_row_lock_current_waits', 'Innodb_row_lock_time')}
            except Exception: record['mysql'] = {'unavailable': True}
            f.write(json.dumps(record) + '\n'); f.flush()
            stop.wait(1)
    r.close()


def run(args):
    p = verify_plan(args.plan)
    warmup.check_plan(p)
    for name, digest in p.get('source_hashes', {}).items():
        if hashlib.sha256((ROOT / name).read_bytes().replace(b'\r\n', b'\n')).hexdigest() != digest:
            raise ValueError('Tool source differs from the common execution plan')
    if not 0 <= args.node_index < len(p['nodes']): raise ValueError('Invalid node index')
    if len(p['nodes']) > 1 and os.environ.get('LT_CLOCK_SYNC_VERIFIED') != '1':
        raise ValueError('Verify node clock synchronization and set LT_CLOCK_SYNC_VERIFIED=1')
    node = p['nodes'][args.node_index]
    account_file = Path(args.accounts or ROOT / 'data' / p['run_id'] / f'node-{node["index"]}.json').resolve()
    users = read_json(account_file)
    if len(users) != node['count']: raise ValueError('Shard account count mismatch')
    expected = p['account_members'][node['offset']:node['offset'] + node['count']]
    if [str(u['memberId']) for u in users] != expected: raise ValueError('Wrong account shard')
    verify_accounts(users, len(users), p['start_ms'] / 1000 + p['config']['duration_seconds'] + p['config']['graceful_stop_seconds'])
    if preflight(redis_connection(), p['popup_id']) != p['generation']: raise ValueError('Generation changed')
    k6 = args.k6 or os.environ.get('K6_BINARY', 'k6')
    version = subprocess.check_output([k6, 'version'], text=True)
    if not re.search(r'\bv' + re.escape(K6_VERSION) + r'\b', version): raise ValueError('Pinned k6 version mismatch')
    if time.time() * 1000 >= p['start_ms']: raise ValueError('Missed common start; retire this run and create a new plan')
    output = Path(args.plan).resolve().parent / 'nodes' / f'node-{node["index"]}'
    output.mkdir(parents=True, exist_ok=False)
    scenario_plan = {k: p[k] for k in ('run_id', 'config', 'nodes', 'start_ms', 'popup_id')}
    write_json(output / 'scenario-plan.json', scenario_plan)
    env = {k: v for k, v in os.environ.items() if not k.startswith('K6_')}
    env.update(LT_PLAN=str(output / 'scenario-plan.json'), LT_NODE_INDEX=str(node['index']),
               LT_ACCOUNTS=str(account_file), LT_SUMMARY=str(output / 'summary.json'))
    cmd = [k6, 'run', '--no-usage-report', '--out', 'json=' + str(output / 'metrics.json.gz'),
           str(ROOT / 'scenarios' / 'first-ticket.js')]
    stop = threading.Event()
    with (output / 'k6.log').open('w', encoding='utf-8') as log:
        process = subprocess.Popen(cmd, env=env, stdout=log, stderr=subprocess.STDOUT,
                                   creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        observer = threading.Thread(target=observe, args=(stop, output / 'observations.jsonl', p, process), daemon=True)
        observer.start()
        try: code = process.wait(timeout=max(0, p['start_ms'] / 1000 - time.time())
                                 + p['config']['duration_seconds'] + p['config']['graceful_stop_seconds'] + 60)
        except (subprocess.TimeoutExpired, KeyboardInterrupt):
            process.terminate(); process.wait(timeout=10); code = 124
        finally: stop.set(); observer.join(timeout=20)
    write_json(output / 'execution.json', dict(exit_code=code, version=version.strip(), plan_hash=p['plan_hash'],
                                              node=node['index'], observer_complete=not observer.is_alive()))
    print(f'Node {node["index"]} finished: k6 exit={code}; run audit/report for final verdict')
    return code


def records(directory):
    starts, completed, summaries, errors = [], [], [], []
    p = verify_plan(Path(directory) / 'manifest.json')
    for node in p['nodes']:
        d = Path(directory) / 'nodes' / f'node-{node["index"]}'
        try:
            meta = read_json(d / 'execution.json'); summary = read_json(d / 'summary.json')
            if meta['plan_hash'] != p['plan_hash'] or meta['node'] != node['index']: raise ValueError('Wrong node evidence')
            summaries.append(summary)
            if meta['exit_code'] != 0: errors.append(f'node_{node["index"]}_k6_exit_{meta["exit_code"]}')
            with gzip.open(d / 'metrics.json.gz', 'rt', encoding='utf-8') as f:
                for line in f:
                    value = json.loads(line)
                    if value.get('type') != 'Point' or value.get('metric') not in ('lt_started', 'lt_result_ms'): continue
                    data = value['data']; raw = data.get('metadata', {}).get('record')
                    if raw is None: raise ValueError('Missing per-request metadata')
                    event = json.loads(raw)
                    if not node['offset'] <= event['index'] < node['offset'] + node['count']:
                        raise ValueError('Evidence index outside node shard')
                    (starts if value['metric'] == 'lt_started' else completed).append(event)
        except Exception as e:
            errors.append(f'node_{node["index"]}_incomplete_evidence_{type(e).__name__}')
    return p, starts, completed, summaries, errors


def audit(args):
    p, starts, events, _, errors = records(args.directory)
    r = redis_connection(); root = '{popeye-queue}:' + p['generation'] + ':'
    popup = p['popup_id']; issues = collections.Counter()
    if r.get('{popeye-queue}:generation') != p['generation']: issues['generation_changed'] += 1
    expected_members = set(p['account_members'])
    tickets, members, numbers = {}, set(), set()
    for key, raw in r.hscan_iter(root + 'tickets:' + popup, count=500):
        t = json.loads(raw)
        # HSCAN can repeat fields; deduplicate before judging, without retaining tokens.
        if key in tickets: continue
        item = {k: t.get(k) for k in ('id', 'member', 'popup', 'number')}
        if item['member'] in members: issues['duplicate_member'] += 1
        if item['number'] in numbers: issues['duplicate_number'] += 1
        if item['id'] != key or item['popup'] != popup: issues['wrong_ticket_identity'] += 1
        tickets[key] = item; members.add(item['member']); numbers.add(item['number'])
    if members != expected_members: issues['member_set_mismatch'] += 1
    if len(tickets) != len(expected_members): issues['ticket_count_mismatch'] += 1
    current = dict(r.hscan_iter(root + 'current:' + popup, count=500))
    if set(current) != expected_members: issues['current_member_set_mismatch'] += 1
    for ticket in tickets.values():
        if current.get(ticket['member']) != ticket['id']: issues['current_link_mismatch'] += 1
    for e in events:
        t = tickets.get(e.get('ticketId'))
        if not t or any(str(t[k]) != str(e[v]) for k, v in
                        (('member', 'memberId'), ('popup', 'popupId'), ('number', 'number'))):
            issues['response_storage_mismatch'] += 1
    if r.get('{popeye-queue}:generation') != p['generation']: issues['generation_changed_during_audit'] += 1
    with database() as db:
        with db.cursor() as cur:
            cur.execute('SELECT COUNT(*) AS n FROM reservations WHERE popup_id=%s', (popup,))
            if cur.fetchone()['n']: issues['unexpected_reservation_in_issuance_test'] += 1
    result = dict(passed=not issues and not errors and len(events) == len(expected_members),
                  plan_hash=p['plan_hash'], ticket_count=len(tickets), expected=len(expected_members),
                  issues=dict(issues), evidence_errors=errors, at=dt.datetime.now(UTC).isoformat(),
                  instantaneous_slot_limit='NOT_VERIFIED: samples are diagnostic only')
    write_json(Path(args.directory) / 'audit' / 'audit.json', result)
    print(f'Redis audit: {"PASS" if result["passed"] else "FAIL"}, tickets={len(tickets)}')
    return 0 if result['passed'] else 1


def report(args):
    p, starts, events, summaries, errors = records(args.directory)
    audit_path = Path(args.directory) / 'audit' / 'audit.json'
    checked = read_json(audit_path) if audit_path.exists() else None
    if checked and checked.get('plan_hash') != p['plan_hash']: checked = None; errors.append('wrong_audit_plan')
    result = judge(events, p['config'], checked, start_ms=min((e['startedMs'] for e in starts), default=p['start_ms']))
    if len(starts) != result['expected']: result['load_issues'].append('started_count_mismatch')
    start_map = {e['index']: (e['memberId'], e['startedMs']) for e in starts}
    if len(start_map) != len(starts) or any(start_map.get(e['index']) != (e['memberId'], e['startedMs']) for e in events):
        result['load_issues'].append('start_completion_mismatch')
    if {str(e['memberId']) for e in events} != set(p['account_members']): result['load_issues'].append('wrong_user_assignment')
    dropped = sum(s.get('metrics', {}).get('dropped_iterations', {}).get('values', {}).get('count', 0) for s in summaries)
    if any(s.get('interrupted') is None for s in summaries): errors.append('interruption_evidence_missing')
    interrupted = sum(s.get('interrupted') or 0 for s in summaries)
    if dropped or interrupted: result['load_issues'].append('dropped_or_interrupted_iterations')
    if errors: result['failures'].extend(errors)
    if result['load_issues']: result['verdict'] = 'INVALID'
    elif result['failures']: result['verdict'] = 'FAIL'
    first_start = min((e['startedMs'] for e in starts), default=p['start_ms'])
    failure_counts = collections.Counter(f'{e.get("status")}:{e.get("code")}:{e.get("errorCode", 0)}'
                                         for e in events if not e.get('ok') or e.get('status') != 201)
    result.update(run_id=p['run_id'], dropped=dropped, interrupted=interrupted,
                  plan_hash=p['plan_hash'], nominal_start_ms=p['start_ms'],
                  first_actual_start_ms=min((e['startedMs'] for e in starts), default=None),
                  last_actual_start_ms=max((e['startedMs'] for e in starts), default=None),
                  start_buckets=dict(collections.Counter(str((e['startedMs'] - first_start) // 1000)
                                                        for e in starts)) if starts else {},
                  failure_counts=dict(failure_counts),
                  observations='See per-node observations.jsonl for collected/unavailable metrics; attach JVM/ALB/Nginx exports separately',
                  limitations=p['limitations'])
    result['lt01_achieved'] = result['lt01_achieved'] and result['verdict'] == 'PASS'
    write_json(Path(args.directory) / 'verdict.json', result)
    text = (f'# {p["run_id"]}\n\nVerdict: **{result["verdict"]}**\n\n'
            f'- Route: {p["config"]["route"]}\n- Expected/completed/success: '
            f'{result["expected"]}/{result["completed"]}/{result["succeeded"]}\n'
            f'- p99: {result["p99_ms"]} ms\n- LT-01 achieved: {result["lt01_achieved"]}\n'
            f'- Load issues: {result["load_issues"]}\n- Failures: {result["failures"]}\n'
            f'- Limitations: {result["limitations"]}\n')
    (Path(args.directory) / 'report.md').write_text(text, encoding='utf-8')
    print(text)
    return 0 if result['verdict'] == 'PASS' else 1


def retire(args):
    """After audit, retire only this run's popup; preserve tickets and all shared keys."""
    if os.environ.get('LT_ALLOW_FIXTURES') != '1': raise ValueError('LT_ALLOW_FIXTURES=1 required')
    p = verify_plan(Path(args.directory) / 'manifest.json')
    if not (Path(args.directory) / 'audit' / 'audit.json').exists(): raise ValueError('Audit before retiring a run')
    r = redis_connection()
    if r.get('{popeye-queue}:generation') != p['generation']: raise ValueError('Generation changed; operator review required')
    root = '{popeye-queue}:' + p['generation'] + ':'; popup = p['popup_id']
    # Refuse already protected rights before committing the DB hide. The Lua
    # repeats these checks atomically to cover changes after this read-only check.
    for ticket_id in r.smembers(root + 'active:' + popup):
        raw = r.hget(root + 'tickets:' + popup, ticket_id)
        if not raw: raise ValueError('Missing active ticket; inspect queue layout before retirement')
        ticket = json.loads(raw)
        if ticket.get('entryId') or ticket.get('pending'):
            raise ValueError('Entered/pending ticket: operator review required before retirement')
        if (ticket.get('id') != ticket_id or ticket.get('popup') != popup
                or not r.sismember(root + 'active', popup + '|' + ticket_id)
                or r.zscore(root + 'deadlines', popup + '|' + ticket_id) is None):
            raise ValueError('Queue active/deadline key layout mismatch; retirement refused')
    # Only CALLED but never-entered rights may be retired by this issuance tool.
    script = """
    if redis.call('GET', KEYS[6]) ~= ARGV[3] then
      return redis.error_reply('Queue generation changed')
    end
    local active = redis.call('SMEMBERS', KEYS[1])
    for _, id in ipairs(active) do
      local raw = redis.call('HGET', KEYS[2], id)
      if not raw then return redis.error_reply('Missing active ticket') end
      local t = cjson.decode(raw)
      if t.entryId or t.pending then return redis.error_reply('Entered/pending ticket: operator review required') end
      if t.id ~= id or t.popup ~= ARGV[2]
          or redis.call('SISMEMBER', KEYS[4], ARGV[2] .. '|' .. id) ~= 1
          or not redis.call('ZSCORE', KEYS[5], ARGV[2] .. '|' .. id) then
        return redis.error_reply('Queue active/deadline key layout mismatch')
      end
    end
    redis.call('HSET', KEYS[3], 'endSec', ARGV[1], 'endNano', 0)
    for _, id in ipairs(active) do
      redis.call('SREM', KEYS[1], id)
      redis.call('SREM', KEYS[4], ARGV[2] .. '|' .. id)
      redis.call('ZREM', KEYS[5], ARGV[2] .. '|' .. id)
    end
    return #active
    """
    with database() as db:
        with db.cursor() as cur:
            cur.execute('SELECT name,owner_id FROM popups WHERE id=%s FOR UPDATE', (popup,)); row = cur.fetchone()
            if not row or row['name'] != 'LT-' + p['run_id'] or str(row['owner_id']) != p['owner_id']:
                raise ValueError('Popup is not owned by this test run')
            cur.execute('SELECT COUNT(*) AS n FROM reservations WHERE popup_id=%s', (popup,))
            if cur.fetchone()['n']: raise ValueError('Never retire a fixture with reservations')
            cur.execute("UPDATE popups SET visibility='DISABLED' WHERE id=%s", (popup,))
        db.commit()
    state_file = Path(args.directory) / 'retirement.json'
    write_json(state_file, dict(popup_id=popup, phase='DATABASE_HIDDEN', at=dt.datetime.now(UTC).isoformat()))
    try:
        r.eval(script, 6, root + 'active:' + popup, root + 'tickets:' + popup,
               root + 'meta:' + popup, root + 'active', root + 'deadlines', '{popeye-queue}:generation',
               int(time.time()) - 1, popup, p['generation'])
        if r.scard(root + 'active:' + popup) != 0:
            raise ValueError('Popup active slots remain after retirement')
        if any(r.sscan_iter(root + 'active', match=popup + '|*', count=500)):
            raise ValueError('Global active membership remains after retirement')
        if r.get('{popeye-queue}:generation') != p['generation']:
            raise ValueError('Queue generation changed during retirement')
    except Exception as error:
        write_json(state_file, dict(popup_id=popup, phase='REDIS_VERIFICATION_FAILED',
                                   error_type=type(error).__name__, at=dt.datetime.now(UTC).isoformat()))
        raise ValueError('Fixture is hidden in MySQL, but Redis cleanup could not be verified; '
                         'inspect the queue layout and retry retire for this run') from None
    write_json(state_file, dict(popup_id=popup, phase='VERIFIED', at=dt.datetime.now(UTC).isoformat()))
    write_json(Path(args.directory) / 'retired.json', dict(popup_id=popup, at=dt.datetime.now(UTC).isoformat()))
    print('Retired only this audited fixture; tickets retained, no Redis reset or generation change')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='command', required=True)
    a = sub.add_parser('prepare'); a.add_argument('--config', required=True); a.add_argument('--count', type=int, required=True)
    a.add_argument('--namespace', required=True); a.add_argument('--output', required=True); a.set_defaults(action=prepare)
    a = sub.add_parser('plan'); a.add_argument('--config', required=True); a.add_argument('--accounts', required=True)
    a.add_argument('--run-id'); a.add_argument('--lead-seconds', type=int, default=60); a.set_defaults(action=plan)
    a = sub.add_parser('run'); a.add_argument('--plan', required=True); a.add_argument('--node-index', type=int, default=0)
    a.add_argument('--accounts'); a.add_argument('--k6'); a.set_defaults(action=run)
    for command, action in [('audit', audit), ('report', report), ('retire', retire)]:
        a = sub.add_parser(command); a.add_argument('directory'); a.set_defaults(action=action)
    args = parser.parse_args()
    try: return args.action(args) or 0
    except (ValueError, OSError, KeyError) as e:
        # Do not print backend bodies, connection strings, token payloads or tracebacks.
        print(f'ERROR: {str(e) if isinstance(e, ValueError) else type(e).__name__}', file=sys.stderr)
        return 2
    except Exception as e:
        print(f'ERROR: {type(e).__name__}; inspect the configured test infrastructure', file=sys.stderr)
        return 2


if __name__ == '__main__': sys.exit(main())
