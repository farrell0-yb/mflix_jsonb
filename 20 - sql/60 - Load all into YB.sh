#!/usr/bin/env bash


set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
PROPERTIES_FILE="${ROOT_DIR}/properties.ini"

if [[ ! -f "${PROPERTIES_FILE}" ]]; then
  echo "Missing properties file: ${PROPERTIES_FILE}" >&2
  exit 1
fi

get_property() {
  local key="$1"
  awk -F= -v key="${key}" '
    $0 !~ /^[[:space:]]*#/ && $1 == key {
      sub(/^[^=]*=/, "")
      print
      exit
    }
  ' "${PROPERTIES_FILE}"
}

DATABASE_HOST="$(get_property DATABASE_HOST)"
DATABASE_PORT="$(get_property DATABASE_PORT)"
DATABASE_NAME="$(get_property DATABASE_NAME)"
DATABASE_USER="$(get_property DATABASE_USER)"
DATABASE_PASSWORD="$(get_property DATABASE_PASSWORD)"

SQL_BIN="${YSQLSH:-}"
if [[ -z "${SQL_BIN}" ]]; then
  if command -v ysqlsh >/dev/null 2>&1; then
    SQL_BIN="ysqlsh"
  elif command -v psql >/dev/null 2>&1; then
    SQL_BIN="psql"
  else
    echo "Could not find ysqlsh or psql in PATH." >&2
    exit 1
  fi
fi

export PGPASSWORD="${DATABASE_PASSWORD}"

run_sql() {
  "${SQL_BIN}" \
    --host "${DATABASE_HOST}" \
    --port "${DATABASE_PORT}" \
    --dbname "${DATABASE_NAME}" \
    --username "${DATABASE_USER}" \
    "$@"
}

load_table() {
  local table="$1"
  local data_file="$2"

  echo "Loading ${table} from ${data_file}"
  run_sql --set=ON_ERROR_STOP=1 <<SQL
\\copy ${table}(doc) FROM '${data_file}' WITH (FORMAT csv, DELIMITER E'\\x01', QUOTE E'\\x02', ESCAPE E'\\x02')
SQL
}

#  python3 "${SCRIPT_DIR}/05 - Prepare YB JSONL data.py"

echo "Recreating MFlix tables in ${DATABASE_NAME} on ${DATABASE_HOST}:${DATABASE_PORT}"
run_sql --file "${SCRIPT_DIR}/10 - Create SQL objects.sql"

load_table movies "${SCRIPT_DIR}/20 - movies.jsonl"
load_table comments "${SCRIPT_DIR}/21 - comments.jsonl"
load_table users "${SCRIPT_DIR}/23 - users.jsonl"
load_table theaters "${SCRIPT_DIR}/24 - theaters.jsonl"
load_table sessions "${SCRIPT_DIR}/25 - sessions.jsonl"
load_table embedded_movies "${SCRIPT_DIR}/30 - embedded_movies.jsonl"

echo "Populating embedding column from plot_embedding in doc ..."
run_sql --set=ON_ERROR_STOP=1 <<'SQL'
UPDATE embedded_movies
SET embedding = (
  SELECT array_agg(e::double precision)::vector
  FROM jsonb_array_elements_text(doc -> 'plot_embedding') AS e
)
WHERE doc -> 'plot_embedding' IS NOT NULL
  AND jsonb_array_length(doc -> 'plot_embedding') = 1536;
SQL

echo "Loaded row counts:"
run_sql --set=ON_ERROR_STOP=1 <<'SQL'
SELECT 'movies' AS table_name, count(*) FROM movies
UNION ALL SELECT 'comments', count(*) FROM comments
UNION ALL SELECT 'users', count(*) FROM users
UNION ALL SELECT 'theaters', count(*) FROM theaters
UNION ALL SELECT 'sessions', count(*) FROM sessions
UNION ALL SELECT 'embedded_movies', count(*) FROM embedded_movies
UNION ALL SELECT 'embedded_movies (with embedding)', count(*) FROM embedded_movies WHERE embedding IS NOT NULL
ORDER BY table_name;
SQL
