package com.mongodb.samplemflix.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.client.result.DeleteResult;
import com.mongodb.client.result.UpdateResult;
import com.mongodb.samplemflix.config.DataTargetContext;
import com.mongodb.samplemflix.exception.DatabaseOperationException;
import com.mongodb.samplemflix.exception.ResourceNotFoundException;
import com.mongodb.samplemflix.exception.ServiceUnavailableException;
import com.mongodb.samplemflix.exception.ValidationException;
import com.mongodb.samplemflix.exception.VoyageAPIException;
import com.mongodb.samplemflix.exception.VoyageAuthException;
import com.mongodb.samplemflix.model.Movie;
import com.mongodb.samplemflix.model.dto.*;
import com.mongodb.samplemflix.repository.MovieRepository;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.bson.BsonValue;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.aggregation.Aggregation;
import org.springframework.data.mongodb.core.aggregation.AggregationResults;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.TextCriteria;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Service layer for movie business logic using Spring Data MongoDB.
 *
 * <p>This service handles:
 * <pre>
 * - Business logic and validation
 * - Query construction using Spring Data MongoDB Query API
 * - Data transformation between DTOs and entities
 * - Error handling and exception throwing
 * </pre>
 * Uses both:
 * <pre>
 * - MovieRepository (Spring Data) for simple CRUD operations
 * - MongoTemplate for complex queries and batch operations
 * </pre>
 */
@Service
public class MovieServiceImpl implements MovieService {

    private final MovieRepository movieRepository;
    private final MongoTemplate mongoTemplate;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate yugabyteJdbcTemplate;
    private final DataTargetContext dataTargetContext;
    private final YugabyteMovieMapper yugabyteMovieMapper;

    @Value("${voyage.api.key:#{null}}")
    private String voyageApiKey;

    @Value("${openai.api.key:#{null}}")
    private String openaiApiKey;

    @Value("${openai.embedding.model:text-embedding-ada-002}")
    private String openaiEmbeddingModel;

    public MovieServiceImpl(MovieRepository movieRepository,
                            MongoTemplate mongoTemplate,
                            ObjectMapper objectMapper,
                            JdbcTemplate yugabyteJdbcTemplate,
                            DataTargetContext dataTargetContext,
                            YugabyteMovieMapper yugabyteMovieMapper) {
        this.movieRepository = movieRepository;
        this.mongoTemplate = mongoTemplate;
        this.objectMapper = objectMapper;
        this.yugabyteJdbcTemplate = yugabyteJdbcTemplate;
        this.dataTargetContext = dataTargetContext;
        this.yugabyteMovieMapper = yugabyteMovieMapper;
    }

    @Override
    public List<Movie> getAllMovies(MovieSearchQuery query) {
        // MMM - SQL path (YugabyteDB); MQL path follows below
        if (dataTargetContext.isYugabyteDB()) {
            int limit = Math.clamp(query.limit() != null ? query.limit() : 20, 1, 100);
            int skip = Math.max(query.skip() != null ? query.skip() : 0, 0);

            StringBuilder sql = new StringBuilder("SELECT doc FROM movies WHERE 1=1");
            List<Object> params = new ArrayList<>();

            // Text search — ILIKE on title and plot
            if (query.q() != null && !query.q().trim().isEmpty()) {
                String pattern = "%" + query.q().trim().toLowerCase() + "%";
                sql.append(" AND (lower(title) LIKE ? OR lower(doc->>'plot') LIKE ?)");
                params.add(pattern);
                params.add(pattern);
            }

            // Genre filter (case-insensitive partial match inside JSONB array)
            if (query.genre() != null && !query.genre().trim().isEmpty()) {
                sql.append(" AND EXISTS (SELECT 1 FROM jsonb_array_elements_text(doc->'genres') g WHERE g ILIKE ?)");
                params.add("%" + query.genre().trim() + "%");
            }

            // Year filter
            if (query.year() != null) {
                sql.append(" AND year_text = ?");
                params.add(String.valueOf(query.year()));
            }

            // Rating range filter
            if (query.minRating() != null) {
                sql.append(" AND (doc->'imdb'->>'rating')::double precision >= ?");
                params.add(query.minRating());
            }
            if (query.maxRating() != null) {
                sql.append(" AND (doc->'imdb'->>'rating')::double precision <= ?");
                params.add(query.maxRating());
            }

            // Sort
            String sortBy = query.sortBy() != null && !query.sortBy().trim().isEmpty() ? query.sortBy() : "title";
            String dir = "desc".equalsIgnoreCase(query.sortOrder()) ? "DESC" : "ASC";
            switch (sortBy) {
                case "year" -> sql.append(" ORDER BY year_text ").append(dir);
                case "imdb.rating" -> sql.append(" ORDER BY (doc->'imdb'->>'rating')::double precision ").append(dir).append(" NULLS LAST");
                default -> sql.append(" ORDER BY lower(title) ").append(dir);
            }

            sql.append(" LIMIT ? OFFSET ?");
            params.add(limit);
            params.add(skip);

            List<String> docs = yugabyteJdbcTemplate.queryForList(sql.toString(), params.toArray(), String.class);
            return docs.stream().map(yugabyteMovieMapper::docToMovie).collect(Collectors.toList());
        }

        Query mongoQuery = buildQuery(query);

        int limit = Math.clamp(query.limit() != null ? query.limit() : 20, 1, 100);
        int skip = Math.max(query.skip() != null ? query.skip() : 0, 0);

        mongoQuery.skip(skip).limit(limit);
        mongoQuery.with(buildSort(query.sortBy(), query.sortOrder()));

        return mongoTemplate.find(mongoQuery, Movie.class);
    }

    @Override
    public List<String> getDistinctGenres() {
        // MMM - SQL path (YugabyteDB); MQL path follows below
        if (dataTargetContext.isYugabyteDB()) {
            return yugabyteJdbcTemplate.queryForList(
                    "SELECT DISTINCT g FROM movies, jsonb_array_elements_text(doc->'genres') AS g "
                    + "WHERE g IS NOT NULL AND g <> '' ORDER BY g",
                    String.class
            );
        }

        // Use MongoTemplate's findDistinct to get all unique values from the genres array field
        // MongoDB automatically flattens array fields when using distinct()
        List<String> genres = mongoTemplate.findDistinct(
                new Query(),
                Movie.Fields.GENRES,
                Movie.class,
                String.class
        );

        // Filter out null/empty values and sort alphabetically
        return genres.stream()
                .filter(genre -> genre != null && !genre.isEmpty())
                .sorted(String::compareTo)
                .collect(Collectors.toList());
    }

    @Override
    public Movie getMovieById(String id) {
        if (!ObjectId.isValid(id)) {
            throw new ValidationException("Invalid movie ID format");
        }

        // MMM - SQL path (YugabyteDB); MQL path follows below
        if (dataTargetContext.isYugabyteDB()) {
            List<String> docs = yugabyteJdbcTemplate.queryForList(
                    "SELECT doc FROM movies WHERE mongo_id = ?", String.class, id);
            if (docs.isEmpty()) {
                throw new ResourceNotFoundException("Movie not found");
            }
            return yugabyteMovieMapper.docToMovie(docs.get(0));
        }

        return movieRepository.findById(new ObjectId(id))
                .orElseThrow(() -> new ResourceNotFoundException("Movie not found"));
    }

    @Override
    public Movie createMovie(CreateMovieRequest request) {
        if (request.title() == null || request.title().trim().isEmpty()) {
            throw new ValidationException("Title is required");
        }

        // MMM - SQL path (YugabyteDB); MQL path follows below
        if (dataTargetContext.isYugabyteDB()) {
            String jsonDoc = yugabyteMovieMapper.movieToDoc(request);
            yugabyteJdbcTemplate.update("INSERT INTO movies (doc) VALUES (?::jsonb)", jsonDoc);
            return yugabyteMovieMapper.docToMovie(jsonDoc);
        }

        Movie movie = Movie.builder()
                .title(request.title())
                .year(request.year())
                .plot(request.plot())
                .fullplot(request.fullplot())
                .genres(request.genres())
                .directors(request.directors())
                .writers(request.writers())
                .cast(request.cast())
                .countries(request.countries())
                .languages(request.languages())
                .rated(request.rated())
                .runtime(request.runtime())
                .poster(request.poster())
                .build();

        // Spring Data MongoDB's save() method inserts or updates
        return movieRepository.save(movie);
    }

    @Override
    public BatchInsertResponse createMoviesBatch(List<CreateMovieRequest> requests) {
        if (requests == null || requests.isEmpty()) {
            throw new ValidationException("Request body must be a non-empty array of movie objects");
        }

        for (int i = 0; i < requests.size(); i++) {
            CreateMovieRequest request = requests.get(i);
            if (request.title() == null || request.title().trim().isEmpty()) {
                throw new ValidationException("Movie at index " + i + ": Title is required");
            }
        }

        // MMM - SQL path (YugabyteDB); MQL path follows below
        if (dataTargetContext.isYugabyteDB()) {
            List<BsonValue> insertedIds = new ArrayList<>();
            for (CreateMovieRequest request : requests) {
                String jsonDoc = yugabyteMovieMapper.movieToDoc(request);
                yugabyteJdbcTemplate.update("INSERT INTO movies (doc) VALUES (?::jsonb)", jsonDoc);
                String mongoId = yugabyteMovieMapper.extractMongoId(jsonDoc);
                if (mongoId != null && ObjectId.isValid(mongoId)) {
                    insertedIds.add(new org.bson.BsonObjectId(new ObjectId(mongoId)));
                }
            }
            return new BatchInsertResponse(requests.size(), insertedIds);
        }

        List<Movie> movies = requests.stream()
                .map(request -> Movie.builder()
                        .title(request.title())
                        .year(request.year())
                        .plot(request.plot())
                        .fullplot(request.fullplot())
                        .genres(request.genres())
                        .directors(request.directors())
                        .writers(request.writers())
                        .cast(request.cast())
                        .countries(request.countries())
                        .languages(request.languages())
                        .rated(request.rated())
                        .runtime(request.runtime())
                        .poster(request.poster())
                        .build())
                .toList();

        // Spring Data MongoDB's saveAll() method for batch insert
        List<Movie> savedMovies = movieRepository.saveAll(movies);

        // Extract IDs from saved movies
        Collection<BsonValue> insertedIds = savedMovies.stream()
                .map(movie -> new org.bson.BsonObjectId(movie.getId()))
                .collect(Collectors.toList());

        return new BatchInsertResponse(
                savedMovies.size(),
                insertedIds
        );
    }

    @Override
    public Movie updateMovie(String id, UpdateMovieRequest request) {
        if (!ObjectId.isValid(id)) {
            throw new ValidationException("Invalid movie ID format");
        }

        if (request == null || isUpdateRequestEmpty(request)) {
            throw new ValidationException("No update data provided");
        }

        // MMM - SQL path (YugabyteDB); MQL path follows below
        if (dataTargetContext.isYugabyteDB()) {
            // Fetch existing doc
            List<String> docs = yugabyteJdbcTemplate.queryForList(
                    "SELECT doc FROM movies WHERE mongo_id = ?", String.class, id);
            if (docs.isEmpty()) {
                throw new ResourceNotFoundException("Movie not found");
            }
            String updatedDoc = yugabyteMovieMapper.applyUpdates(docs.get(0), request);
            yugabyteJdbcTemplate.update(
                    "UPDATE movies SET doc = ?::jsonb WHERE mongo_id = ?", updatedDoc, id);
            return yugabyteMovieMapper.docToMovie(updatedDoc);
        }

        ObjectId objectId = new ObjectId(id);

        // Build Spring Data MongoDB Update object
        Update update = buildUpdate(request);

        // Use MongoTemplate for update operation
        Query query = new Query(Criteria.where("_id").is(objectId));
        UpdateResult result = mongoTemplate.updateFirst(query, update, Movie.class);

        if (result.getMatchedCount() == 0) {
            throw new ResourceNotFoundException("Movie not found");
        }

        return movieRepository.findById(objectId)
                .orElseThrow(() -> new DatabaseOperationException("Failed to retrieve updated movie"));
    }

    @Override
    public BatchUpdateResponse updateMoviesBatch(Document filter, Document update) {
        if (filter == null || update == null) {
            throw new ValidationException("Both filter and update objects are required");
        }

        if (update.isEmpty()) {
            throw new ValidationException("Update object cannot be empty");
        }

        // MMM - SQL path (YugabyteDB); MQL path follows below
        if (dataTargetContext.isYugabyteDB()) {
            // Build a JSONB patch from the update fields
            try {
                String patchJson = objectMapper.writeValueAsString(update);

                // Build WHERE clause from filter
                StringBuilder sql = new StringBuilder("UPDATE movies SET doc = doc || ?::jsonb WHERE 1=1");
                List<Object> params = new ArrayList<>();
                params.add(patchJson);

                buildYugabyteFilterClause(filter, sql, params);

                // Count matching rows first
                StringBuilder countSql = new StringBuilder("SELECT COUNT(*) FROM movies WHERE 1=1");
                List<Object> countParams = new ArrayList<>();
                buildYugabyteFilterClause(filter, countSql, countParams);
                Long matched = yugabyteJdbcTemplate.queryForObject(countSql.toString(), Long.class, countParams.toArray());

                int modified = yugabyteJdbcTemplate.update(sql.toString(), params.toArray());
                return new BatchUpdateResponse(
                        matched != null ? matched : 0L,
                        (long) modified
                );
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                throw new DatabaseOperationException("Failed to serialize update data: " + e.getMessage());
            }
        }

        // Convert Document filter to Spring Data Query
        Query query = new Query();
        filter.forEach((key, value) -> {
            Criteria criteria = buildCriteriaFromValue(key, value);
            query.addCriteria(criteria);
        });

        // Convert Document update to Spring Data Update
        Update mongoUpdate = new Update();
        update.forEach(mongoUpdate::set);

        UpdateResult result = mongoTemplate.updateMulti(query, mongoUpdate, Movie.class);

        return new BatchUpdateResponse(
                result.getMatchedCount(),
                result.getModifiedCount()
        );
    }

    @Override
    public DeleteResponse deleteMovie(String id) {
        if (!ObjectId.isValid(id)) {
            throw new ValidationException("Invalid movie ID format");
        }

        // MMM - SQL path (YugabyteDB); MQL path follows below
        if (dataTargetContext.isYugabyteDB()) {
            int deleted = yugabyteJdbcTemplate.update("DELETE FROM movies WHERE mongo_id = ?", id);
            if (deleted == 0) {
                throw new ResourceNotFoundException("Movie not found");
            }
            return new DeleteResponse((long) deleted);
        }

        ObjectId objectId = new ObjectId(id);

        // Check if movie exists before deleting
        if (!movieRepository.existsById(objectId)) {
            throw new ResourceNotFoundException("Movie not found");
        }

        movieRepository.deleteById(objectId);

        return new DeleteResponse(1L);
    }

    @Override
    public DeleteResponse deleteMoviesBatch(Document filter) {
        if (filter == null || filter.isEmpty()) {
            throw new ValidationException("Filter object is required and cannot be empty. This prevents accidental deletion of all documents.");
        }

        // MMM - SQL path (YugabyteDB); MQL path follows below
        if (dataTargetContext.isYugabyteDB()) {
            StringBuilder sql = new StringBuilder("DELETE FROM movies WHERE 1=1");
            List<Object> params = new ArrayList<>();
            buildYugabyteFilterClause(filter, sql, params);
            int deleted = yugabyteJdbcTemplate.update(sql.toString(), params.toArray());
            return new DeleteResponse((long) deleted);
        }

        // Convert Document filter to Spring Data Query
        Query query = new Query();
        filter.forEach((key, value) -> {
            Criteria criteria = buildCriteriaFromValue(key, value);
            query.addCriteria(criteria);
        });

        DeleteResult result = mongoTemplate.remove(query, Movie.class);

        return new DeleteResponse(result.getDeletedCount());
    }

    @Override
    public Movie findAndDeleteMovie(String id) {
        if (!ObjectId.isValid(id)) {
            throw new ValidationException("Invalid movie ID format");
        }

        // MMM - SQL path (YugabyteDB); MQL path follows below
        if (dataTargetContext.isYugabyteDB()) {
            // DELETE ... RETURNING doc — atomic find-and-delete
            List<String> docs = yugabyteJdbcTemplate.queryForList(
                    "DELETE FROM movies WHERE mongo_id = ? RETURNING doc", String.class, id);
            if (docs.isEmpty()) {
                throw new ResourceNotFoundException("Movie not found");
            }
            return yugabyteMovieMapper.docToMovie(docs.get(0));
        }

        ObjectId objectId = new ObjectId(id);
        Query query = new Query(Criteria.where("_id").is(objectId));

        Movie movie = mongoTemplate.findAndRemove(query, Movie.class);

        if (movie == null) {
            throw new ResourceNotFoundException("Movie not found");
        }

        return movie;
    }

    /**
     * Builds a Spring Data MongoDB Query from the search parameters.
     */
    private Query buildQuery(MovieSearchQuery query) {
        Query mongoQuery = new Query();

        // Text search
        if (query.q() != null && !query.q().trim().isEmpty()) {
            TextCriteria textCriteria = TextCriteria.forDefaultLanguage().matching(query.q());
            mongoQuery.addCriteria(textCriteria);
        }

        // Genre filter (case-insensitive regex)
        if (query.genre() != null && !query.genre().trim().isEmpty()) {
            mongoQuery.addCriteria(Criteria.where(Movie.Fields.GENRES)
                    .regex(Pattern.compile(query.genre(), Pattern.CASE_INSENSITIVE)));
        }

        // Year filter
        if (query.year() != null) {
            mongoQuery.addCriteria(Criteria.where(Movie.Fields.YEAR).is(query.year()));
        }

        // Rating range filter
        if (query.minRating() != null || query.maxRating() != null) {
            Criteria ratingCriteria = Criteria.where(Movie.Fields.IMDB_RATING);
            if (query.minRating() != null) {
                ratingCriteria = ratingCriteria.gte(query.minRating());
            }
            if (query.maxRating() != null) {
                ratingCriteria = ratingCriteria.lte(query.maxRating());
            }
            mongoQuery.addCriteria(ratingCriteria);
        }

        return mongoQuery;
    }

    /**
     * Builds a Spring Data Sort object from sort parameters.
     */
    private Sort buildSort(String sortBy, String sortOrder) {
        String field = sortBy != null && !sortBy.trim().isEmpty() ? sortBy : Movie.Fields.TITLE;
        Sort.Direction direction = "desc".equalsIgnoreCase(sortOrder) ? Sort.Direction.DESC : Sort.Direction.ASC;
        return Sort.by(direction, field);
    }

    /**
     * Checks if the update request has any non-null fields.
     */
    private boolean isUpdateRequestEmpty(UpdateMovieRequest request) {
        @SuppressWarnings("unchecked")
        Map<String, Object> requestMap = objectMapper.convertValue(request, Map.class);
        return requestMap.values().stream().allMatch(java.util.Objects::isNull);
    }

    /**
     * Builds a Spring Data MongoDB Update object from the update request.
     */
    private Update buildUpdate(UpdateMovieRequest request) {
        @SuppressWarnings("unchecked")
        Map<String, Object> requestMap = objectMapper.convertValue(request, Map.class);

        Update update = new Update();
        requestMap.forEach((key, value) -> {
            if (value != null) {
                update.set(key, value);
            }
        });

        return update;
    }

    // Aggregation methods for reporting

    @Override
    public List<MovieWithCommentsResult> getMoviesWithMostRecentComments(Integer limit, String movieId) {
        int resultLimit = Math.clamp(limit != null ? limit : 10, 1, 50);

        // MMM - SQL path (YugabyteDB); MQL path follows below
        if (dataTargetContext.isYugabyteDB()) {
            if (movieId != null && !movieId.trim().isEmpty() && !ObjectId.isValid(movieId)) {
                throw new ValidationException("Invalid movie ID format");
            }

            StringBuilder sql = new StringBuilder(
                    "SELECT m.mongo_id, "
                    + "  m.doc->>'title' AS title, "
                    + "  CASE WHEN m.year_text ~ '^[0-9]+$' THEN m.year_text::int ELSE NULL END AS year, "
                    + "  m.doc->>'plot' AS plot, "
                    + "  m.doc->>'poster' AS poster, "
                    + "  m.doc->'genres' AS genres, "
                    + "  CASE WHEN m.doc->'imdb'->>'rating' ~ '^[0-9]' THEN (m.doc->'imdb'->>'rating')::double precision ELSE NULL END AS imdb_rating, "
                    + "  COUNT(c.id) AS total_comments, "
                    + "  MAX(c.doc->>'date') AS most_recent_comment_date, "
                    + "  json_agg(json_build_object("
                    + "    'id', c.mongo_id, "
                    + "    'name', c.doc->>'name', "
                    + "    'email', c.doc->>'email', "
                    + "    'text', c.doc->>'text', "
                    + "    'date', c.doc->>'date'"
                    + "  ) ORDER BY c.doc->>'date' DESC) AS recent_comments "
                    + "FROM comments c "
                    + "JOIN movies m ON m.mongo_id = c.movie_mongo_id "
                    + "WHERE m.year_text ~ '^[0-9]+$' "
            );
            List<Object> params = new ArrayList<>();

            if (movieId != null && !movieId.trim().isEmpty()) {
                sql.append("AND c.movie_mongo_id = ? ");
                params.add(movieId);
            }

            sql.append("GROUP BY m.mongo_id, m.doc, m.year_text ");
            sql.append("ORDER BY MAX(c.doc->>'date') DESC ");
            sql.append("LIMIT ?");
            params.add(resultLimit);

            return yugabyteJdbcTemplate.query(sql.toString(), params.toArray(), (rs, rowNum) -> {
                // Parse genres from JSONB array
                List<String> genres = new ArrayList<>();
                String genresJson = rs.getString("genres");
                if (genresJson != null) {
                    try {
                        JsonNode genresNode = objectMapper.readTree(genresJson);
                        if (genresNode.isArray()) {
                            for (JsonNode g : genresNode) {
                                genres.add(g.asText());
                            }
                        }
                    } catch (Exception ignored) {}
                }

                // Parse recent comments (take first 5)
                List<MovieWithCommentsResult.CommentInfo> comments = new ArrayList<>();
                String commentsJson = rs.getString("recent_comments");
                if (commentsJson != null) {
                    try {
                        JsonNode commentsNode = objectMapper.readTree(commentsJson);
                        if (commentsNode.isArray()) {
                            int count = 0;
                            for (JsonNode c : commentsNode) {
                                if (count >= 5) break;
                                Instant commentDate = null;
                                String dateStr = c.path("date").asText(null);
                                if (dateStr != null) {
                                    try { commentDate = Instant.parse(dateStr); } catch (Exception ignored) {}
                                }
                                comments.add(MovieWithCommentsResult.CommentInfo.builder()
                                        .id(c.path("id").asText(null))
                                        .name(c.path("name").asText(null))
                                        .email(c.path("email").asText(null))
                                        .text(c.path("text").asText(null))
                                        .date(commentDate)
                                        .build());
                                count++;
                            }
                        }
                    } catch (Exception ignored) {}
                }

                Instant mostRecentDate = null;
                String mrd = rs.getString("most_recent_comment_date");
                if (mrd != null) {
                    try { mostRecentDate = Instant.parse(mrd); } catch (Exception ignored) {}
                }

                return MovieWithCommentsResult.builder()
                        ._id(rs.getString("mongo_id"))
                        .title(rs.getString("title"))
                        .year(rs.getObject("year") != null ? rs.getInt("year") : null)
                        .plot(rs.getString("plot"))
                        .poster(rs.getString("poster"))
                        .genres(genres)
                        .imdbRating(rs.getObject("imdb_rating") != null ? rs.getDouble("imdb_rating") : null)
                        .recentComments(comments)
                        .totalComments(rs.getInt("total_comments"))
                        .mostRecentCommentDate(mostRecentDate)
                        .build();
            });
        }

        List<Document> pipeline = new ArrayList<>();

        if (movieId != null && !movieId.trim().isEmpty()) {
            if (!ObjectId.isValid(movieId)) {
                throw new ValidationException("Invalid movie ID format");
            }
            pipeline.add(new Document("$match", new Document("movie_id", new ObjectId(movieId))));
        }

        pipeline.add(new Document("$sort", new Document("date", -1)));
        pipeline.add(new Document("$group", new Document("_id", "$movie_id")
                .append("recentComments", new Document("$push", "$$ROOT"))
                .append("totalComments", new Document("$sum", 1))
                .append("mostRecentCommentDate", new Document("$first", "$date"))));
        pipeline.add(new Document("$sort", new Document("mostRecentCommentDate", -1)));
        pipeline.add(new Document("$limit", resultLimit));
        pipeline.add(new Document("$lookup", new Document("from", "movies")
                .append("localField", "_id")
                .append("foreignField", "_id")
                .append("as", "movie")));
        pipeline.add(new Document("$unwind", "$movie"));
        pipeline.add(new Document("$match", new Document("movie.year", new Document("$type", "int"))));
        pipeline.add(new Document("$project", new Document("_id", "$movie._id")
                .append("title", "$movie.title")
                .append("year", "$movie.year")
                .append("plot", "$movie.plot")
                .append("poster", "$movie.poster")
                .append("genres", "$movie.genres")
                .append("imdbRating", "$movie.imdb.rating")
                .append("recentComments", new Document("$slice", List.of("$recentComments", 5)))
                .append("totalComments", 1)
                .append("mostRecentCommentDate", 1)));

        List<Document> results = mongoTemplate.getCollection("comments")
                .aggregate(pipeline)
                .into(new ArrayList<>());

        return results.stream()
                .map(this::mapToMovieWithCommentsResult)
                .collect(Collectors.toList());
    }

    @Override
    public List<MoviesByYearResult> getMoviesByYearWithStats() {
        // MMM - SQL path (YugabyteDB); MQL path follows below
        if (dataTargetContext.isYugabyteDB()) {
            String sql =
                    "SELECT year_text::int AS year, "
                    + "  COUNT(*) AS movie_count, "
                    + "  ROUND(AVG(CASE WHEN doc->'imdb'->>'rating' ~ '^[0-9]' THEN (doc->'imdb'->>'rating')::double precision END)::numeric, 2) AS average_rating, "
                    + "  MAX(CASE WHEN doc->'imdb'->>'rating' ~ '^[0-9]' THEN (doc->'imdb'->>'rating')::double precision END) AS highest_rating, "
                    + "  MIN(CASE WHEN doc->'imdb'->>'rating' ~ '^[0-9]' THEN (doc->'imdb'->>'rating')::double precision END) AS lowest_rating, "
                    + "  COALESCE(SUM(CASE WHEN doc->'imdb'->>'votes' ~ '^[0-9]+$' THEN (doc->'imdb'->>'votes')::bigint END), 0) AS total_votes "
                    + "FROM movies "
                    + "WHERE year_text ~ '^[0-9]+$' "
                    + "GROUP BY year_text::int "
                    + "ORDER BY year DESC";

            return yugabyteJdbcTemplate.query(sql, (rs, rowNum) ->
                    MoviesByYearResult.builder()
                            .year(rs.getInt("year"))
                            .movieCount(rs.getInt("movie_count"))
                            .averageRating(rs.getObject("average_rating") != null ? rs.getDouble("average_rating") : null)
                            .highestRating(rs.getObject("highest_rating") != null ? rs.getDouble("highest_rating") : null)
                            .lowestRating(rs.getObject("lowest_rating") != null ? rs.getDouble("lowest_rating") : null)
                            .totalVotes(rs.getLong("total_votes"))
                            .build()
            );
        }

        // Build aggregation pipeline
        // This demonstrates $group with statistical operators and $project for data shaping
        Aggregation aggregation = Aggregation.newAggregation(
                // STAGE 1: Match movies with valid year data
                Aggregation.match(
                        Criteria.where(Movie.Fields.YEAR).type(16)
                ),

                // STAGE 2: Group by year and calculate statistics
                Aggregation.group(Movie.Fields.YEAR)
                        .count().as("movieCount")
                        .avg(Movie.Fields.IMDB_RATING).as("averageRating")
                        .max(Movie.Fields.IMDB_RATING).as("highestRating")
                        .min(Movie.Fields.IMDB_RATING).as("lowestRating")
                        .sum("imdb.votes").as("totalVotes"),

                // STAGE 3: Project final output with renamed fields
                Aggregation.project()
                        .and("_id").as("year")
                        .and("movieCount").as("movieCount")
                        .and("averageRating").as("averageRating")
                        .and("highestRating").as("highestRating")
                        .and("lowestRating").as("lowestRating")
                        .and("totalVotes").as("totalVotes")
                        .andExclude("_id"),

                // STAGE 4: Sort by year (descending)
                Aggregation.sort(Sort.Direction.DESC, "year")
        );

        AggregationResults<MoviesByYearResult> results = mongoTemplate.aggregate(
                aggregation, "movies", MoviesByYearResult.class);

        // Round average rating to 2 decimal places
        return results.getMappedResults().stream()
                .map(result -> {
                    if (result.averageRating() != null) {
                        return result.withAverageRating(Math.round(result.averageRating() * 100.0) / 100.0);
                    }
                    return result;
                })
                .collect(Collectors.toList());
    }

    @Override
    public List<DirectorStatisticsResult> getDirectorsWithMostMovies(Integer limit) {
        // Validate and set default limit
        int resultLimit = Math.clamp(limit != null ? limit : 20, 1, 100);

        // MMM - SQL path (YugabyteDB); MQL path follows below
        if (dataTargetContext.isYugabyteDB()) {
            String sql =
                    "SELECT d AS director, "
                    + "  COUNT(*) AS movie_count, "
                    + "  ROUND(AVG(CASE WHEN doc->'imdb'->>'rating' ~ '^[0-9]' THEN (doc->'imdb'->>'rating')::double precision END)::numeric, 2) AS average_rating "
                    + "FROM movies, jsonb_array_elements_text(doc->'directors') AS d "
                    + "WHERE d IS NOT NULL AND d <> '' "
                    + "  AND year_text ~ '^[0-9]+$' "
                    + "  AND doc->'directors' IS NOT NULL "
                    + "GROUP BY d "
                    + "ORDER BY movie_count DESC "
                    + "LIMIT ?";

            return yugabyteJdbcTemplate.query(sql, new Object[]{resultLimit}, (rs, rowNum) ->
                    DirectorStatisticsResult.builder()
                            .director(rs.getString("director"))
                            .movieCount(rs.getInt("movie_count"))
                            .averageRating(rs.getObject("average_rating") != null ? rs.getDouble("average_rating") : null)
                            .build()
            );
        }

        // Build aggregation pipeline
        // This demonstrates $unwind for array flattening and $group for aggregation
        Aggregation aggregation = Aggregation.newAggregation(
                // STAGE 1: Match movies with directors and valid year
                Aggregation.match(
                        Criteria.where(Movie.Fields.DIRECTORS).exists(true).ne(null).ne(List.of())
                                .and(Movie.Fields.YEAR).type(16)
                ),

                // STAGE 2: Unwind directors array
                Aggregation.unwind(Movie.Fields.DIRECTORS),

                // STAGE 3: Filter out null/empty director names
                Aggregation.match(
                        Criteria.where(Movie.Fields.DIRECTORS).ne(null).ne("")
                ),

                // STAGE 4: Group by director and calculate statistics
                Aggregation.group(Movie.Fields.DIRECTORS)
                        .count().as("movieCount")
                        .avg(Movie.Fields.IMDB_RATING).as("averageRating"),

                // STAGE 5: Sort by movie count (descending)
                Aggregation.sort(Sort.Direction.DESC, "movieCount"),

                // STAGE 6: Limit results
                Aggregation.limit(resultLimit),

                // STAGE 7: Project final output
                Aggregation.project()
                        .and("_id").as("director")
                        .and("movieCount").as("movieCount")
                        .and("averageRating").as("averageRating")
                        .andExclude("_id")
        );

        AggregationResults<DirectorStatisticsResult> results = mongoTemplate.aggregate(
                aggregation, "movies", DirectorStatisticsResult.class);

        // Round average rating to 2 decimal places
        return results.getMappedResults().stream()
                .map(result -> {
                    if (result.averageRating() != null) {
                        return result.withAverageRating(Math.round(result.averageRating() * 100.0) / 100.0);
                    }
                    return result;
                })
                .collect(Collectors.toList());
    }

    /**
     * Helper method to map Document to MovieWithCommentsResult.
     */
    private MovieWithCommentsResult mapToMovieWithCommentsResult(Document doc) {
        // Extract IMDB rating (just the number)
        // Use Number to handle both Integer and Double values from MongoDB
        Object ratingObj = doc.get("imdbRating");
        Double imdbRating = ratingObj instanceof Number ? ((Number) ratingObj).doubleValue() : null;

        // Extract recent comments
        List<MovieWithCommentsResult.CommentInfo> recentComments = null;
        @SuppressWarnings("unchecked")
        List<Document> commentsDoc = (List<Document>) doc.get("recentComments");
        if (commentsDoc != null) {
            recentComments = commentsDoc.stream()
                    .map(commentDoc -> MovieWithCommentsResult.CommentInfo.builder()
                            .id(commentDoc.getObjectId("_id") != null ?
                                    commentDoc.getObjectId("_id").toHexString() : null)
                            .name(commentDoc.getString("name"))
                            .email(commentDoc.getString("email"))
                            .text(commentDoc.getString("text"))
                            .date(commentDoc.get("date") != null ? commentDoc.getDate("date").toInstant() : null)
                            .build())
                    .collect(Collectors.toList());
        }

        // Extract movie ID - handle both String and ObjectId types
        String movieId = null;
        Object idObj = doc.get("_id");
        if (idObj instanceof String) {
            movieId = (String) idObj;
        } else if (idObj instanceof ObjectId) {
            movieId = ((ObjectId) idObj).toHexString();
        }

        return MovieWithCommentsResult.builder()
                ._id(movieId)
                .title(doc.getString("title"))
                .year(doc.getInteger("year"))
                .plot(doc.getString("plot"))
                .poster(doc.getString("poster"))
                .genres(doc.getList("genres", String.class))
                .imdbRating(imdbRating)
                .recentComments(recentComments)
                .totalComments(doc.getInteger("totalComments"))
                .mostRecentCommentDate(doc.getDate("mostRecentCommentDate") != null ? doc.getDate("mostRecentCommentDate").toInstant() : null)
                .build();
    }

    // MongoDB Search methods

    @Override
    public List<Movie> searchMovies(MovieSearchRequest searchRequest) {
        // Validate that at least one search field is provided
        if (!searchRequest.hasSearchFields()) {
            throw new ValidationException("At least one search parameter must be provided");
        }

        // Validate search operator
        String operator = searchRequest.searchOperator() != null ?
                searchRequest.searchOperator() : "must";

        if (!operator.equals("must") && !operator.equals("should") &&
            !operator.equals("mustNot") && !operator.equals("filter")) {
            throw new ValidationException(
                "Invalid search_operator '" + operator + "'. " +
                "The search_operator must be one of: must, should, mustNot, filter"
            );
        }

        // Validate and set defaults for pagination
        int resultLimit = Math.clamp(
            searchRequest.limit() != null ? searchRequest.limit() : 20, 1, 100
        );
        int resultSkip = Math.max(
            searchRequest.skip() != null ? searchRequest.skip() : 0, 0
        );

        // MMM - SQL path (YugabyteDB); MQL path follows below
        if (dataTargetContext.isYugabyteDB()) {
            return searchMoviesYugabyte(searchRequest, operator, resultLimit, resultSkip);
        }

        // Build search phrases list
        java.util.List<Document> searchPhrases = new java.util.ArrayList<>();

        // Add title search if provided (using phrase operator)
        if (searchRequest.title() != null && !searchRequest.title().trim().isEmpty()) {
            searchPhrases.add(new Document("phrase", new Document()
                    .append("query", searchRequest.title().trim())
                    .append("path", Movie.Fields.TITLE)
            ));
        }

        // Add plot search if provided (using phrase operator)
        if (searchRequest.plot() != null && !searchRequest.plot().trim().isEmpty()) {
            searchPhrases.add(new Document("phrase", new Document()
                    .append("query", searchRequest.plot().trim())
                    .append("path", Movie.Fields.PLOT)
            ));
        }

        // Add fullplot search if provided (using phrase operator)
        if (searchRequest.fullplot() != null && !searchRequest.fullplot().trim().isEmpty()) {
            searchPhrases.add(new Document("phrase", new Document()
                    .append("query", searchRequest.fullplot().trim())
                    .append("path", Movie.Fields.FULLPLOT)
            ));
        }

        // Add directors search if provided
        // Use compound operator with "should" clauses to create a scoring hierarchy:
        // 1. phrase match (highest score) - exact phrase in same array element
        // 2. text match without fuzzy (high score) - all terms present, exact spelling
        // 3. text match with fuzzy (lower score) - typo-tolerant fallback; update fuzzy settings as needed
        // For more details, see: https://www.mongodb.com/docs/atlas/atlas-search/operators-collectors/text/
        if (searchRequest.directors() != null && !searchRequest.directors().trim().isEmpty()) {
            String directorsQuery = searchRequest.directors().trim();
            searchPhrases.add(new Document("compound", new Document()
                    .append("should", java.util.Arrays.asList(
                            // Highest score: exact phrase match
                            new Document("phrase", new Document()
                                    .append("query", directorsQuery)
                                    .append("path", Movie.Fields.DIRECTORS)),
                            // High score: exact text match (all terms, no fuzzy)
                            new Document("text", new Document()
                                    .append("query", directorsQuery)
                                    .append("path", Movie.Fields.DIRECTORS)
                                    .append("matchCriteria", "all")),
                            // Lower score: fuzzy match (typo tolerance)
                            new Document("text", new Document()
                                    .append("query", directorsQuery)
                                    .append("path", Movie.Fields.DIRECTORS)
                                    .append("matchCriteria", "all")
                                    // Fuzzy settings: allow up to 1 edit, require first 2 characters to match
                                    .append("fuzzy", new Document()
                                            .append("maxEdits", 1)
                                            .append("prefixLength", 2)))
                    ))
                    .append("minimumShouldMatch", 1)
            ));
        }

        // Add writers search if provided (see directors comments for compound scoring hierarchy)
        if (searchRequest.writers() != null && !searchRequest.writers().trim().isEmpty()) {
            String writersQuery = searchRequest.writers().trim();
            searchPhrases.add(new Document("compound", new Document()
                    .append("should", java.util.Arrays.asList(
                            new Document("phrase", new Document()
                                    .append("query", writersQuery)
                                    .append("path", Movie.Fields.WRITERS)),
                            new Document("text", new Document()
                                    .append("query", writersQuery)
                                    .append("path", Movie.Fields.WRITERS)
                                    .append("matchCriteria", "all")),
                            new Document("text", new Document()
                                    .append("query", writersQuery)
                                    .append("path", Movie.Fields.WRITERS)
                                    .append("matchCriteria", "all")
                                    .append("fuzzy", new Document()
                                            .append("maxEdits", 1)
                                            .append("prefixLength", 2)))
                    ))
                    .append("minimumShouldMatch", 1)
            ));
        }

        // Add cast search if provided (see directors comments for compound scoring hierarchy)
        if (searchRequest.cast() != null && !searchRequest.cast().trim().isEmpty()) {
            String castQuery = searchRequest.cast().trim();
            searchPhrases.add(new Document("compound", new Document()
                    .append("should", java.util.Arrays.asList(
                            new Document("phrase", new Document()
                                    .append("query", castQuery)
                                    .append("path", Movie.Fields.CAST)),
                            new Document("text", new Document()
                                    .append("query", castQuery)
                                    .append("path", Movie.Fields.CAST)
                                    .append("matchCriteria", "all")),
                            new Document("text", new Document()
                                    .append("query", castQuery)
                                    .append("path", Movie.Fields.CAST)
                                    .append("matchCriteria", "all")
                                    .append("fuzzy", new Document()
                                            .append("maxEdits", 1)
                                            .append("prefixLength", 2)))
                    ))
                    .append("minimumShouldMatch", 1)
            ));
        }

        // Build the $search aggregation stage with compound operator
        Document searchStage = new Document("$search", new Document()
                .append("index", "movieSearchIndex")
                .append("compound", new Document(operator, searchPhrases))
        );

        Document skipStage = new Document("$skip", resultSkip);
        Document limitStage = new Document("$limit", resultLimit);

        // Project only the fields needed in the response
        Document projectStage = new Document("$project", new Document()
                .append(Movie.Fields.ID, 1)
                .append(Movie.Fields.TITLE, 1)
                .append(Movie.Fields.YEAR, 1)
                .append(Movie.Fields.PLOT, 1)
                .append(Movie.Fields.FULLPLOT, 1)
                .append(Movie.Fields.RELEASED, 1)
                .append(Movie.Fields.RUNTIME, 1)
                .append(Movie.Fields.POSTER, 1)
                .append(Movie.Fields.GENRES, 1)
                .append(Movie.Fields.DIRECTORS, 1)
                .append(Movie.Fields.WRITERS, 1)
                .append(Movie.Fields.CAST, 1)
                .append(Movie.Fields.COUNTRIES, 1)
                .append(Movie.Fields.LANGUAGES, 1)
                .append(Movie.Fields.RATED, 1)
                .append(Movie.Fields.AWARDS, 1)
                .append(Movie.Fields.IMDB, 1)
        );

        // Execute the aggregation pipeline
        try {
            java.util.List<Document> aggregationPipeline = java.util.List.of(
                searchStage, skipStage, limitStage, projectStage
            );

            return mongoTemplate.getCollection("movies")
                    .aggregate(aggregationPipeline)
                    .map(doc -> mongoTemplate.getConverter().read(Movie.class, doc))
                    .into(new java.util.ArrayList<>());
        } catch (Exception e) {
            if (isUnsupportedAtlasSearchError(e)) {
                return searchMoviesWithRegularQuery(searchRequest, operator, resultLimit, resultSkip);
            }
            throw new DatabaseOperationException("Error performing MongoDB Search: " + e.getMessage());
        }
    }

    private boolean isUnsupportedAtlasSearchError(Exception e) {
        String message = e.getMessage();
        return message != null
                && (message.contains("Unrecognized $search")
                        || message.contains("Unrecognized pipeline stage name: $search")
                        || message.contains("Unrecognized $search option"));
    }

    private List<Movie> searchMoviesWithRegularQuery(
            MovieSearchRequest searchRequest,
            String operator,
            int resultLimit,
            int resultSkip) {
        List<Criteria> criteria = new ArrayList<>();
        addRegexCriteria(criteria, Movie.Fields.TITLE, searchRequest.title());
        addRegexCriteria(criteria, Movie.Fields.PLOT, searchRequest.plot());
        addRegexCriteria(criteria, Movie.Fields.FULLPLOT, searchRequest.fullplot());
        addRegexCriteria(criteria, Movie.Fields.DIRECTORS, searchRequest.directors());
        addRegexCriteria(criteria, Movie.Fields.WRITERS, searchRequest.writers());
        addRegexCriteria(criteria, Movie.Fields.CAST, searchRequest.cast());

        Query query = new Query();
        Criteria combinedCriteria = combineSearchCriteria(criteria, operator);
        if (combinedCriteria != null) {
            query.addCriteria(combinedCriteria);
        }
        query.skip(resultSkip).limit(resultLimit);

        return mongoTemplate.find(query, Movie.class);
    }

    private void addRegexCriteria(List<Criteria> criteria, String field, String value) {
        if (value != null && !value.trim().isEmpty()) {
            Pattern pattern = Pattern.compile(Pattern.quote(value.trim()), Pattern.CASE_INSENSITIVE);
            criteria.add(Criteria.where(field).regex(pattern));
        }
    }

    private Criteria combineSearchCriteria(List<Criteria> criteria, String operator) {
        if (criteria.isEmpty()) {
            return null;
        }
        if (criteria.size() == 1) {
            Criteria onlyCriteria = criteria.get(0);
            return operator.equals("mustNot") ? new Criteria().norOperator(onlyCriteria) : onlyCriteria;
        }

        Criteria[] criteriaArray = criteria.toArray(Criteria[]::new);
        return switch (operator) {
            case "should" -> new Criteria().orOperator(criteriaArray);
            case "mustNot" -> new Criteria().norOperator(criteriaArray);
            case "filter", "must" -> new Criteria().andOperator(criteriaArray);
            default -> throw new ValidationException(
                    "Invalid search_operator '" + operator + "'. "
                            + "The search_operator must be one of: must, should, mustNot, filter"
            );
        };
    }

	    @Override
	    public List<Movie> findSimilarMovies(String movieId, Integer limit) {
        // Validate movie ID
        if (movieId == null || movieId.trim().isEmpty()) {
            throw new ValidationException("Movie ID is required");
        }

        if (!ObjectId.isValid(movieId)) {
            throw new ValidationException("Invalid movie ID format");
        }

        // Validate and set default limit
        int resultLimit = Math.clamp(limit != null ? limit : 10, 1, 50);

        // MMM - SQL path (YugabyteDB); MQL path follows below
        if (dataTargetContext.isYugabyteDB()) {
            // Check if OpenAI API key is configured
            if (openaiApiKey == null || openaiApiKey.trim().isEmpty()) {
                throw new ServiceUnavailableException(
                        "Vector search unavailable: OPENAI_API_KEY not configured");
            }

            // Step 1: Get the source movie's embedding from embedded_movies
            String embeddingSql = "SELECT embedding::text FROM embedded_movies WHERE mongo_id = ?";
            List<String> embeddingRows = yugabyteJdbcTemplate.queryForList(
                    embeddingSql, String.class, movieId);

            if (embeddingRows.isEmpty()) {
                throw new ResourceNotFoundException("Movie not found in embedded_movies");
            }
            String sourceEmbedding = embeddingRows.get(0);
            if (sourceEmbedding == null) {
                throw new ValidationException("Movie does not have plot embeddings for vector search");
            }

            // Step 2: Find similar movies using cosine distance, excluding the source movie
            // Join to movies table for full data
            String sql = """
                    SELECT m.doc
                    FROM embedded_movies e
                    JOIN movies m ON m.mongo_id = e.mongo_id
                    WHERE e.embedding IS NOT NULL
                      AND e.mongo_id != ?
                    ORDER BY e.embedding <=> ?::vector
                    LIMIT ?
                    """;

            List<String> docs = yugabyteJdbcTemplate.queryForList(
                    sql, String.class, movieId, sourceEmbedding, resultLimit);
            return docs.stream().map(yugabyteMovieMapper::docToMovie).collect(Collectors.toList());
        }

        // First, get the movie to retrieve its plot_embedding
        ObjectId objectId = new ObjectId(movieId);
        Document movie = mongoTemplate.getCollection("movies")
                .find(new Document(Movie.Fields.ID, objectId))
                .first();

        if (movie == null) {
            throw new ResourceNotFoundException("Movie not found");
        }

        // Check if plot_embedding exists
        if (!movie.containsKey("plot_embedding")) {
            throw new ValidationException("Movie does not have plot embeddings for vector search");
        }

        @SuppressWarnings("unchecked")
        List<Double> plotEmbedding = (List<Double>) movie.get("plot_embedding");

        // Build the $vectorSearch aggregation stage
        // Note: This requires MongoDB Atlas with a vector search index configured
        Document vectorSearchStage = new Document("$vectorSearch", new Document()
                .append("index", "plotEmbeddingIndex")
                .append("path", "plot_embedding")
                .append("queryVector", plotEmbedding)
                .append("numCandidates", resultLimit * 20) // We recommend searching 20 times higher than the limit to improve result relevance
                .append("limit", resultLimit + 1) // +1 to exclude the source movie
        );

        // Filter out the source movie
        Document matchStage = new Document("$match",
                new Document(Movie.Fields.ID, new Document("$ne", objectId))
        );

        // Limit to final result count
        Document limitStage = new Document("$limit", resultLimit);

        // Project only the fields needed in the response
        Document projectStage = new Document("$project", new Document()
                .append(Movie.Fields.ID, 1)
                .append(Movie.Fields.TITLE, 1)
                .append(Movie.Fields.YEAR, 1)
                .append(Movie.Fields.PLOT, 1)
                .append(Movie.Fields.FULLPLOT, 1)
                .append(Movie.Fields.RELEASED, 1)
                .append(Movie.Fields.RUNTIME, 1)
                .append(Movie.Fields.POSTER, 1)
                .append(Movie.Fields.GENRES, 1)
                .append(Movie.Fields.DIRECTORS, 1)
                .append(Movie.Fields.WRITERS, 1)
                .append(Movie.Fields.CAST, 1)
                .append(Movie.Fields.COUNTRIES, 1)
                .append(Movie.Fields.LANGUAGES, 1)
                .append(Movie.Fields.RATED, 1)
                .append(Movie.Fields.AWARDS, 1)
                .append(Movie.Fields.IMDB, 1)
                .append("score", new Document("$meta", "vectorSearchScore"))
        );

        // Execute the aggregation pipeline
        try {
            List<Document> aggregationPipeline = List.of(
                    vectorSearchStage, matchStage, limitStage, projectStage
            );

            return mongoTemplate.getCollection("movies")
                    .aggregate(aggregationPipeline)
                    .map(doc -> mongoTemplate.getConverter().read(Movie.class, doc))
                    .into(new java.util.ArrayList<>());
        } catch (Exception e) {
            throw new DatabaseOperationException("Error performing vector search: " + e.getMessage());
        }
    }

    /**
     * Performs vector search on movie plots using MongoDB Vector Search.
     *
     * This method uses a two-step process:
     * 1. Query the embedded_movies collection (which has vector embeddings) to get movie IDs and similarity scores
     * 2. Fetch complete movie data from the movies collection using those IDs
     *
     * This approach ensures that:
     * - Vector search works correctly with the embedded data
     * - Returned movie objects are compatible with CRUD operations on the movies collection
     * - Complete movie metadata is available in the response
     */
    @Override
    public List<VectorSearchResult> vectorSearchMovies(String query, Integer limit) {
        // Validate query parameter
        if (query == null || query.trim().isEmpty()) {
            throw new ValidationException("Search query is required");
        }

        // Validate and set default limit
        int resultLimit = Math.clamp(limit != null ? limit : 10, 1, 50);

        // MMM - SQL path (YugabyteDB); MQL path follows below
        if (dataTargetContext.isYugabyteDB()) {
            // Check if OpenAI API key is configured
            if (openaiApiKey == null || openaiApiKey.trim().isEmpty()) {
                throw new ServiceUnavailableException(
                        "Vector search unavailable: OPENAI_API_KEY not configured");
            }

            try {
                // Step 1: Generate embedding for the query text using OpenAI
                List<Double> queryVector = generateOpenAIEmbedding(query);

                // Format embedding as pgvector literal: [0.1,0.2,...]
                String vectorLiteral = queryVector.stream()
                        .map(String::valueOf)
                        .collect(Collectors.joining(",", "[", "]"));

                // Step 2: Search embedded_movies by cosine distance, join to movies for full data
                // Cosine distance: 0 = identical, 2 = opposite; convert to similarity score: 1 - distance
                String sql = """
                        SELECT e.id::text AS row_id,
                               e.doc,
                               (1 - (e.embedding <=> ?::vector)) AS score
                        FROM embedded_movies e
                        WHERE e.embedding IS NOT NULL
                        ORDER BY e.embedding <=> ?::vector
                        LIMIT ?
                        """;

                List<VectorSearchResult> results = new ArrayList<>();

                yugabyteJdbcTemplate.query(sql, rs -> {
                    String rowId = rs.getString("row_id");
                    String doc = rs.getString("doc");
                    double score = rs.getDouble("score");
                    Movie movie = yugabyteMovieMapper.docToMovie(doc);

                    results.add(VectorSearchResult.builder()
                            .id(rowId)
                            .title(movie.getTitle())
                            .plot(movie.getPlot())
                            .poster(movie.getPoster())
                            .year(movie.getYear())
                            .genres(movie.getGenres())
                            .directors(movie.getDirectors())
                            .cast(movie.getCast())
                            .score(score)
                            .build());
                }, vectorLiteral, vectorLiteral, resultLimit);

                return results;

            } catch (ServiceUnavailableException e) {
                throw e;
            } catch (IOException e) {
                String errorMsg = e.getMessage() != null ? e.getMessage() : "Network error calling OpenAI API";
                throw new DatabaseOperationException("Error performing vector search: " + errorMsg);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new DatabaseOperationException("Vector search was interrupted");
            } catch (Exception e) {
                String errorMsg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                throw new DatabaseOperationException("Error performing vector search: " + errorMsg);
            }
        }

        // Check if Voyage API key is configured
        if (voyageApiKey == null || voyageApiKey.trim().isEmpty() ||
            voyageApiKey.equals("your_voyage_api_key")) {
            throw new ServiceUnavailableException(
                "Vector search unavailable: VOYAGE_API_KEY not configured. Please add your API key to the .env file"
            );
        }

        try {
            // Generate embedding using Voyage AI REST API
            // We call the API directly to specify output_dimension=2048
            List<Double> queryVector = generateVoyageEmbedding(query, voyageApiKey);

            // Build the $vectorSearch aggregation stage
            Document vectorSearchStage = new Document("$vectorSearch", new Document()
                    .append("index", "vector_index")
                    .append("path", "plot_embedding_voyage_3_large")
                    .append("queryVector", queryVector)
                    .append("numCandidates", resultLimit * 20)  // We recommend searching 20 times higher than the limit to improve result relevance
                    .append("limit", resultLimit)
            );

            // Project only the fields we need from embedded_movies: _id and score
            Document projectStage = new Document("$project", new Document()
                    .append("_id", 1)
                    .append("score", new Document("$meta", "vectorSearchScore"))
            );

            // Execute the aggregation pipeline on the embedded_movies collection
            List<Document> aggregationPipeline = List.of(vectorSearchStage, projectStage);

            // Step 1: Get movie IDs and scores from embedded_movies (which has the vector embeddings)
            List<ObjectId> movieIds = new ArrayList<>();
            Map<String, Double> scoreMap = new HashMap<>();

            mongoTemplate.getCollection("embedded_movies")
                    .aggregate(aggregationPipeline)
                    .forEach(doc -> {
                        ObjectId movieId = doc.getObjectId("_id");
                        movieIds.add(movieId);
                        scoreMap.put(movieId.toString(), doc.getDouble("score"));
                    });

            // Step 2: Fetch complete movie data from the movies collection (for CRUD compatibility)
            // Use aggregation to safely handle dirty data in the year field
            List<VectorSearchResult> results = new ArrayList<>();

            if (!movieIds.isEmpty()) {
                // Build aggregation pipeline to safely convert year field
                Document matchStage = new Document("$match", new Document("_id", new Document("$in", movieIds)));

                // Project stage to safely convert year to integer, handling dirty data
                Document projectStage2 = new Document("$project", new Document()
                        .append("_id", 1)
                        .append("title", 1)
                        .append("plot", 1)
                        .append("poster", 1)
                        .append("genres", 1)
                        .append("directors", 1)
                        .append("cast", 1)
                        // Safely convert year to integer, handling strings and dirty data
                        .append("year", new Document("$cond", new Document()
                                .append("if", new Document("$and", java.util.Arrays.asList(
                                        new Document("$ne", java.util.Arrays.asList("$year", null)),
                                        new Document("$eq", java.util.Arrays.asList(new Document("$type", "$year"), "int"))
                                )))
                                .append("then", "$year")
                                .append("else", null)
                        ))
                );

                List<Document> moviePipeline = List.of(matchStage, projectStage2);

                // Execute aggregation and manually build VectorSearchResult objects
                mongoTemplate.getCollection("movies").aggregate(moviePipeline)
                        .forEach(doc -> {
                            ObjectId movieIdObj = doc.getObjectId("_id");
                            if (movieIdObj == null) {
                                return;
                            }

                            String movieIdStr = movieIdObj.toString();
                            Double score = scoreMap.get(movieIdStr);

                            if (score != null) {  // Only include movies that have vector scores
                                // Safely get list fields, defaulting to null if not present
                                List<String> genres = doc.getList("genres", String.class);
                                List<String> directors = doc.getList("directors", String.class);
                                List<String> cast = doc.getList("cast", String.class);

                                VectorSearchResult result = VectorSearchResult.builder()
                                        .id(movieIdStr)
                                        .title(doc.getString("title"))
                                        .plot(doc.getString("plot"))
                                        .poster(doc.getString("poster"))
                                        .year(doc.getInteger("year"))  // Will be null for dirty data
                                        .genres(genres)
                                        .directors(directors)
                                        .cast(cast)
                                        .score(score)
                                        .build();
                                results.add(result);
                            }
                        });
            }

            return results;

        } catch (VoyageAuthException e) {
            // Re-raise Voyage AI authentication errors to be handled by GlobalExceptionHandler
            throw e;
        } catch (VoyageAPIException e) {
            // Re-raise Voyage AI API errors to be handled by GlobalExceptionHandler
            throw e;
        } catch (IOException e) {
            // Handle network errors calling Voyage AI API
            String errorMsg = e.getMessage() != null ? e.getMessage() : "Network error calling Voyage AI API";
            throw new VoyageAPIException("Error performing vector search: " + errorMsg);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DatabaseOperationException("Vector search was interrupted");
        } catch (Exception e) {
            // Handle other errors (e.g., MongoDB errors, parsing errors)
            String errorMsg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            throw new DatabaseOperationException("Error performing vector search: " + errorMsg);
        }
    }

    /**
     * Generates a vector embedding using the Voyage AI REST API.
     *
     * <p>This method calls the Voyage AI API directly to generate embeddings with 2048 dimensions.
     * The voyage-3-large model supports multiple dimensions (256, 512, 1024, 2048), and we explicitly
     * request 2048 to match the vector search index configuration.
     *
     * @param text The text to generate an embedding for
     * @param apiKey The Voyage AI API key
     * @return List of doubles representing the embedding vector
     * @throws IOException if the HTTP request fails
     * @throws InterruptedException if the HTTP request is interrupted
     */
    private List<Double> generateVoyageEmbedding(String text, String apiKey) throws IOException, InterruptedException {
        // Create HTTP client
        HttpClient client = HttpClient.newHttpClient();

        // Build the request body with output_dimension set to 2048
        String requestBody = String.format(
                "{\"input\": [\"%s\"], \"model\": \"voyage-3-large\", \"output_dimension\": 2048, \"input_type\": \"query\"}",
                text.replace("\"", "\\\"").replace("\n", "\\n")
        );

        // Create the HTTP request
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("https://api.voyageai.com/v1/embeddings"))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(requestBody))
                .build();

        // Send the request and get the response
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

        // Check for successful response
        if (response.statusCode() != 200) {
            // Handle authentication errors specifically
            if (response.statusCode() == 401) {
                throw new VoyageAuthException("Invalid Voyage AI API key. Please check your VOYAGE_API_KEY in the .env file");
            }
            throw new VoyageAPIException(
                "Voyage AI API returned status code " + response.statusCode() + ": " + response.body(),
                response.statusCode()
            );
        }

        // Parse the JSON response to extract the embedding
        ObjectMapper mapper = new ObjectMapper();
        JsonNode root = mapper.readTree(response.body());

        // Validate response structure
        if (!root.has("data")) {
            throw new IOException("Invalid Voyage AI API response: missing 'data' field. Response: " + response.body());
        }

        JsonNode dataNode = root.get("data");
        if (dataNode == null || !dataNode.isArray() || dataNode.size() == 0) {
            throw new IOException("Invalid Voyage AI API response: 'data' field is empty or not an array. Response: " + response.body());
        }

        JsonNode firstElement = dataNode.get(0);
        if (firstElement == null || !firstElement.has("embedding")) {
            throw new IOException("Invalid Voyage AI API response: missing 'embedding' field. Response: " + response.body());
        }

        JsonNode embeddingNode = firstElement.get("embedding");
        if (embeddingNode == null || !embeddingNode.isArray()) {
            throw new IOException("Invalid Voyage AI API response: 'embedding' is not an array. Response: " + response.body());
        }

        // Convert the embedding to a List<Double>
        List<Double> embedding = new ArrayList<>();
        for (JsonNode value : embeddingNode) {
            embedding.add(value.asDouble());
        }

        return embedding;
    }

    /**
     * Generates a vector embedding using the OpenAI REST API.
     *
     * <p>This method calls the OpenAI embeddings API to generate embeddings using
     * the configured model (default: text-embedding-ada-002, 1536 dimensions).
     * Used for YugabyteDB vector search where the stored embeddings were generated
     * with ada-002.
     *
     * @param text The text to generate an embedding for
     * @return List of doubles representing the embedding vector
     * @throws IOException if the HTTP request fails
     * @throws InterruptedException if the HTTP request is interrupted
     */
    private List<Double> generateOpenAIEmbedding(String text) throws IOException, InterruptedException {
        HttpClient client = HttpClient.newHttpClient();

        // Build the request body
        String escapedText = text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
        String requestBody = String.format(
                "{\"input\": \"%s\", \"model\": \"%s\"}",
                escapedText, openaiEmbeddingModel
        );

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("https://api.openai.com/v1/embeddings"))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + openaiApiKey)
                .POST(HttpRequest.BodyPublishers.ofString(requestBody))
                .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

        if (response.statusCode() != 200) {
            if (response.statusCode() == 401) {
                throw new ServiceUnavailableException(
                        "Invalid OpenAI API key. Please check your OPENAI_API_KEY configuration");
            }
            throw new IOException(
                    "OpenAI API returned status code " + response.statusCode() + ": " + response.body());
        }

        JsonNode root = objectMapper.readTree(response.body());

        if (!root.has("data") || !root.get("data").isArray() || root.get("data").isEmpty()) {
            throw new IOException("Invalid OpenAI API response: missing or empty 'data' field");
        }

        JsonNode embeddingNode = root.get("data").get(0).get("embedding");
        if (embeddingNode == null || !embeddingNode.isArray()) {
            throw new IOException("Invalid OpenAI API response: missing 'embedding' field");
        }

        List<Double> embedding = new ArrayList<>();
        for (JsonNode value : embeddingNode) {
            embedding.add(value.asDouble());
        }

        return embedding;
    }

    // -----------------------------------------------------------------------
    //  YugabyteDB helper methods
    // -----------------------------------------------------------------------

    /**
     * Performs text search against YugabyteDB using ILIKE on JSONB fields.
     */
    private List<Movie> searchMoviesYugabyte(
            MovieSearchRequest searchRequest, String operator, int resultLimit, int resultSkip) {

        List<String> conditions = new ArrayList<>();
        List<Object> params = new ArrayList<>();

        if (searchRequest.title() != null && !searchRequest.title().trim().isEmpty()) {
            conditions.add("lower(title) LIKE ?");
            params.add("%" + searchRequest.title().trim().toLowerCase() + "%");
        }
        if (searchRequest.plot() != null && !searchRequest.plot().trim().isEmpty()) {
            conditions.add("lower(doc->>'plot') LIKE ?");
            params.add("%" + searchRequest.plot().trim().toLowerCase() + "%");
        }
        if (searchRequest.fullplot() != null && !searchRequest.fullplot().trim().isEmpty()) {
            conditions.add("lower(doc->>'fullplot') LIKE ?");
            params.add("%" + searchRequest.fullplot().trim().toLowerCase() + "%");
        }
        if (searchRequest.directors() != null && !searchRequest.directors().trim().isEmpty()) {
            conditions.add("EXISTS (SELECT 1 FROM jsonb_array_elements_text(doc->'directors') d WHERE d ILIKE ?)");
            params.add("%" + searchRequest.directors().trim() + "%");
        }
        if (searchRequest.writers() != null && !searchRequest.writers().trim().isEmpty()) {
            conditions.add("EXISTS (SELECT 1 FROM jsonb_array_elements_text(doc->'writers') w WHERE w ILIKE ?)");
            params.add("%" + searchRequest.writers().trim() + "%");
        }
        if (searchRequest.cast() != null && !searchRequest.cast().trim().isEmpty()) {
            conditions.add("EXISTS (SELECT 1 FROM jsonb_array_elements_text(doc->'cast') c WHERE c ILIKE ?)");
            params.add("%" + searchRequest.cast().trim() + "%");
        }

        if (conditions.isEmpty()) {
            return List.of();
        }

        String joiner = switch (operator) {
            case "should" -> " OR ";
            case "mustNot" -> " OR ";
            case "filter", "must" -> " AND ";
            default -> " AND ";
        };
        String combined = String.join(joiner, conditions);
        if (operator.equals("mustNot")) {
            combined = "NOT (" + combined + ")";
        }

        String sql = "SELECT doc FROM movies WHERE " + combined
                + " ORDER BY lower(title) LIMIT ? OFFSET ?";
        params.add(resultLimit);
        params.add(resultSkip);

        List<String> docs = yugabyteJdbcTemplate.queryForList(sql, params.toArray(), String.class);
        return docs.stream().map(yugabyteMovieMapper::docToMovie).collect(Collectors.toList());
    }

    /**
     * Builds a WHERE clause fragment for YugabyteDB from a MongoDB-style filter Document.
     * Handles the {@code _id} / {@code $in} pattern used by batch operations.
     */
    @SuppressWarnings("unchecked")
    private void buildYugabyteFilterClause(Document filter, StringBuilder sql, List<Object> params) {
        for (Map.Entry<String, Object> entry : filter.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();

            if ("_id".equals(key)) {
                if (value instanceof Map) {
                    Map<String, Object> ops = (Map<String, Object>) value;
                    if (ops.containsKey("$in") && ops.get("$in") instanceof List) {
                        List<?> ids = (List<?>) ops.get("$in");
                        if (ids.isEmpty()) {
                            sql.append(" AND 1=0");
                        } else {
                            String placeholders = ids.stream()
                                    .map(i -> "?")
                                    .collect(Collectors.joining(","));
                            sql.append(" AND mongo_id IN (").append(placeholders).append(")");
                            ids.forEach(id -> params.add(id.toString()));
                        }
                    }
                } else {
                    sql.append(" AND mongo_id = ?");
                    params.add(value.toString());
                }
            } else if ("title".equals(key)) {
                sql.append(" AND title = ?");
                params.add(value.toString());
            } else if ("year".equals(key)) {
                sql.append(" AND year_text = ?");
                params.add(String.valueOf(value));
            } else {
                // Generic JSONB field match
                sql.append(" AND doc->>'").append(key.replace("'", "''")).append("' = ?");
                params.add(value.toString());
            }
        }
    }

    @SuppressWarnings("unchecked")
    private Criteria buildCriteriaFromValue(String key, Object value) {
        Criteria criteria = Criteria.where(key);

        // If value is a Document (Map), it might contain MongoDB operators
        if (value instanceof Map) {
            Map<String, Object> operatorMap = (Map<String, Object>) value;

            // Handle each MongoDB operator
            for (Map.Entry<String, Object> entry : operatorMap.entrySet()) {
                String operator = entry.getKey();
                Object operatorValue = entry.getValue();

                switch (operator) {
                    case "$in":
                        // Convert string IDs to ObjectIds if the field is _id
                        if ("_id".equals(key) && operatorValue instanceof List) {
                            List<?> values = (List<?>) operatorValue;
                            List<ObjectId> objectIds = values.stream()
                                    .map(id -> new ObjectId(id.toString()))
                                    .collect(Collectors.toList());
                            criteria = criteria.in(objectIds);
                        } else {
                            criteria = criteria.in((List<?>) operatorValue);
                        }
                        break;
                    case "$nin":
                        criteria = criteria.nin((List<?>) operatorValue);
                        break;
                    case "$gt":
                        criteria = criteria.gt(operatorValue);
                        break;
                    case "$gte":
                        criteria = criteria.gte(operatorValue);
                        break;
                    case "$lt":
                        criteria = criteria.lt(operatorValue);
                        break;
                    case "$lte":
                        criteria = criteria.lte(operatorValue);
                        break;
                    case "$ne":
                        criteria = criteria.ne(operatorValue);
                        break;
                    case "$regex":
                        criteria = criteria.regex(operatorValue.toString());
                        break;
                    case "$exists":
                        criteria = criteria.exists((Boolean) operatorValue);
                        break;
                    default:
                        // For unknown operators, use the value as-is
                        criteria = criteria.is(value);
                        break;
                }
            }
        } else {
            // Simple equality check
            // Convert string ID to ObjectId if the field is _id
            if ("_id".equals(key) && value instanceof String) {
                criteria = criteria.is(new ObjectId(value.toString()));
            } else {
                criteria = criteria.is(value);
            }
        }

        return criteria;
    }
}
