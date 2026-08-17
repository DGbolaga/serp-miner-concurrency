package serpminer.job;

import serpminer.net.HttpFetcher;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Holds every job that has been submitted and runs each one on a background
 * thread, so the HTTP request that started it can return immediately.
 */
public class JobManager {

    /** In-memory only. Restarting the server forgets everything, by design. */
    private final Map<String, Job> jobs = new ConcurrentHashMap<>();

    /**
     * Runs whole pipelines, one thread each. Separate from the pools inside a
     * pipeline - this one only exists so /api/jobs can return a jobId at once
     * rather than blocking for the length of the run.
     */
    private final ExecutorService runners = Executors.newFixedThreadPool(4);

    private final Pipeline pipeline;

    public JobManager(HttpFetcher http, String email) {
        this.pipeline = new Pipeline(http, email);
    }

    public Job submit(String analysis, String query, int paperCount,
                      int fetchThreads, int extractThreads, boolean sequential) {

        String id = UUID.randomUUID().toString().substring(0, 8);
        Job job = new Job(id, analysis, query, paperCount, fetchThreads, extractThreads, sequential);
        jobs.put(id, job);

        runners.submit(() -> {
            job.state = Job.State.RUNNING;
            job.startedAt = System.currentTimeMillis();
            try {
                job.result = pipeline.run(job);
                job.state = Job.State.DONE;
            } catch (Exception e) {
                job.error = e.getMessage() == null ? e.toString() : e.getMessage();
                job.state = Job.State.FAILED;
            } finally {
                job.finishedAt = System.currentTimeMillis();
            }
        });

        return job;
    }

    public Job get(String id) {
        return jobs.get(id);
    }

    public void cancel(String id) {
        Job job = jobs.get(id);
        if (job != null) job.cancelled = true;
    }

    public void shutdown() {
        runners.shutdownNow();
    }
}
