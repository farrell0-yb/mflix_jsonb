

\set ON_ERROR_STOP on


CREATE EXTENSION IF NOT EXISTS pgcrypto;
CREATE EXTENSION IF NOT EXISTS vector;

DROP VIEW IF EXISTS comments_with_movies;
DROP TABLE IF EXISTS embedded_movies;
DROP TABLE IF EXISTS sessions;
DROP TABLE IF EXISTS theaters;
DROP TABLE IF EXISTS users;
DROP TABLE IF EXISTS comments;
DROP TABLE IF EXISTS movies;


CREATE TABLE movies (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  doc jsonb NOT NULL,
  mongo_id text GENERATED ALWAYS AS (doc #>> '{_id,$oid}') STORED,
  title text GENERATED ALWAYS AS (doc ->> 'title') STORED,
  year_text text GENERATED ALWAYS AS (COALESCE(doc #>> '{year,$numberInt}', doc ->> 'year')) STORED,
  CONSTRAINT movies_mongo_id_key UNIQUE (mongo_id)
);


CREATE TABLE comments (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  doc jsonb NOT NULL,
  mongo_id text GENERATED ALWAYS AS (doc #>> '{_id,$oid}') STORED,
  movie_mongo_id text GENERATED ALWAYS AS (doc #>> '{movie_id,$oid}') STORED,
  email text GENERATED ALWAYS AS (doc ->> 'email') STORED,
  CONSTRAINT comments_mongo_id_key UNIQUE (mongo_id)
);


CREATE TABLE users (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  doc jsonb NOT NULL,
  mongo_id text GENERATED ALWAYS AS (doc #>> '{_id,$oid}') STORED,
  email text GENERATED ALWAYS AS (doc ->> 'email') STORED,
  CONSTRAINT users_mongo_id_key UNIQUE (mongo_id)
);


CREATE TABLE theaters (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  doc jsonb NOT NULL,
  mongo_id text GENERATED ALWAYS AS (doc #>> '{_id,$oid}') STORED,
  theater_id_text text GENERATED ALWAYS AS (COALESCE(doc #>> '{theaterId,$numberInt}', doc ->> 'theaterId')) STORED,
  CONSTRAINT theaters_mongo_id_key UNIQUE (mongo_id)
);


CREATE TABLE sessions (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  doc jsonb NOT NULL,
  mongo_id text GENERATED ALWAYS AS (doc #>> '{_id,$oid}') STORED,
  user_id text GENERATED ALWAYS AS (doc ->> 'user_id') STORED
);


CREATE TABLE embedded_movies (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  doc jsonb NOT NULL,
  mongo_id text GENERATED ALWAYS AS (doc #>> '{_id,$oid}') STORED,
  title text GENERATED ALWAYS AS (doc ->> 'title') STORED,
  year_text text GENERATED ALWAYS AS ((doc ->> 'year')) STORED,
  embedding vector(1536)
);


-- ── movies indexes ──────────────────────────────────────────────────

CREATE INDEX movies_title_idx ON movies (lower(title));
CREATE INDEX movies_year_text_idx ON movies (year_text);

-- JSONB imdb.rating — used for filtering and sorting by rating
CREATE INDEX movies_imdb_rating_idx
    ON movies (((doc -> 'imdb' ->> 'rating')::double precision))
    WHERE doc -> 'imdb' ->> 'rating' ~ '^[0-9]';

-- GIN index on genres array — used for genre filtering and distinct genre listing
CREATE INDEX movies_genres_gin_idx ON movies USING GIN ((doc -> 'genres'));

-- GIN index on directors array — used for directors aggregation and search
CREATE INDEX movies_directors_gin_idx ON movies USING GIN ((doc -> 'directors'));

-- GIN index on cast array — used for cast search
CREATE INDEX movies_cast_gin_idx ON movies USING GIN ((doc -> 'cast'));

-- GIN index on writers array — used for writers search
CREATE INDEX movies_writers_gin_idx ON movies USING GIN ((doc -> 'writers'));

-- ── comments indexes ───────────────────────────────────────────────

CREATE INDEX comments_movie_mongo_id_idx ON comments (movie_mongo_id);
CREATE INDEX comments_email_idx ON comments (lower(email));

-- comment date — used for ORDER BY in the recent-comments aggregation
CREATE INDEX comments_date_idx ON comments ((doc ->> 'date'));

-- ── users indexes ──────────────────────────────────────────────────

CREATE INDEX users_email_idx ON users (lower(email));

-- ── theaters indexes ───────────────────────────────────────────────

CREATE INDEX theaters_theater_id_text_idx ON theaters (theater_id_text);

-- ── embedded_movies indexes ────────────────────────────────────────

CREATE INDEX embedded_movies_title_idx ON embedded_movies (lower(title));

-- HNSW index for cosine vector search on plot embeddings (1536-dim, OpenAI ada-002)
CREATE INDEX embedded_movies_embedding_idx
    ON embedded_movies USING ybhnsw (embedding vector_cosine_ops);


CREATE VIEW comments_with_movies AS
SELECT
  c.id AS comment_uuid,
  m.id AS movie_uuid,
  c.doc AS comment_doc,
  m.doc AS movie_doc
FROM comments c
JOIN movies m
  ON m.mongo_id = c.movie_mongo_id;




