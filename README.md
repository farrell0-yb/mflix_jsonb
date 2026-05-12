# MFlix atop YugabyteDB + JSONB

![MFlix search results showing movies on YugabyteDB](images/11%20-%20Screen%20shot%201%2C%20result%20of%20movie%20search.png)

A full-stack movie browsing application built from the MongoDB MFlix sample app, adapted to run
against **YugabyteDB** using two interchangeable data paths:

- **MongoDB path** — FerretDB bridges the MongoDB wire protocol to YugabyteDB YSQL, so the
  Spring Boot backend talks to YugabyteDB using standard MongoDB drivers.
- **JSONB path** — queries go directly to YugabyteDB via JDBC, storing documents in native
  PostgreSQL `JSONB` columns.

A toggle in the browser UI switches between the two paths at runtime, making it easy to
compare behavior and performance.

---

## Project Layout

```
├── 20 - sql/                        # YugabyteDB YSQL schema and JSONL data
│   ├── 10 - Create SQL objects.sql
│   ├── 20 - movies.jsonl.gz
│   ├── 21 - comments.jsonl.gz
│   ├── 23 - users.jsonl
│   ├── 24 - theaters.jsonl
│   ├── 31 - embedded_movies.jsonl.orig.gz   # movies with pre-computed embeddings
│   └── 60 - Load all into YB.sh
├── 21 - mql/                        # MongoDB query equivalents and MQL data
│   ├── 20 - movies.json.gz
│   ├── 21 - comments.json.gz
│   ├── 30 - sample_mflix.embedded_movies.json.gz
│   └── 60 - Load all into MDB.sh
├── 40 - MFlix atop YB and JSONB/
│   └── sample-app-java-mflix/
│       ├── server/                  # Spring Boot (Java 21) REST API
│       └── client/                  # Next.js 16 / TypeScript web UI
├── libraries/                       # Python helper scripts (embeddings, DB connection)
├── 60 - Run server side app (wait to settle).sh
├── 61 - Run client side app.sh
├── 70p_testPgVectorNearest.py
└── properties.ini.example           # Copy to properties.ini and fill in your values
```

---

## Prerequisites

| Component | Version |
|---|---|
| YugabyteDB | 2.25 or later |
| FerretDB | 1.x or later (for MongoDB path) |
| Java | 21 or later |
| Node.js | 20 or later |
| Python | 3.10 or later |
| OpenAI API key | Required for vector embeddings |

---

## Setup

### 1. Configure properties.ini

```bash
cp properties.ini.example properties.ini
```

Edit `properties.ini` and fill in:
- `DATABASE_HOST` — hostname of your YugabyteDB node
- `MONGODB_HOST` — hostname of the machine running FerretDB
- `OPENAI_API_KEY` — your OpenAI API key (for embedding generation)

### 2. Load data into YugabyteDB

Decompress the JSONL files, then run the loader:

```bash
cd "20 - sql"
gunzip -k "20 - movies.jsonl.gz" "21 - comments.jsonl.gz" "31 - embedded_movies.jsonl.orig.gz"
bash "60 - Load all into YB.sh"
```

### 3. Load data into MongoDB / FerretDB (optional)

Start FerretDB pointing at your YugabyteDB cluster, then:

```bash
cd "21 - mql"
gunzip -k "20 - movies.json.gz" "21 - comments.json.gz" "30 - sample_mflix.embedded_movies.json.gz"
bash "60 - Load all into MDB.sh"
```

### 4. Start the application

In one terminal, start the Spring Boot server (waits until the server is ready):

```bash
bash "60 - Run server side app (wait to settle).sh"
```

In a second terminal, start the Next.js client:

```bash
bash "61 - Run client side app.sh"
```

Then open a browser at `http://<your-client-host>:5035`.

---

## Features

- **Browse and search movies** from the `sample_mflix` dataset (movies through 2016)
- **Live data-source toggle** — switch between MongoDB API and native JSONB queries in the browser
- **Vector search** — search by plot similarity using OpenAI embeddings stored in YugabyteDB
- **Aggregations** — pre-built analytics views using aggregation pipelines / SQL equivalents

---

## Data Notes

- `30 - embedded_movies.jsonl` (490 MB, with OpenAI embeddings) is excluded from this
  repository. Use `31 - embedded_movies.jsonl.orig.gz` (movies without embeddings) as a
  starting point, then run `libraries/20p_updateEmbedding.py` to generate embeddings.
- The `sample_mflix` dataset contains movies released up to **2016**. Searches for later
  titles return no results.

---

## Source

Based on the MongoDB [sample-app-java-mflix](https://github.com/mongodb/docs-sample-apps)
reference application, adapted for YugabyteDB YSQL and JSONB.
