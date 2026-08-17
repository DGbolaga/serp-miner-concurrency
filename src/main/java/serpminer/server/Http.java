package serpminer.server;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** Small helpers so the handlers aren't full of stream boilerplate. */
public final class Http {

    public static final ObjectMapper JSON = new ObjectMapper();

    private Http() {}

    public static void json(HttpExchange ex, int status, Object body) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(body);
        ex.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        send(ex, status, bytes);
    }

    public static void text(HttpExchange ex, int status, String body) throws IOException {
        ex.getResponseHeaders().add("Content-Type", "text/plain; charset=utf-8");
        send(ex, status, body.getBytes(StandardCharsets.UTF_8));
    }

    public static void download(HttpExchange ex, String filename, String contentType, byte[] body)
            throws IOException {
        ex.getResponseHeaders().add("Content-Type", contentType);
        ex.getResponseHeaders().add("Content-Disposition", "attachment; filename=\"" + filename + "\"");
        send(ex, 200, body);
    }

    public static void send(HttpExchange ex, int status, byte[] bytes) throws IOException {
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    public static String readBody(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** Last path segment before any query string, e.g. /api/jobs/ab12/status -> status. */
    public static String[] segments(HttpExchange ex) {
        String path = ex.getRequestURI().getPath();
        return path.replaceAll("^/+|/+$", "").split("/");
    }

    public static String queryParam(HttpExchange ex, String key, String fallback) {
        String q = ex.getRequestURI().getQuery();
        if (q == null) return fallback;
        for (String pair : q.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).equals(key)) {
                return pair.substring(eq + 1);
            }
        }
        return fallback;
    }
}
