package serpminer.net;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/**
 * Every outbound request goes through here, so politeness and retries live in
 * one place rather than being scattered through the pipeline.
 *
 * A Semaphore per host caps how many requests are in flight at once. Without it
 * a 12-thread fetch pool would open 12 simultaneous connections to arXiv, which
 * is exactly the behaviour their rate limiting is designed to stop.
 */
public class HttpFetcher {

    private static final int MAX_RETRIES = 2;
    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    private final HttpClient client;
    private final String userAgent;
    private final int permitsPerHost;
    private final long arxivDelayMs;

    /** One semaphore per hostname, created on first use. */
    private final Map<String, Semaphore> hostLimits = new ConcurrentHashMap<>();

    /** arXiv asks for ~1 request every 3s, so serialise the wait per host. */
    private final Map<String, Object> hostClocks = new ConcurrentHashMap<>();
    private final Map<String, Long> lastCallAt = new ConcurrentHashMap<>();

    public HttpFetcher(String contactEmail, int permitsPerHost, long arxivDelayMs) {
        this.userAgent = "serp-miner/1.0 (university coursework; mailto:" + contactEmail + ")";
        this.permitsPerHost = permitsPerHost;
        this.arxivDelayMs = arxivDelayMs;
        this.client = HttpClient.newBuilder()
                .connectTimeout(TIMEOUT)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    public String getString(String url) throws IOException, InterruptedException {
        return withPoliteness(url, () -> {
            HttpResponse<String> r = client.send(request(url), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() / 100 != 2) {
                throw new IOException("HTTP " + r.statusCode() + " from " + url);
            }
            return r.body();
        });
    }

    /** Streams a PDF to a temp file rather than holding it in memory. */
    public Path download(String url, String prefix) throws IOException, InterruptedException {
        return withPoliteness(url, () -> {
            Path tmp = Files.createTempFile(prefix, ".pdf");
            HttpResponse<InputStream> r =
                    client.send(request(url), HttpResponse.BodyHandlers.ofInputStream());
            if (r.statusCode() / 100 != 2) {
                Files.deleteIfExists(tmp);
                throw new IOException("HTTP " + r.statusCode() + " from " + url);
            }
            try (InputStream in = r.body()) {
                Files.copy(in, tmp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            return tmp;
        });
    }

    private HttpRequest request(String url) {
        return HttpRequest.newBuilder(URI.create(url))
                .timeout(TIMEOUT)
                .header("User-Agent", userAgent)
                .header("Accept", "*/*")
                .GET()
                .build();
    }

    /** Holds a host permit, applies the arXiv delay, and retries with backoff. */
    private <T> T withPoliteness(String url, Call<T> call) throws IOException, InterruptedException {
        String host = URI.create(url).getHost();
        Semaphore limit = hostLimits.computeIfAbsent(host, h -> new Semaphore(permitsPerHost, true));

        limit.acquire();
        try {
            // The 3-second spacing applies to the arXiv *API* host only.
            //
            // arXiv's rate-limit guidance is about export.arxiv.org, the query
            // service. Applying the same delay to bulk PDF downloads from
            // arxiv.org would serialise every download 3 seconds apart, making
            // the fetch pool pointless and any speedup measurement meaningless.
            // Downloads stay polite through the semaphore instead: at most
            // `permitsPerHost` in flight at once.
            if (host != null && host.startsWith("export.arxiv.org")) {
                throttle(host);
            }
            IOException last = null;
            for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
                try {
                    return call.run();
                } catch (IOException e) {
                    last = e;
                    if (attempt < MAX_RETRIES) {
                        // Backoff doubles each time: 500ms, then 1000ms.
                        Thread.sleep(500L * (1L << attempt));
                    }
                }
            }
            throw last;
        } finally {
            limit.release();
        }
    }

    /**
     * Space out calls to one host.
     *
     * Synchronised on a per-host lock object so two threads can't both decide
     * "enough time has passed" from the same stale timestamp.
     */
    private void throttle(String host) throws InterruptedException {
        Object lock = hostClocks.computeIfAbsent(host, h -> new Object());
        long wait;
        synchronized (lock) {
            long now = System.currentTimeMillis();
            long last = lastCallAt.getOrDefault(host, 0L);
            wait = Math.max(0, arxivDelayMs - (now - last));
            lastCallAt.put(host, now + wait);
        }
        if (wait > 0) Thread.sleep(wait);
    }

    @FunctionalInterface
    private interface Call<T> {
        T run() throws IOException, InterruptedException;
    }
}
