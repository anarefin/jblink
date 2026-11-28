package com.jblink.ledger.integration.backup;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Where {@code pg_dump} connects, as the libpq environment ({@code PGHOST}, {@code PGPASSWORD},
 * ...). The password only ever travels in the child's environment, never on its command line, where
 * {@code ps} would show it.
 */
record PgConnection(
    String host, int port, String database, String user, String password, String sslMode) {

  private static final Pattern JDBC =
      Pattern.compile(
          "^jdbc:postgresql://(?<host>\\[[^]]+]|[^:/?,]+)(?::(?<port>\\d+))?/(?<db>[^?]+)"
              + "(?:\\?(?<query>.*))?$");

  /**
   * The connection of a single-host {@code jdbc:postgresql://host[:port]/database} URL.
   *
   * @throws IllegalArgumentException for any other URL (the message never echoes it)
   */
  static PgConnection fromJdbcUrl(String url, String user, String password) {
    Matcher m = JDBC.matcher(url.trim());
    if (!m.matches()) {
      throw new IllegalArgumentException(
          "the backup database URL must be jdbc:postgresql://host[:port]/database");
    }
    String host = m.group("host");
    if (host.startsWith("[")) {
      host = host.substring(1, host.length() - 1);
    }
    int port = m.group("port") == null ? 5432 : Integer.parseInt(m.group("port"));
    String database = URLDecoder.decode(m.group("db"), StandardCharsets.UTF_8);
    String sslMode = "";
    if (m.group("query") != null) {
      for (String pair : m.group("query").split("&", -1)) {
        if (pair.startsWith("sslmode=")) {
          sslMode = URLDecoder.decode(pair.substring(8), StandardCharsets.UTF_8);
        }
      }
    }
    return new PgConnection(host, port, database, user, password, sslMode);
  }

  /** The libpq variables for the child process. */
  Map<String, String> environment() {
    Map<String, String> env = new LinkedHashMap<>();
    env.put("PGHOST", host);
    env.put("PGPORT", Integer.toString(port));
    env.put("PGDATABASE", database);
    env.put("PGUSER", user);
    env.put("PGPASSWORD", password);
    env.put("PGCONNECT_TIMEOUT", "10");
    if (!sslMode.isEmpty()) {
      env.put("PGSSLMODE", sslMode);
    }
    return env;
  }

  @Override
  public String toString() {
    return "PgConnection[host=" + host + ", port=" + port + ", database=" + database + "]";
  }
}
