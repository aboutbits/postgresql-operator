package it.aboutbits.postgresql.core;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.StringJoiner;
import org.jspecify.annotations.NullMarked;

/// Builds the PostgreSQL JDBC URL of a database.
///
/// pgJDBC URL-decodes the database name and the value of each parameter, but not the key, and a `?` starts the
/// parameters. So the URL encodes the database name, as the exact inverse of that decode. Without it, a database
/// name such as `a/b`, `100%` or `a?ssl=false` gives no connection, the wrong database, or a parameter of the
/// connection.
@NullMarked
public final class JdbcUrl {
    /// The URL `jdbc:postgresql://<host>:<port>/<database>`, with the database name URL-encoded.
    public static String of(String host, int port, String database) {
        return "jdbc:postgresql://%s:%d/%s".formatted(host, port, encode(database));
    }

    /// The URL of [#of(String, int, String)], with the parameters as its query, as the status of a `ClusterConnection`
    /// shows it. Each key and value is URL-encoded, but pgJDBC decodes only the value.
    public static String of(String host, int port, String database, Map<String, String> parameters) {
        var url = of(host, port, database);

        if (parameters.isEmpty()) {
            return url;
        }

        var query = new StringJoiner("&", url + "?", "");
        parameters.forEach((key, value) -> query.add(encode(key) + "=" + encode(value)));

        return query.toString();
    }

    /// URL-encodes a part of the URL with UTF-8. A space becomes `%20` and not `+`: pgJDBC decodes both to a space,
    /// and `%20` reads clearly in the status of a `ClusterConnection`.
    static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private JdbcUrl() {}
}
