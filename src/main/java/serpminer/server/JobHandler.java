package serpminer.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import serpminer.job.Job;
import serpminer.job.JobManager;
import serpminer.model.JobResult;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** Routes everything under /api/jobs: create, poll, results, export, stop. */
public class JobHandler implements HttpHandler {

    private final JobManager jobs;

    public JobHandler(JobManager jobs) {
        this.jobs = jobs;
    }

    @Override
    public void handle(HttpExchange ex) throws IOException {
        try {
            String[] parts = Http.segments(ex);   // api / jobs / {id} / {action}
            String method = ex.getRequestMethod();

            if (parts.length == 2 && method.equals("POST")) {
                create(ex);
                return;
            }
            if (parts.length >= 3) {
                Job job = jobs.get(parts[2]);
                if (job == null) {
                    Http.text(ex, 404, "No job with that id. It may have been lost on a restart.");
                    return;
                }
                String action = parts.length > 3 ? parts[3] : "";
                switch (action) {
                    case "status" -> status(ex, job);
                    case "results" -> results(ex, job);
                    case "export" -> export(ex, job);
                    case "stop" -> { jobs.cancel(job.id); Http.text(ex, 200, "stopping"); }
                    default -> Http.text(ex, 404, "Unknown action.");
                }
                return;
            }
            Http.text(ex, 405, "Method not allowed.");
        } catch (Exception e) {
            Http.text(ex, 500, "Server error: " + e.getMessage());
        }
    }

    private void create(HttpExchange ex) throws IOException {
        JsonNode body;
        try {
            body = Http.JSON.readTree(Http.readBody(ex));
        } catch (Exception e) {
            Http.text(ex, 400, "Body must be JSON.");
            return;
        }

        String analysis = body.path("analysis").asText("features");
        if (!analysis.equals("features") && !analysis.equals("headings")) {
            Http.text(ex, 400, "analysis must be 'features' or 'headings'.");
            return;
        }

        String query = body.path("query").asText("").trim();
        if (query.isEmpty()) {
            Http.text(ex, 400, "query cannot be empty.");
            return;
        }

        int paperCount = clamp(body.path("paperCount").asInt(12), 1, 100);
        int fetchThreads = clamp(body.path("fetchThreads").asInt(6), 1, 32);
        int extractThreads = clamp(body.path("extractThreads").asInt(4), 1, 32);
        boolean sequential = body.path("sequential").asBoolean(false);

        Job job = jobs.submit(analysis, query, paperCount, fetchThreads, extractThreads, sequential);
        Http.json(ex, 202, Map.of("jobId", job.id));
    }

    private void status(HttpExchange ex, Job job) throws IOException {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("state", job.state.name());
        out.put("found", job.found.get());
        out.put("fetched", job.fetched.get());
        out.put("extracted", job.extracted.get());
        out.put("failed", job.failed.get());
        out.put("elapsedMs", job.elapsedMs());
        if (job.error != null) out.put("error", job.error);
        Http.json(ex, 200, out);
    }

    private void results(HttpExchange ex, Job job) throws IOException {
        if (job.state == Job.State.FAILED) {
            Http.text(ex, 409, job.error == null ? "Job failed." : job.error);
            return;
        }
        if (job.result == null) {
            Http.text(ex, 409, "Job is still running.");
            return;
        }
        Http.json(ex, 200, job.result);
    }

    private void export(HttpExchange ex, Job job) throws IOException {
        if (job.result == null) {
            Http.text(ex, 409, "Nothing to export yet.");
            return;
        }
        String format = Http.queryParam(ex, "format", "csv");

        if (format.equals("json")) {
            Http.download(ex, "serp-miner-" + job.id + ".json", "application/json",
                    Http.JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(job.result));
            return;
        }

        StringBuilder csv = new StringBuilder("rank,name,count,percentage\n");
        int rank = 1;
        for (JobResult.Ranked r : job.result.ranked) {
            csv.append(rank++).append(',')
               .append(quote(r.name)).append(',')
               .append(r.count).append(',')
               .append(r.percentage).append('\n');
        }
        Http.download(ex, "serp-miner-" + job.id + ".csv", "text/csv",
                csv.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** RFC 4180: wrap in quotes and double any internal quote. */
    private static String quote(String s) {
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
