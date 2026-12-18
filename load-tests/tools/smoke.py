"""Manual, disposable 100-request smoke. Never invoked by backend CI."""
import argparse
import datetime as dt
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import sys
import time
import urllib.request
import uuid

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
from lib.infrastructure import write_json


def port():
    with socket.socket() as s:
        s.bind(('127.0.0.1', 0)); return s.getsockname()[1]


def command(args, **kwargs):
    try:
        return subprocess.check_output(args, stderr=subprocess.STDOUT, text=True, **kwargs).strip()
    except subprocess.CalledProcessError as e:
        raise RuntimeError(e.output.strip()) from None


def ready(url, process):
    end = time.monotonic() + 150
    while time.monotonic() < end:
        if process.poll() is not None: raise RuntimeError('Fixture app exited; inspect local app log')
        try:
            with urllib.request.urlopen(url + '/actuator/health', timeout=2) as response:
                if response.status == 200: return
        except (OSError, ValueError): pass
        time.sleep(.5)
    raise RuntimeError('Fixture startup timed out')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--k6', required=True)
    parser.add_argument('--nodes', type=int, default=1, choices=(1, 2))
    args = parser.parse_args()
    from cryptography.hazmat.primitives.asymmetric import rsa
    from cryptography.hazmat.primitives import serialization
    run_id = 'smoke-' + dt.datetime.now(dt.timezone.utc).strftime('%Y%m%dT%H%M%S-') + uuid.uuid4().hex[:6]
    directory = ROOT / 'data' / run_id; directory.mkdir(parents=True)
    names = ['lt81-mysql-' + uuid.uuid4().hex[:8], 'lt81-redis-' + uuid.uuid4().hex[:8]]
    containers, processes, logs = [], [], []
    mysql, redis, core, queue = [port() for _ in range(4)]
    env = dict(os.environ)
    secret = secrets.token_urlsafe(32)
    database_password = secrets.token_urlsafe(20)
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    private = directory / 'private.pem'; public = directory / 'public.pem'
    private.write_bytes(key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                         serialization.NoEncryption())); os.chmod(private, 0o600)
    public.write_bytes(key.public_key().public_bytes(serialization.Encoding.PEM,
                                                    serialization.PublicFormat.SubjectPublicKeyInfo))
    config = json.loads((ROOT / 'config' / 'smoke.json').read_text())
    config.update(target_url=f'http://127.0.0.1:{queue}', core_url=f'http://127.0.0.1:{core}', node_count=args.nodes)
    write_json(directory / 'config.json', config)
    env.update(DB_URL=f'jdbc:mysql://127.0.0.1:{mysql}/popeye_load?allowPublicKeyRetrieval=true&sslMode=DISABLED',
               DB_USERNAME='popeye', DB_PASSWORD=database_password, REDIS_HOST='127.0.0.1', REDIS_PORT=str(redis),
               JWT_PRIVATE_KEY_PATH=str(private), JWT_PUBLIC_KEY_PATH=str(public), JWT_ACCESS_TOKEN_TTL='3600s',
               AUTH_MAX_CONCURRENT_LOGINS='1', QUEUE_INTERNAL_SECRET=secret,
               QUEUE_CORE_BASE_URL=config['core_url'], QUEUE_BASE_URL=config['target_url'],
               QUEUE_GLOBAL_CAPACITY='2', QUEUE_POPUP_CAPACITY='2', QUEUE_CALL_BATCH_SIZE='2',
               QUEUE_WORKER_ENABLED='true', QUEUE_WORKER_INTERVAL='1s',
               LT_DB_HOST='127.0.0.1', LT_DB_PORT=str(mysql), LT_DB_NAME='popeye_load', LT_DB_USER='popeye',
               LT_DB_PASSWORD=database_password, LT_REDIS_HOST='127.0.0.1', LT_REDIS_PORT=str(redis),
               LT_PUBLIC_KEY_PATH=str(public), LT_TEST_PASSWORD=secrets.token_urlsafe(20), LT_ALLOW_FIXTURES='1')
    # Both processes run on this same host clock in the local multi-node smoke.
    env['LT_CLOCK_SYNC_VERIFIED'] = '1'
    for name in ('MYSQL_PASSWORD', 'MYSQL_ROOT_PASSWORD'): env[name] = database_password
    try:
        # Passwords are passed by environment name, never on the docker command line.
        containers.append(command(['docker', 'run', '-d', '--name', names[0], '-e', 'MYSQL_DATABASE=popeye_load',
            '-e', 'MYSQL_USER=popeye', '-e', 'MYSQL_PASSWORD', '-e', 'MYSQL_ROOT_PASSWORD',
            '-p', f'127.0.0.1:{mysql}:3306', 'mysql:8.4'], env=env))
        containers.append(command(['docker', 'run', '-d', '--name', names[1], '-p', f'127.0.0.1:{redis}:6379',
                                   'redis:7.4', 'redis-server', '--save', '', '--appendonly', 'no'], env=env))
        import pymysql
        end = time.monotonic() + 150
        while True:
            try:
                db = pymysql.connect(host='127.0.0.1', port=mysql, user='popeye', password=database_password,
                                     database='popeye_load', connect_timeout=2); db.close(); break
            except pymysql.Error:
                if time.monotonic() > end: raise RuntimeError('Disposable MySQL not ready') from None
                time.sleep(1)
        for app, server_port in [('core', core), ('queue', queue)]:
            jar = ROOT.parent / f'{app}-app' / 'build' / 'libs' / f'{app}-app-0.0.1-SNAPSHOT.jar'
            if not jar.exists(): raise RuntimeError('Build both bootJar tasks before smoke')
            log = (directory / f'{app}.log').open('w', encoding='utf-8'); logs.append(log)
            process = subprocess.Popen(['java', '-jar', str(jar), f'--server.port={server_port}'],
                cwd=ROOT.parent, env=env, stdout=log, stderr=subprocess.STDOUT,
                creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
            processes.append(process); ready(f'http://127.0.0.1:{server_port}', process)
        sys.path.insert(0, str(ROOT))
        from lib.infrastructure import request_json
        request_json(config['target_url'] + '/internal/queue/resume', 'POST', {},
                     headers={'X-Internal-Secret': secret})
        tool = [sys.executable, str(ROOT / 'loadtest.py')]
        accounts = directory / 'accounts.json'
        subprocess.run(tool + ['prepare', '--config', str(directory / 'config.json'), '--namespace', run_id.lower(),
                              '--count', '100', '--output', str(accounts)], env=env, check=True)
        output = command(tool + ['plan', '--config', str(directory / 'config.json'), '--accounts', str(accounts),
                                 '--run-id', run_id, '--lead-seconds', '20'], env=env)
        manifest = Path(output); result_dir = manifest.parent
        runners = [subprocess.Popen(tool + ['run', '--plan', str(manifest), '--node-index', str(i), '--k6', args.k6],
                                    env=env, creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0)) for i in range(args.nodes)]
        processes.extend(runners)
        statuses = [p.wait(timeout=120) for p in runners]
        for operation in ('audit', 'report'):
            checked = subprocess.run(tool + [operation, str(result_dir)], env=env)
            statuses.append(checked.returncode)
        subprocess.run(tool + ['retire', str(result_dir)], env=env, check=True)
        if any(statuses): raise RuntimeError('A k6 node failed')
        print(f'Manual real-app smoke PASS: {result_dir}')
    finally:
        for process in reversed(processes):
            if process.poll() is None:
                process.terminate()
                try: process.wait(timeout=15)
                except subprocess.TimeoutExpired: process.kill(); process.wait()
        for log in logs: log.close()
        for cid, name in zip(containers, names):
            # Only delete exact containers this process created, with verified identity.
            actual = command(['docker', 'inspect', '--format', '{{.Name}}', cid])
            if actual != '/' + name: raise RuntimeError('Container identity mismatch; cleanup refused')
            command(['docker', 'rm', '-f', '-v', cid])
        private.unlink(missing_ok=True)
        # Ephemeral smoke tokens and keys are not needed for retained evidence.
        for path in (directory / 'accounts.json', directory / 'public.pem'):
            path.unlink(missing_ok=True)
        shard_dir = ROOT / 'data' / run_id
        for path in shard_dir.glob('node-*.json'): path.unlink()


if __name__ == '__main__': main()
