#!/usr/bin/env bash
set -euo pipefail
payroll_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
if [[ "$(uname -s)" == "Darwin" ]]; then
  export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE="${TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE:-/var/run/docker.sock}"
  if [[ -z "${DOCKER_HOST:-}" ]]; then
    export DOCKER_HOST="$(docker context inspect --format '{{.Endpoints.docker.Host}}')"
  fi
fi
if rg -n '\bvar\s+[A-Za-z_][A-Za-z_0-9]*\s*=' "$payroll_root/src" --glob '*.java'; then
  echo 'Explicit Java types are required.' >&2
  exit 1
fi
audit_api_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../obs-audit-service" && pwd)"
mvn -B -ntp -f "$payroll_root/../obs-tls/pom.xml" install -DskipTests
mvn -B -ntp -f "$payroll_root/../obs-messaging-contract/pom.xml" install -DskipTests
mvn -B -ntp -f "$payroll_root/../obs-messaging/pom.xml" install -DskipTests
mvn -B -ntp -f "$audit_api_root/pom.xml" -N install -DskipTests
mvn -B -ntp -f "$audit_api_root/api/pom.xml" install -DskipTests
mvn -B -ntp -f "$payroll_root/pom.xml" verify
