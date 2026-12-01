#!/usr/bin/env bash
# Local development and test database: MySQL in Docker (compose.mysql.yaml at the repo root).
set -euo pipefail
cd "$(dirname "$0")/.."

compose() {
  docker compose -f compose.mysql.yaml "$@"
}

usage() {
  cat >&2 <<'USAGE'
Usage: scripts/operon-mysql.sh <command>

  Command  Does
  up       docker compose up -d --wait mysql (creates the database and loads schema and seed data on first run)
  down     docker compose stop mysql (keeps the data)
  reset    docker compose down -v then up (drops the volume: empty database, schema and seed data reloaded)
  mysql    the mysql client on the database, as tailorituser "$@"
  status   docker compose ps mysql
  logs     docker compose logs --tail=100 mysql
USAGE
}

up() {
  compose up -d --wait mysql
}

command="${1:-}"
case "$command" in
  up)
    up
    ;;
  down)
    compose stop mysql
    ;;
  reset)
    compose down -v
    up
    ;;
  mysql)
    shift
    compose exec -e MYSQL_PWD=tailorituser mysql mysql -u tailorituser tailorit "$@"
    ;;
  status)
    compose ps mysql
    ;;
  logs)
    compose logs --tail=100 mysql
    ;;
  *)
    usage
    exit 2
    ;;
esac
