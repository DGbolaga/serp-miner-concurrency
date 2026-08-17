package serpminer.job;

import serpminer.agg.Aggregator;
import serpminer.extract.Extractor;
import serpminer.extract.FeatureExtractor;
import serpminer.extract.HeadingExtractor;
import serpminer.model.JobResult;
import serpminer.model.Paper;
import serpminer.net.HttpFetcher;
import serpminer.source.ArxivSource;
import serpminer.source.OpenAlexSource;
import serpminer.source.PaperSource;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * The three-stage producer-consumer pipeline: search, fetch, extract.
 *
 * Stage 2 and stage 3 are separate thread pools joined by a bounded queue, so
 * downloading and parsing overlap. The queue's bound is what stops fast
 * downloaders from filling memory when parsing is the slower half.
 */
public class Pipeline {

    /** Queue capacity. Small on purpose - it is the backpressure mechanism. */
    private static final int QUEUE_CAPACITY = 32;

    /**
     * Sentinel that tells an extract worker to stop.
     *
     * One is queued per worker after the last real paper. A worker that takes a
     * pill exits without consuming anyone else's, so every thread gets exactly
     * one and the pool drains cleanly. The alternative - interrupting threads -
     * risks killing a worker mid-parse.
     */
    private static final Paper POISON = new Paper("__POISON__", "", null, "");

    private final HttpFetcher http;
    private final String email;

    public Pipeline(HttpFetcher http, String email) {
        this.http = http;
        this.email = email;
    }

    public JobResult run(Job job) throws Exception {
        boolean isFeatures = "features".equals(job.analysis);

        PaperSource source = isFeatures
                ? new OpenAlexSource(http, email)
                : new ArxivSource(http);

        // Stage 1: one call, on this thread. Nothing to parallelise here.
        List<Paper> papers = source.search(job.query, job.paperCount);
        job.found.set(papers.size());
        if (papers.isEmpty()) {
            throw new IllegalStateException(
                    "The search returned no papers. Try a broader query.");
        }

        Aggregator aggregator = new Aggregator();
        long start = System.currentTimeMillis();
        runConcurrent(job, papers, aggregator, isFeatures);
        long concurrentMs = System.currentTimeMillis() - start;

        JobResult result = buildResult(job, papers, aggregator, isFeatures);
        result.elapsedMs = concurrentMs;

        // The comparison run reuses the same search results, so both modes do
        // identical work and the only variable is the concurrency.
        if (job.sequential && !job.cancelled) {
            Aggregator seqAgg = new Aggregator();
            long seqStart = System.currentTimeMillis();
            runSequential(job, papers, seqAgg, isFeatures);
            result.sequentialMs = System.currentTimeMillis() - seqStart;
            if (concurrentMs > 0) {
                result.speedup = Math.round((result.sequentialMs / (double) concurrentMs) * 10.0) / 10.0;
            }
        }
        return result;
    }

    // ---------------------------------------------------------------- threaded

    private void runConcurrent(Job job, List<Paper> papers, Aggregator aggregator, boolean isFeatures)
            throws Exception {

        BlockingQueue<Paper> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
        ExecutorService fetchPool = Executors.newFixedThreadPool(job.fetchThreads);
        ExecutorService extractPool = Executors.newFixedThreadPool(job.extractThreads);

        // Lets the caller wait for every consumer to finish, which shutdown()
        // alone would not tell us - tasks can still be mid-parse.
        CountDownLatch extractorsDone = new CountDownLatch(job.extractThreads);

        for (int i = 0; i < job.extractThreads; i++) {
            extractPool.submit(() -> consume(job, queue, newExtractor(aggregator, isFeatures), extractorsDone));
        }

        for (Paper p : papers) {
            fetchPool.submit(() -> {
                if (job.cancelled) return;
                try {
                    fetchOne(p, isFeatures);
                    job.fetched.incrementAndGet();
                    // put() blocks when the queue is full - this is where a fast
                    // fetcher waits for the extractors to catch up.
                    queue.put(p);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (Exception e) {
                    // One bad paper must not end the job.
                    job.failed.incrementAndGet();
                }
            });
        }

        fetchPool.shutdown();
        fetchPool.awaitTermination(10, TimeUnit.MINUTES);

        // Only now that no more real papers can arrive, one pill per consumer.
        for (int i = 0; i < job.extractThreads; i++) {
            queue.put(POISON);
        }

        extractorsDone.await();
        extractPool.shutdown();
        extractPool.awaitTermination(2, TimeUnit.MINUTES);
    }

    private void consume(Job job, BlockingQueue<Paper> queue, Extractor extractor, CountDownLatch done) {
        try {
            while (true) {
                Paper p = queue.take();
                if (p == POISON) return;
                if (job.cancelled) continue;
                try {
                    extractor.extract(p);
                    job.extracted.incrementAndGet();
                } catch (Exception e) {
                    job.failed.incrementAndGet();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            done.countDown();
        }
    }

    // -------------------------------------------------------------- sequential

    /** Identical stages, one thread, no pools and no queue. The control group. */
    private void runSequential(Job job, List<Paper> papers, Aggregator aggregator, boolean isFeatures) {
        Extractor extractor = newExtractor(aggregator, isFeatures);
        for (Paper p : papers) {
            if (job.cancelled) return;
            try {
                fetchOne(p, isFeatures);
                extractor.extract(p);
            } catch (Exception e) {
                // Counted in the threaded pass already; ignore here so the
                // comparison measures time, not failures twice.
            }
        }
    }

    // ------------------------------------------------------------------ shared

    /**
     * Stage 2 for one paper.
     *
     * Analysis A has nothing to download - OpenAlex already returned the
     * abstract inline, so the "fetch" is just the in-memory reconstruction done
     * at search time. Analysis B pulls the PDF.
     */
    private void fetchOne(Paper p, boolean isFeatures) throws Exception {
        if (isFeatures) return;
        Path pdf = http.download(p.sourceUrl, "serpminer-");
        p.pdfPath = pdf.toString();
    }

    private Extractor newExtractor(Aggregator aggregator, boolean isFeatures) {
        return isFeatures ? new FeatureExtractor(aggregator) : new HeadingExtractor(aggregator);
    }

    private JobResult buildResult(Job job, List<Paper> papers, Aggregator aggregator, boolean isFeatures) {
        JobResult r = new JobResult();
        r.analysis = job.analysis;
        r.query = job.query;
        r.paperCount = job.paperCount;
        r.fetchThreads = job.fetchThreads;
        r.extractThreads = job.extractThreads;
        r.found = papers.size();
        r.extracted = job.extracted.get();
        r.failed = job.failed.get();
        r.papers = papers;

        int denominator = Math.max(1, papers.size() - job.failed.get());

        for (Map.Entry<String, Integer> e : aggregator.ranked()) {
            double pct = Math.round((e.getValue() * 1000.0) / denominator) / 10.0;
            r.ranked.add(new JobResult.Ranked(e.getKey(), e.getValue(), pct, aggregator.depthOf(e.getKey())));
        }

        if (isFeatures) {
            // Columns follow the ranking so the densest features sit left.
            for (JobResult.Ranked ranked : r.ranked) r.columns.add(ranked.name);
            for (Paper p : papers) {
                List<String> found = new ArrayList<>(aggregator.itemsFor(p.id));
                r.matrix.add(new JobResult.MatrixRow(p.id, p.title, found));
            }
        }
        return r;
    }
}
