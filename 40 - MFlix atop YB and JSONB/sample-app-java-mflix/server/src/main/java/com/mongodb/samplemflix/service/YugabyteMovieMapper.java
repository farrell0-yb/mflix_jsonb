package com.mongodb.samplemflix.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mongodb.samplemflix.model.Movie;
import com.mongodb.samplemflix.model.dto.CreateMovieRequest;
import com.mongodb.samplemflix.model.dto.UpdateMovieRequest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.bson.types.ObjectId;
import org.springframework.stereotype.Component;

/**
 * Converts between MongoDB Extended JSON (stored in YugabyteDB's {@code doc jsonb}
 * column) and the application's {@link Movie} model.
 *
 * <p>MongoDB Extended JSON wraps typed values like so:
 * <pre>
 *   { "_id": { "$oid": "573a..." },
 *     "year": { "$numberInt": "1893" },
 *     "imdb": { "rating": { "$numberDouble": "6.2" }, ... },
 *     "released": { "$date": { "$numberLong": "-2418768000000" } } }
 * </pre>
 *
 * <p>This mapper unwraps those types when reading, and wraps them when writing,
 * so the rest of the application can work with plain Java types.
 */
@Component
public class YugabyteMovieMapper {

    private final ObjectMapper objectMapper;

    public YugabyteMovieMapper(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    // -----------------------------------------------------------------------
    //  Reading: doc JSON string -> Movie
    // -----------------------------------------------------------------------

    /**
     * Parses a YugabyteDB {@code doc} JSON string into a {@link Movie}.
     */
    public Movie docToMovie(String jsonDoc) {
        try {
            JsonNode root = objectMapper.readTree(jsonDoc);
            return nodeToMovie(root);
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Failed to parse movie document", e);
        }
    }

    /**
     * Converts a parsed JSON node into a {@link Movie}.
     */
    public Movie nodeToMovie(JsonNode root) {
        Movie.MovieBuilder builder = Movie.builder();

        // _id  ->  ObjectId
        String oid = extractOid(root.path("_id"));
        if (oid != null && ObjectId.isValid(oid)) {
            builder.id(new ObjectId(oid));
        }

        builder.title(textOrNull(root, "title"));
        builder.year(intOrNull(root, "year"));
        builder.plot(textOrNull(root, "plot"));
        builder.fullplot(textOrNull(root, "fullplot"));
        builder.runtime(intOrNull(root, "runtime"));
        builder.poster(textOrNull(root, "poster"));
        builder.rated(textOrNull(root, "rated"));
        builder.type(textOrNull(root, "type"));
        builder.metacritic(intOrNull(root, "metacritic"));

        builder.genres(stringList(root, "genres"));
        builder.directors(stringList(root, "directors"));
        builder.writers(stringList(root, "writers"));
        builder.cast(stringList(root, "cast"));
        builder.countries(stringList(root, "countries"));
        builder.languages(stringList(root, "languages"));

        // released  ->  LocalDate
        builder.released(extractLocalDate(root.path("released")));

        // awards
        JsonNode awardsNode = root.path("awards");
        if (!awardsNode.isMissingNode() && awardsNode.isObject()) {
            builder.awards(Movie.Awards.builder()
                    .wins(intOrNull(awardsNode, "wins"))
                    .nominations(intOrNull(awardsNode, "nominations"))
                    .text(textOrNull(awardsNode, "text"))
                    .build());
        }

        // imdb
        JsonNode imdbNode = root.path("imdb");
        if (!imdbNode.isMissingNode() && imdbNode.isObject()) {
            builder.imdb(Movie.Imdb.builder()
                    .rating(doubleOrNull(imdbNode, "rating"))
                    .votes(intOrNull(imdbNode, "votes"))
                    .id(intOrNull(imdbNode, "id"))
                    .build());
        }

        // tomatoes
        JsonNode tomatoesNode = root.path("tomatoes");
        if (!tomatoesNode.isMissingNode() && tomatoesNode.isObject()) {
            Movie.Tomatoes.TomatoesBuilder tb = Movie.Tomatoes.builder();
            tb.fresh(intOrNull(tomatoesNode, "fresh"));
            tb.rotten(intOrNull(tomatoesNode, "rotten"));
            tb.production(textOrNull(tomatoesNode, "production"));

            JsonNode lastUp = tomatoesNode.path("lastUpdated");
            tb.lastUpdated(extractInstant(lastUp));

            JsonNode viewerNode = tomatoesNode.path("viewer");
            if (!viewerNode.isMissingNode() && viewerNode.isObject()) {
                tb.viewer(Movie.Tomatoes.Viewer.builder()
                        .rating(doubleOrNull(viewerNode, "rating"))
                        .numReviews(intOrNull(viewerNode, "numReviews"))
                        .meter(intOrNull(viewerNode, "meter"))
                        .build());
            }

            JsonNode criticNode = tomatoesNode.path("critic");
            if (!criticNode.isMissingNode() && criticNode.isObject()) {
                tb.critic(Movie.Tomatoes.Critic.builder()
                        .rating(doubleOrNull(criticNode, "rating"))
                        .numReviews(intOrNull(criticNode, "numReviews"))
                        .meter(intOrNull(criticNode, "meter"))
                        .build());
            }
            builder.tomatoes(tb.build());
        }

        return builder.build();
    }

    // -----------------------------------------------------------------------
    //  Writing: CreateMovieRequest -> Extended JSON string
    // -----------------------------------------------------------------------

    /**
     * Builds an Extended JSON document from a {@link CreateMovieRequest}.
     * Generates a new ObjectId for the {@code _id} field.
     */
    public String movieToDoc(CreateMovieRequest request) {
        ObjectNode root = objectMapper.createObjectNode();

        // Generate a new ObjectId so the movie is addressable by mongo_id
        String newOid = new ObjectId().toHexString();
        root.set("_id", oidNode(newOid));

        root.put("title", request.title());
        if (request.year() != null) root.set("year", numberIntNode(request.year()));
        if (request.plot() != null) root.put("plot", request.plot());
        if (request.fullplot() != null) root.put("fullplot", request.fullplot());
        if (request.runtime() != null) root.set("runtime", numberIntNode(request.runtime()));
        if (request.poster() != null) root.put("poster", request.poster());
        if (request.rated() != null) root.put("rated", request.rated());
        if (request.genres() != null) root.set("genres", toArrayNode(request.genres()));
        if (request.directors() != null) root.set("directors", toArrayNode(request.directors()));
        if (request.writers() != null) root.set("writers", toArrayNode(request.writers()));
        if (request.cast() != null) root.set("cast", toArrayNode(request.cast()));
        if (request.countries() != null) root.set("countries", toArrayNode(request.countries()));
        if (request.languages() != null) root.set("languages", toArrayNode(request.languages()));
        root.put("type", "movie");

        return root.toString();
    }

    /**
     * Returns the generated mongo_id (ObjectId hex) from an Extended JSON doc string.
     */
    public String extractMongoId(String jsonDoc) {
        try {
            JsonNode root = objectMapper.readTree(jsonDoc);
            return extractOid(root.path("_id"));
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    // -----------------------------------------------------------------------
    //  Updating: apply UpdateMovieRequest fields onto an existing doc
    // -----------------------------------------------------------------------

    /**
     * Patches an existing Extended JSON document with non-null fields from
     * an {@link UpdateMovieRequest}. Returns the updated JSON string.
     */
    public String applyUpdates(String existingDoc, UpdateMovieRequest request) {
        try {
            ObjectNode root = (ObjectNode) objectMapper.readTree(existingDoc);

            if (request.title() != null) root.put("title", request.title());
            if (request.year() != null) root.set("year", numberIntNode(request.year()));
            if (request.plot() != null) root.put("plot", request.plot());
            if (request.fullplot() != null) root.put("fullplot", request.fullplot());
            if (request.runtime() != null) root.set("runtime", numberIntNode(request.runtime()));
            if (request.poster() != null) root.put("poster", request.poster());
            if (request.rated() != null) root.put("rated", request.rated());
            if (request.genres() != null) root.set("genres", toArrayNode(request.genres()));
            if (request.directors() != null) root.set("directors", toArrayNode(request.directors()));
            if (request.writers() != null) root.set("writers", toArrayNode(request.writers()));
            if (request.cast() != null) root.set("cast", toArrayNode(request.cast()));
            if (request.countries() != null) root.set("countries", toArrayNode(request.countries()));
            if (request.languages() != null) root.set("languages", toArrayNode(request.languages()));

            return root.toString();
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Failed to apply updates to movie document", e);
        }
    }

    // -----------------------------------------------------------------------
    //  Extended JSON helper: unwrap typed values
    // -----------------------------------------------------------------------

    /** Extracts the hex string from {@code {"$oid":"573a..."}}. */
    private String extractOid(JsonNode node) {
        if (node == null || node.isMissingNode()) return null;
        if (node.isObject() && node.has("$oid")) return node.get("$oid").asText();
        if (node.isTextual()) return node.asText();
        return null;
    }

    /** Extracts a plain string value, unwrapping Extended JSON if needed. */
    private String textOrNull(JsonNode parent, String field) {
        JsonNode node = parent.path(field);
        if (node.isMissingNode() || node.isNull()) return null;
        return node.asText(null);
    }

    /**
     * Extracts an integer, handling:
     * <ul>
     *   <li>{@code {"$numberInt":"1893"}} → 1893</li>
     *   <li>plain int → value</li>
     *   <li>plain string of digits → parsed int</li>
     * </ul>
     */
    private Integer intOrNull(JsonNode parent, String field) {
        JsonNode node = parent.path(field);
        if (node.isMissingNode() || node.isNull()) return null;
        if (node.isObject() && node.has("$numberInt")) {
            return Integer.parseInt(node.get("$numberInt").asText());
        }
        if (node.isNumber()) return node.asInt();
        if (node.isTextual()) {
            try { return Integer.parseInt(node.asText()); } catch (NumberFormatException e) { return null; }
        }
        return null;
    }

    /**
     * Extracts a double, handling:
     * <ul>
     *   <li>{@code {"$numberDouble":"6.2"}} → 6.2</li>
     *   <li>{@code {"$numberInt":"3"}} → 3.0</li>
     *   <li>plain number → value</li>
     * </ul>
     */
    private Double doubleOrNull(JsonNode parent, String field) {
        JsonNode node = parent.path(field);
        if (node.isMissingNode() || node.isNull()) return null;
        if (node.isObject()) {
            if (node.has("$numberDouble")) return Double.parseDouble(node.get("$numberDouble").asText());
            if (node.has("$numberInt")) return (double) Integer.parseInt(node.get("$numberInt").asText());
        }
        if (node.isNumber()) return node.asDouble();
        if (node.isTextual()) {
            try { return Double.parseDouble(node.asText()); } catch (NumberFormatException e) { return null; }
        }
        return null;
    }

    /** Extracts an Instant from {@code {"$date":{"$numberLong":"..."}}} or {@code {"$date":"..."}}. */
    private Instant extractInstant(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) return null;
        if (node.isObject() && node.has("$date")) {
            JsonNode dateVal = node.get("$date");
            if (dateVal.isObject() && dateVal.has("$numberLong")) {
                return Instant.ofEpochMilli(Long.parseLong(dateVal.get("$numberLong").asText()));
            }
            if (dateVal.isNumber()) {
                return Instant.ofEpochMilli(dateVal.asLong());
            }
            if (dateVal.isTextual()) {
                return Instant.parse(dateVal.asText());
            }
        }
        return null;
    }

    /** Extracts a LocalDate from an Extended JSON date node. */
    private LocalDate extractLocalDate(JsonNode node) {
        Instant instant = extractInstant(node);
        return instant != null ? instant.atZone(ZoneOffset.UTC).toLocalDate() : null;
    }

    /** Extracts a list of strings from a JSON array node. */
    private List<String> stringList(JsonNode parent, String field) {
        JsonNode node = parent.path(field);
        if (node.isMissingNode() || !node.isArray()) return null;
        List<String> list = new ArrayList<>();
        for (JsonNode item : node) {
            list.add(item.asText());
        }
        return list;
    }

    // -----------------------------------------------------------------------
    //  Extended JSON helper: wrap typed values for writing
    // -----------------------------------------------------------------------

    /** Creates {@code {"$oid":"hex"}} node. */
    private ObjectNode oidNode(String hex) {
        ObjectNode n = objectMapper.createObjectNode();
        n.put("$oid", hex);
        return n;
    }

    /** Creates {@code {"$numberInt":"value"}} node. */
    private ObjectNode numberIntNode(int value) {
        ObjectNode n = objectMapper.createObjectNode();
        n.put("$numberInt", String.valueOf(value));
        return n;
    }

    /** Creates a JSON array node from a list of strings. */
    private ArrayNode toArrayNode(List<String> items) {
        ArrayNode arr = objectMapper.createArrayNode();
        items.forEach(arr::add);
        return arr;
    }
}
