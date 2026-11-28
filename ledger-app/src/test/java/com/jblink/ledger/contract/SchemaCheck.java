package com.jblink.ledger.contract;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * Checks a JSON body against a schema of the published OpenAPI document: required properties
 * present, no undeclared property, and each value of the declared JSON type ({@code date-time}
 * strings must parse as RFC 3339). {@code null} is accepted anywhere, as nullability is not part of
 * the contract. Enough of JSON Schema for the Jblink contract fixtures (10 §4); not a validator.
 */
final class SchemaCheck {

  private final JsonNode document;

  SchemaCheck(JsonNode document) {
    this.document = document;
  }

  /** The JSON schema of one response ({@code "201"}, {@code "default"}, ...) of an operation. */
  JsonNode responseSchema(String operation, String status) {
    String[] parts = operation.split(" ", 2);
    JsonNode content =
        document
            .path("paths")
            .path(parts[1])
            .path(parts[0].toLowerCase(Locale.ROOT))
            .path("responses")
            .path(status)
            .path("content");
    JsonNode schema = content.path("application/json").path("schema");
    if (schema.isMissingNode()) {
      throw new IllegalArgumentException("no JSON response " + status + " for " + operation);
    }
    return schema;
  }

  List<String> problems(JsonNode schema, JsonNode value) {
    List<String> problems = new ArrayList<>();
    check(schema, value, "$", problems);
    return problems;
  }

  private void check(JsonNode schema, JsonNode value, String at, List<String> problems) {
    if (schema.has("$ref")) {
      String ref = schema.get("$ref").asString();
      check(
          document.path("components").path("schemas").path(ref.substring(ref.lastIndexOf('/') + 1)),
          value,
          at,
          problems);
      return;
    }
    if (value.isNull()) {
      return;
    }
    for (String combinator : List.of("oneOf", "anyOf")) {
      if (schema.has(combinator)) {
        List<String> best = null;
        for (JsonNode alternative : schema.get(combinator)) {
          List<String> attempt = new ArrayList<>();
          check(alternative, value, at, attempt);
          if (attempt.isEmpty()) {
            return;
          }
          best = best == null || attempt.size() < best.size() ? attempt : best;
        }
        problems.add(at + ": matches no " + combinator + " alternative");
        if (best != null) {
          problems.addAll(best);
        }
        return;
      }
    }
    String type = ApiContract.type(schema);
    if (type.equals("any")) {
      return;
    }
    if (type.equals("object") || type.startsWith("map<")) {
      checkObject(schema, value, at, problems);
    } else if (type.startsWith("array<")) {
      if (!value.isArray()) {
        problems.add(at + ": expected an array, got " + value.getNodeType());
        return;
      }
      for (int i = 0; i < value.size(); i++) {
        check(schema.path("items"), value.get(i), at + "[" + i + "]", problems);
      }
    } else if (type.startsWith("integer")) {
      expect(value.isIntegralNumber(), "an integer", value, at, problems);
    } else if (type.startsWith("number")) {
      expect(value.isNumber(), "a number", value, at, problems);
    } else if (type.startsWith("boolean")) {
      expect(value.isBoolean(), "a boolean", value, at, problems);
    } else if (type.startsWith("string")) {
      expect(value.isString(), "a string", value, at, problems);
      if (value.isString() && type.equals("string:date-time")) {
        try {
          OffsetDateTime.parse(value.asString());
        } catch (DateTimeParseException e) {
          problems.add(at + ": not an RFC 3339 timestamp: " + value.asString());
        }
      }
    }
  }

  private void checkObject(JsonNode schema, JsonNode value, String at, List<String> problems) {
    if (!value.isObject()) {
      problems.add(at + ": expected an object, got " + value.getNodeType());
      return;
    }
    for (JsonNode required : schema.path("required")) {
      if (!value.has(required.asString())) {
        problems.add(at + "." + required.asString() + ": required but absent");
      }
    }
    JsonNode properties = schema.path("properties");
    JsonNode additional = schema.path("additionalProperties");
    for (Map.Entry<String, JsonNode> field : value.properties()) {
      String child = at + "." + field.getKey();
      if (properties.has(field.getKey())) {
        check(properties.get(field.getKey()), field.getValue(), child, problems);
      } else if (additional.isObject()) {
        check(additional, field.getValue(), child, problems);
      } else if (!properties.isEmpty() || additional.isBoolean() && !additional.asBoolean()) {
        problems.add(child + ": not a property of the schema");
      }
    }
  }

  private static void expect(
      boolean ok, String what, JsonNode value, String at, List<String> problems) {
    if (!ok) {
      problems.add(at + ": expected " + what + ", got " + value.getNodeType() + " " + value);
    }
  }
}
