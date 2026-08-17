package serpminer;

import com.sun.net.httpserver.HttpServer;
import serpminer.job.JobManager;
import serpminer.net.HttpFetcher;
import serpminer.server.Http;
import serpminer.server.JobHandler;
import serpminer.server.StaticHandler;

import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Executors;

/** Entry point: loads config, wires the handlers, and starts the JDK HTTP server. */
public class Main {

    public static void main(String[] args) throws Exception {
        Properties config = loadConfig();

        String email = config.getProperty("contact.email", "unknown@example.com");
        int permits = Integer.parseInt(config.getProperty("host.permits", "3"));
        long arxivDelay = Long.parseLong(config.getProperty("arxiv.delayMs", "3000"));

        // Hosting platforms inject PORT; default to 8080 locally.
        int port = Integer.parseInt(
                System.getenv().getOrDefault("PORT", config.getProperty("server.port", "8080")));

        HttpFetcher http = new HttpFetcher(email, permits, arxivDelay);
        JobManager jobs = new JobManager(http, email);

        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);

        // A pool, not the default null executor - with null, every request is
        // handled on a single dispatch thread and the UI's 400ms polling would
        // queue behind long export writes.
        server.setExecutor(Executors.newFixedThreadPool(8));

        server.createContext("/api/jobs", new JobHandler(jobs));
        server.createContext("/api/health", ex -> Http.json(ex, 200, Map.of(
                "status", "ok",
                "defaults", Map.of(
                        "paperCount", config.getProperty("default.paperCount", "12"),
                        "fetchThreads", config.getProperty("default.fetchThreads", "6"),
                        "extractThreads", config.getProperty("default.extractThreads", "4")))));
        server.createContext("/", new StaticHandler());

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            jobs.shutdown();
            server.stop(0);
        }));

        server.start();
        System.out.println();
        System.out.println("  serp-miner running at  http://localhost:" + port);
        System.out.println("  contact email          " + email);
        System.out.println("  press Ctrl-C to stop");
        System.out.println();
    }

    /**
     * config.properties from the working directory if present, otherwise the
     * copy on the classpath. The file wins so a deployment can override it
     * without rebuilding the jar.
     */
    private static Properties loadConfig() {
        Properties p = new Properties();
        try (InputStream in = Main.class.getResourceAsStream("/config.properties")) {
            if (in != null) p.load(in);
        } catch (Exception ignored) {
            // Defaults below cover it.
        }
        Path external = Path.of("config.properties");
        if (Files.exists(external)) {
            try (InputStream in = Files.newInputStream(external)) {
                p.load(in);
            } catch (Exception ignored) {
                // Keep whatever loaded from the classpath.
            }
        }
        return p;
    }
}
