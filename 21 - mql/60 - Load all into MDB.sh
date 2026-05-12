#!/usr/bin/bash
#
# Load all mflix JSON data files into MongoDB via mongosh.
# Settings are read from ../properties.ini.
#

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
source "${SCRIPT_DIR}/../properties.ini"

HOST=${MONGODB_HOST}
PORT=${MONGODB_PORT}
DB=${MONGODB_NAME}
MONGOSH_BIN=${MONGOSH}

set -e

echo "Loading collections into ${DB} on ${HOST}:${PORT} ..."

${MONGOSH_BIN} --quiet --host ${HOST} --port ${PORT} ${DB} --eval "
const fs    = require('fs');
const dir   = '${SCRIPT_DIR}';
const BATCH = 1000;

const files = [
  { file: '20 - movies.json',                         collection: 'movies',          jsonArray: false },
  { file: '21 - comments.json',                       collection: 'comments',        jsonArray: false },
  { file: '23 - users.json',                          collection: 'users',           jsonArray: false },
  { file: '24 - theaters.json',                       collection: 'theaters',        jsonArray: false },
  { file: '25 - sessions.json',                       collection: 'sessions',        jsonArray: false },
  { file: '30 - sample_mflix.embedded_movies.json',    collection: 'embedded_movies', jsonArray: true  }
];

for (const spec of files) {
  const path = dir + '/' + spec.file;
  print('  ' + spec.collection + ' ... ');

  db.getCollection(spec.collection).drop();

  const raw = fs.readFileSync(path, 'utf8');
  let docs;

  if (spec.jsonArray) {
    docs = EJSON.parse(raw);
  } else {
    docs = raw.trim().split('\\n').map(line => EJSON.parse(line));
  }

  // Insert in batches
  let total = 0;
  for (let i = 0; i < docs.length; i += BATCH) {
    const batch = docs.slice(i, i + BATCH);
    db.getCollection(spec.collection).insertMany(batch, { ordered: false });
    total += batch.length;
  }

  print('    loaded ' + total + ' documents');
}

print('Done.');
"

echo "All collections loaded into ${DB}."
