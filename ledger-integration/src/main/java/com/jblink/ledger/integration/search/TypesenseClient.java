package com.jblink.ledger.integration.search;

import com.jblink.ledger.integration.net.HttpClients;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.StringJoiner;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * The Typesense REST calls the ledger makes (08 §4), over the JDK HTTP client. Search responses are
 * returned as the raw JSON Typesense sent, so the API passes them through unchanged (05 §10). Index
 * and schema calls use the admin key; searches use the scoped key they are given. Failures are
 * {@link TypesenseException}s; no key is ever part of a message.
 */
public class TypesenseClient implements DocumentImporter, DocumentDeleter {

  static final String API_KEY_HEADER = "X-TYPESENSE-API-KEY";

  private static final JsonMapper JSON =
      JsonMapper.builder().enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN).build();
  private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

  private final String base;
  private final String adminKey;
  private final Duration timeout;
  private final HttpClient http;

  public TypesenseClient(String baseUrl, String adminKey, Duration timeout) {
    this.base = baseUrl.trim().replaceAll("/+$", "");
    this.adminKey = adminKey;
    this.timeout = timeout;
    this.http = HttpClients.jdk(timeout);
  }

  /** The collection's schema, or empty when it does not exist. */
  public Optional<Map<String, Object>> retrieveCollection(String name) {
    try {
      return Optional.of(
          JSON.readValue(send(request("/collections/" + encode(name), adminKey).GET()), MAP));
    } catch (TypesenseException e) {
      if (e.status() == 404) {
        return Optional.empty();
      }
      throw e;
    }
  }

  /** Creates a collection; one that already exists is left as it is. */
  public void createCollection(Map<String, Object> schema) {
    try {
      send(request("/collections", adminKey).POST(json(schema)));
    } catch (TypesenseException e) {
      if (e.status() != 409) {
        throw e;
      }
    }
  }

  /** {@code PATCH /collections/{name}} with field changes. */
  public void updateCollection(String name, List<Map<String, Object>> fields) {
    send(
        request("/collections/" + encode(name), adminKey)
            .method("PATCH", json(Map.of("fields", fields))));
  }

  /** Creates the search-only key with {@code value}; an existing one is kept. */
  public void ensureSearchKey(String value) {
    Map<String, Object> key =
        Map.of(
            "value",
            value,
            "description",
            "jblink ledger tenant-scoped search parent",
            "actions",
            List.of("documents:search"),
            "collections",
            List.of("*"));
    try {
      send(request("/keys", adminKey).POST(json(key)));
    } catch (TypesenseException e) {
      if (e.status() != 409 && !e.body().toLowerCase(java.util.Locale.ROOT).contains("exist")) {
        throw e;
      }
    }
  }

  @Override
  public List<Map<String, Object>> importUpsert(String collection, List<Map<String, Object>> docs) {
    StringJoiner lines = new StringJoiner("\n");
    for (Map<String, Object> doc : docs) {
      lines.add(JSON.writeValueAsString(doc));
    }
    String body =
        send(
            request(
                    "/collections/" + encode(collection) + "/documents/import?action=upsert",
                    adminKey)
                .header("Content-Type", "text/plain")
                .POST(HttpRequest.BodyPublishers.ofString(lines.toString())));
    List<Map<String, Object>> results = new ArrayList<>();
    for (String line : body.split("\n", -1)) {
      if (!line.isBlank()) {
        results.add(JSON.readValue(line, MAP));
      }
    }
    return results;
  }

  @Override
  public void deleteForTenant(String collection, String id, String tenantId) {
    String filter = "id:=`" + id + "` && " + TenantFilter.of(tenantId);
    send(
        request(
                "/collections/" + encode(collection) + "/documents?filter_by=" + encode(filter),
                adminKey)
            .DELETE());
  }

  /** {@code GET /collections/{c}/documents/search} with {@code parameters}; raw JSON. */
  public String search(String collection, Map<String, String> parameters, String apiKey) {
    StringJoiner query = new StringJoiner("&");
    parameters.forEach((k, v) -> query.add(encode(k) + "=" + encode(v)));
    return send(
        request("/collections/" + encode(collection) + "/documents/search?" + query, apiKey).GET());
  }

  /** {@code POST /multi_search}; raw JSON. */
  public String multiSearch(Map<String, Object> body, String apiKey) {
    return send(request("/multi_search", apiKey).POST(json(body)));
  }

  private HttpRequest.Builder request(String path, String apiKey) {
    return HttpRequest.newBuilder(URI.create(base + path))
        .timeout(timeout)
        .header(API_KEY_HEADER, apiKey)
        .header("Content-Type", "application/json");
  }

  private String send(HttpRequest.Builder request) {
    HttpResponse<String> response;
    try {
      response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    } catch (IOException e) {
      throw TypesenseException.transport(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw TypesenseException.transport(e);
    }
    int status = response.statusCode();
    if (status < 200 || status >= 300) {
      throw new TypesenseException(status, response.body());
    }
    return response.body();
  }

  private static HttpRequest.BodyPublisher json(Object body) {
    return HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body));
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
  }
}
