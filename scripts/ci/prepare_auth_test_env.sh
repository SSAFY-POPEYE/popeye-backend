#!/usr/bin/env bash
set -euo pipefail
umask 077

# Disposable CI inputs only. These values do not define production policy.
auth_dir="$(mktemp -d "${RUNNER_TEMP:?}/popeye-auth-test.XXXXXX")"
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$auth_dir/private.pem"
openssl pkey -in "$auth_dir/private.pem" -pubout -out "$auth_dir/public.pem"
{
  echo "JWT_PRIVATE_KEY_PATH=$auth_dir/private.pem"
  echo "JWT_PUBLIC_KEY_PATH=$auth_dir/public.pem"
  echo "JWT_ACCESS_TOKEN_TTL=120s"
  echo "AUTH_MAX_CONCURRENT_LOGINS=1"
} >> "${GITHUB_ENV:?}"
