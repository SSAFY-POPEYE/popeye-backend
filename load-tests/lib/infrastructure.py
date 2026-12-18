"""Explicit test infrastructure connections; credentials never enter manifests."""
import json
import os
import re
import subprocess
import tempfile
import urllib.error
import urllib.request
from functools import lru_cache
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


@lru_cache(maxsize=1)
def _current_user_sid():
    try:
        output = subprocess.check_output(['whoami.exe', '/user', '/fo', 'csv', '/nh'],
            stderr=subprocess.PIPE, creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        matches = re.findall(rb'S-1-(?:[0-9]+-)*[0-9]+', output)
        if len(matches) != 1: raise OSError('Cannot identify the current Windows user')
        return matches[0].decode('ascii')
    except (OSError, subprocess.CalledProcessError):
        raise OSError('Cannot identify the Windows user; private data was not written') from None


def _windows_private_file(path):
    sid = _current_user_sid()
    if not re.fullmatch(r'S-1-(?:[0-9]+-)*[0-9]+', sid):
        raise OSError('Invalid Windows user SID; private data was not written')
    try:
        subprocess.run(['icacls.exe', str(path), '/inheritance:r', '/grant:r', '*' + sid + ':(F)'],
                       check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                       creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
    except (OSError, subprocess.CalledProcessError):
        raise OSError('Cannot restrict Windows file ACL; private data was not written') from None


def _protect_private_file(path):
    if os.name == 'nt': _windows_private_file(path)
    else: os.chmod(path, 0o600)


def write_json(path, value, private=False):
    path = Path(path); path.parent.mkdir(parents=True, exist_ok=True)
    temporary = None
    try:
        with tempfile.NamedTemporaryFile(mode='w', encoding='utf-8', dir=path.parent,
                prefix='.' + path.name + '.', suffix='.tmp', delete=False) as f:
            temporary = Path(f.name)
            # Protect the new, empty file before writing any credential. The same-volume
            # atomic rename retains its ACL, even when replacing an existing output.
            if private: _protect_private_file(temporary)
            json.dump(value, f, ensure_ascii=False, indent=2)
        temporary.replace(path)
    except BaseException:
        if temporary is not None: temporary.unlink(missing_ok=True)
        raise


def read_json(path):
    return json.loads(Path(path).read_text(encoding='utf-8-sig'))
