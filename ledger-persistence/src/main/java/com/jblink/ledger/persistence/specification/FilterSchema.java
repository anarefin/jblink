package com.jblink.ledger.persistence.specification;

import com.jblink.ledger.common.filter.FilterOperator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The per-entity field whitelist of 05 §13.2 (Jblink {@code validation.go:70}). Each entity
 * registers its fields once; {@link FilterCompiler} needs nothing else. Column names are code
 * constants, checked to be plain identifiers when registered, and never come from a request.
 */
public final class FilterSchema {

  private static final Pattern IDENTIFIER = Pattern.compile("[a-z_][a-z0-9_]*");

  /** A whitelisted field and what it compiles to. */
  public sealed interface Field permits Column, AnyOf, Lookup {
    String name();

    ColumnType type();
  }

  /** A field backed by one column. */
  public record Column(String name, String column, ColumnType type) implements Field {}

  /**
   * A virtual field that matches when any of its columns does, such as {@code balance_id} on
   * transactions ({@code source} or {@code destination}). It supports only {@link #OPERATORS} and
   * cannot be sorted on.
   */
  public record AnyOf(String name, List<String> columns, ColumnType type) implements Field {

    public static final Set<FilterOperator> OPERATORS =
        EnumSet.of(
            FilterOperator.EQ,
            FilterOperator.NE,
            FilterOperator.IN,
            FilterOperator.ISNULL,
            FilterOperator.ISNOTNULL);

    public AnyOf {
      columns = List.copyOf(columns);
    }
  }

  /**
   * A virtual field read from another table: it matches when any of {@code columns} holds the
   * {@code key} of a {@code table} row whose {@code column} matches, such as {@code indicator} on
   * transactions (the source or destination balance's indicator; Jblink {@code
   * buildIndicatorCondition}). Every operator of {@code type} applies; it cannot be sorted on.
   */
  public record Lookup(
      String name, List<String> columns, String table, String key, String column, ColumnType type)
      implements Field {

    public Lookup {
      columns = List.copyOf(columns);
    }
  }

  private final String entity;
  private final Map<String, Field> fields;
  private final String defaultSort;
  private final String tieBreaker;

  private FilterSchema(
      String entity, Map<String, Field> fields, String defaultSort, String tieBreaker) {
    this.entity = entity;
    this.fields = Map.copyOf(fields);
    this.defaultSort = defaultSort;
    this.tieBreaker = tieBreaker;
  }

  public static Builder builder(String entity) {
    return new Builder(entity);
  }

  /** The entity (table) name used in messages, such as {@code ledgers}. */
  public String entity() {
    return entity;
  }

  public Set<String> fieldNames() {
    return fields.keySet();
  }

  public Optional<Field> field(String name) {
    return Optional.ofNullable(fields.get(name));
  }

  /** The column sorted on when the request names none. */
  public String defaultSort() {
    return defaultSort;
  }

  /** A unique column appended to every ordering, so pages are stable. */
  public String tieBreaker() {
    return tieBreaker;
  }

  /** Registers an entity's fields. */
  public static final class Builder {

    private final String entity;
    private final Map<String, Field> fields = new LinkedHashMap<>();
    private String defaultSort = "created_at";
    private String tieBreaker = "id";

    private Builder(String entity) {
      this.entity = entity;
    }

    /** A field whose column has the same name. */
    public Builder column(String name, ColumnType type) {
      return column(name, name, type);
    }

    public Builder column(String name, String column, ColumnType type) {
      fields.put(name, new Column(name, identifier(column), type));
      return this;
    }

    /** A virtual field matching any of {@code columns}. */
    public Builder anyOf(String name, ColumnType type, String... columns) {
      fields.put(
          name, new AnyOf(name, List.of(columns).stream().map(Builder::identifier).toList(), type));
      return this;
    }

    /** A virtual field matching any of {@code columns} through {@code schema.table}. */
    public Builder lookup(
        String name,
        ColumnType type,
        String schema,
        String table,
        String key,
        String column,
        String... columns) {
      fields.put(
          name,
          new Lookup(
              name,
              List.of(columns).stream().map(Builder::identifier).toList(),
              identifier(schema) + "." + identifier(table),
              identifier(key),
              identifier(column),
              type));
      return this;
    }

    /** The JSONB {@code meta_data} field, which also enables {@code meta_data.<key>} paths. */
    public Builder metaData(String column) {
      return column("meta_data", column, ColumnType.JSONB);
    }

    public Builder defaultSort(String column) {
      this.defaultSort = identifier(column);
      return this;
    }

    public Builder tieBreaker(String column) {
      this.tieBreaker = identifier(column);
      return this;
    }

    public FilterSchema build() {
      return new FilterSchema(entity, fields, defaultSort, tieBreaker);
    }

    private static String identifier(String column) {
      if (!IDENTIFIER.matcher(column).matches()) {
        throw new IllegalArgumentException("not a plain SQL identifier: " + column);
      }
      return column;
    }
  }
}
