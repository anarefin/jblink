package com.jblink.ledger.contract;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * The comparable shape of an HTTP contract: each operation's success codes, credential, tag and
 * body shapes, and each component schema's property types and required set. Read from the generated
 * OpenAPI document ({@link #fromOpenApi}) or from the baseline derived from spec 05 ({@code
 * src/test/resources/contract/jblink-contract.json}).
 *
 * <p>Types are short strings: {@code string}, {@code string:date-time}, {@code integer}, {@code
 * integer:int64}, {@code number}, {@code boolean}, {@code object}, {@code any}, {@code #Name} (a
 * component), {@code array<..>}, {@code map<..>} and {@code oneOf(..|..)}. A {@code null} JSON type
 * is dropped: nullability is not part of the contract.
 */
record ApiContract(Map<String, Operation> operations, Map<String, SchemaShape> schemas) {

  private static final Set<String> METHODS = Set.of("get", "put", "post", "delete", "patch");

  ApiContract {
    operations = new TreeMap<>(operations);
    schemas = new TreeMap<>(schemas);
  }

  /**
   * One operation, keyed {@code "METHOD /path"}. A {@code pending} baseline entry is an endpoint 05
   * lists that no controller serves yet (with the {@code ticket} that builds it); only its success
   * codes, credential and tag are checked once it lands.
   */
  @JsonInclude(JsonInclude.Include.NON_DEFAULT)
  record Operation(
      List<String> success,
      boolean auth,
      boolean extension,
      @Nullable String request,
      Map<String, String> responses,
      boolean pending,
      @Nullable String ticket) {

    Operation {
      success = success == null ? List.of() : List.copyOf(success);
      responses = responses == null ? Map.of() : new TreeMap<>(responses);
    }
  }

  /** A component schema: property name to type, and the properties always present. */
  record SchemaShape(Map<String, String> properties, List<String> required) {

    SchemaShape {
      properties = properties == null ? Map.of() : new TreeMap<>(properties);
      required = required == null ? List.of() : required.stream().sorted().toList();
    }
  }

  static ApiContract fromOpenApi(JsonNode doc) {
    boolean defaultAuth = !doc.path("security").isEmpty();
    Map<String, Operation> operations = new TreeMap<>();
    for (Map.Entry<String, JsonNode> path : doc.path("paths").properties()) {
      for (Map.Entry<String, JsonNode> method : path.getValue().properties()) {
        if (!METHODS.contains(method.getKey())) {
          continue;
        }
        JsonNode op = method.getValue();
        List<String> success = new ArrayList<>();
        Map<String, String> responses = new TreeMap<>();
        for (Map.Entry<String, JsonNode> response : op.path("responses").properties()) {
          if (response.getKey().startsWith("2")) {
            success.add(response.getKey());
            responses.put(response.getKey(), bodyType(response.getValue()));
          }
        }
        success.sort(null);
        boolean auth = op.has("security") ? !op.get("security").isEmpty() : defaultAuth;
        boolean extension = false;
        for (JsonNode tag : op.path("tags")) {
          extension |= tag.asString().equals("extension");
        }
        String request = op.has("requestBody") ? bodyType(op.get("requestBody")) : null;
        operations.put(
            method.getKey().toUpperCase(java.util.Locale.ROOT) + " " + path.getKey(),
            new Operation(success, auth, extension, request, responses, false, null));
      }
    }
    Map<String, SchemaShape> schemas = new TreeMap<>();
    for (Map.Entry<String, JsonNode> schema : doc.path("components").path("schemas").properties()) {
      Map<String, String> properties = new TreeMap<>();
      for (Map.Entry<String, JsonNode> p : schema.getValue().path("properties").properties()) {
        properties.put(p.getKey(), type(p.getValue()));
      }
      List<String> required = new ArrayList<>();
      schema.getValue().path("required").forEach(r -> required.add(r.asString()));
      schemas.put(schema.getKey(), new SchemaShape(properties, required));
    }
    return new ApiContract(operations, schemas);
  }

  /** The JSON body of a request or response: {@code application/json}, else the first one. */
  private static String bodyType(JsonNode bodyHolder) {
    JsonNode content = bodyHolder.path("content");
    if (content.isEmpty()) {
      return "none";
    }
    JsonNode media =
        content.has("application/json")
            ? content.get("application/json")
            : content.properties().iterator().next().getValue();
    return media.has("schema") ? type(media.get("schema")) : "any";
  }

  static String type(JsonNode schema) {
    if (schema.has("$ref")) {
      String ref = schema.get("$ref").asString();
      return "#" + ref.substring(ref.lastIndexOf('/') + 1);
    }
    for (String combinator : List.of("oneOf", "anyOf")) {
      if (schema.has(combinator)) {
        List<String> parts = new ArrayList<>();
        schema.get(combinator).forEach(s -> parts.add(type(s)));
        return combinator + "(" + String.join("|", parts) + ")";
      }
    }
    String type = jsonType(schema.get("type"));
    if (type == null) {
      return schema.has("properties") ? "object" : "any";
    }
    if (type.equals("array")) {
      return "array<" + (schema.has("items") ? type(schema.get("items")) : "any") + ">";
    }
    if (type.equals("object") && schema.has("additionalProperties")) {
      JsonNode values = schema.get("additionalProperties");
      return "map<" + (values.isObject() && !values.isEmpty() ? type(values) : "any") + ">";
    }
    return schema.has("format") ? type + ":" + schema.get("format").asString() : type;
  }

  private static @Nullable String jsonType(@Nullable JsonNode type) {
    if (type == null || type.isNull()) {
      return null;
    }
    if (type.isString()) {
      return type.asString();
    }
    List<String> types = new ArrayList<>();
    type.forEach(t -> {
      if (!t.asString().equals("null")) {
        types.add(t.asString());
      }
    });
    return types.isEmpty() ? null : String.join("|", types);
  }
}
