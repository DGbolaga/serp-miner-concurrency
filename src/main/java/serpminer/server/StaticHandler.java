package serpminer.server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;

/** Serves the UI from src/main/resources/web, so the jar is self-contained. */
public class StaticHandler implements HttpHandler {

    private static final Map<String, String> TYPES = Map.of(
            "html", "text/html; charset=utf-8",
            "css", "text/css; charset=utf-8",
            "js", "application/javascript; charset=utf-8",
            "json", "application/json; charset=utf-8",
            "svg", "image/svg+xml",
            "ico", "image/x-icon");

    @Override
    public void handle(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        if (path.equals("/") || path.isEmpty()) path = "/index.html";

        // Refuse traversal outright rather than trying to normalise it.
        if (path.contains("..")) {
            Http.text(ex, 400, "Bad path.");
            return;
        }

        try (InputStream in = getClass().getResourceAsStream("/web" + path)) {
            if (in == null) {
                Http.text(ex, 404, "Not found.");
                return;
            }
            byte[] body = in.readAllBytes();
            ex.getResponseHeaders().add("Content-Type", typeOf(path));
            Http.send(ex, 200, body);
        }
    }

    private static String typeOf(String path) {
        int dot = path.lastIndexOf('.');
        String ext = dot >= 0 ? path.substring(dot + 1).toLowerCase() : "";
        return TYPES.getOrDefault(ext, "application/octet-stream");
    }
}
