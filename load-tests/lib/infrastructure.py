"""Explicit test infrastructure connections; credentials never enter manifests."""
import json
import os
import urllib.error
import urllib.request
from pathlib import Path


def required(name):
    value = os.environ.get(name)
    if not value: raise ValueError(f'{name} is required')
    return value


def database():
    import pymysql
    options = dict(host=required('LT_DB_HOST'), port=int(required('LT_DB_PORT')),
                   user=required('LT_DB_USER'), password=required('LT_DB_PASSWORD'),
                   database=required('LT_DB_NAME'), charset='utf8mb4',
                   connect_timeout=5, read_timeout=10, write_timeout=10,
                   cursorclass=pymysql.cursors.DictCursor)
    if os.environ.get('LT_DB_SSL_CA'): options['ssl'] = {'ca': os.environ['LT_DB_SSL_CA']}
    return pymysql.connect(**options)


def redis_connection():
    import redis
    options = dict(host=required('LT_REDIS_HOST'), port=int(required('LT_REDIS_PORT')),
                   db=int(os.environ.get('LT_REDIS_DB', '0')), decode_responses=True,
                   socket_connect_timeout=3, socket_timeout=5)
    for name in ('username', 'password'):
        value = os.environ.get('LT_REDIS_' + name.upper())
        if value: options[name] = value
    if os.environ.get('LT_REDIS_TLS') == '1':
        options['ssl'] = True
        if os.environ.get('LT_REDIS_SSL_CA'): options['ssl_ca_certs'] = os.environ['LT_REDIS_SSL_CA']
    return redis.Redis(**options)


def request_json(url, method='GET', body=None, token=None, headers=None):
    h = {'Content-Type': 'application/json', **(headers or {})}
    if token: h['Authorization'] = 'Bearer ' + token
    req = urllib.request.Request(url, data=json.dumps(body).encode() if body is not None else None,
                                 method=method, headers=h)
    # No automatic redirect of credentials or retry of a failed first request.
    opener = urllib.request.build_opener(NoRedirect)
    try:
        with opener.open(req, timeout=10) as response:
            content = response.read()
            return response.status, json.loads(content) if content else {}
    except urllib.error.HTTPError as e:
        try: code = json.loads(e.read()).get('code', 'HTTP_ERROR')
        except (ValueError, AttributeError): code = 'INVALID_RESPONSE'
        raise ValueError(f'Preparation HTTP {e.code}: {code}') from None


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl): return None


def write_json(path, value, private=False):
    path = Path(path); path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_suffix(path.suffix + '.tmp')
    with temporary.open('w', encoding='utf-8') as f:
        if private: os.chmod(temporary, 0o600)
        json.dump(value, f, ensure_ascii=False, indent=2)
    temporary.replace(path)


def read_json(path):
    return json.loads(Path(path).read_text(encoding='utf-8-sig'))
