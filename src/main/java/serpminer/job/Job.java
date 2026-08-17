package serpminer.job;

import serpminer.model.JobResult;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * One run of the pipeline: its parameters, its live counters, and its result.
 *
 * Counters are AtomicInteger because worker threads bump them while the HTTP
 * status endpoint reads them - two different thread pools touching the same
 * fields, with no lock between them.
 */
public class Job {

    public enum State { QUEUED, RUNNING, DONE, FAILED }

    public final String id;
    public final String analysis;
    public final String query;
    public final int paperCount;
    public final int fetchThreads;
    public final int extractThreads;
    public final boolean sequential;

    // volatile: written by the worker thread, read by HTTP threads. Without it
    // a poller can keep seeing RUNNING forever after the job has finished.
    public volatile State state = State.QUEUED;
    public volatile String error;

    public final AtomicInteger found = new AtomicInteger();
    public final AtomicInteger fetched = new AtomicInteger();
    public final AtomicInteger extracted = new AtomicInteger();
    public final AtomicInteger failed = new AtomicInteger();

    public volatile long startedAt;
    public volatile long finishedAt;
    public volatile JobResult result;

    /** Set by the UI's stop button; workers check it between items. */
    public volatile boolean cancelled;

    public Job(String id, String analysis, String query, int paperCount,
               int fetchThreads, int extractThreads, boolean sequential) {
        this.id = id;
        this.analysis = analysis;
        this.query = query;
        this.paperCount = paperCount;
        this.fetchThreads = fetchThreads;
        this.extractThreads = extractThreads;
        this.sequential = sequential;
    }

    public long elapsedMs() {
        if (startedAt == 0) return 0;
        long end = finishedAt > 0 ? finishedAt : System.currentTimeMillis();
        return end - startedAt;
    }
}
