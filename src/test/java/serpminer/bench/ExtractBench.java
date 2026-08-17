package serpminer.bench;

import serpminer.agg.Aggregator;
import serpminer.extract.HeadingExtractor;
import serpminer.model.Paper;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * Measures how stage 3 scales with thread count, with the network removed.
 *
 * The full pipeline's speedup is dominated by download time and by the
 * per-host semaphore, which hides whether the threading itself works. This
 * harness parses PDFs that are already on disk, so the only variable is how
 * many threads are doing the parsing.
 *
 * Not a unit test - it lives in test sources so it stays out of the shipped
 * jar, and it takes a directory argument, so surefire never runs it.
 *
 * Usage:
 *   mvn test-compile
 *   java -cp target/serp-miner.jar:target/test-classes \
 *        serpminer.bench.ExtractBench <directory-of-pdfs>
 */
public class ExtractBench {

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("usage: ExtractBench <directory-of-pdfs>");
            System.exit(2);
        }

        Path corpus = Path.of(args[0]);
        List<Path> originals = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(corpus, "*.pdf")) {
            for (Path p : ds) originals.add(p);
        }
        Collections.sort(originals);
        if (originals.isEmpty()) {
            System.err.println("no PDFs found in " + corpus);
            System.exit(2);
        }

        System.out.println("corpus: " + originals.size() + " PDFs");
        System.out.println("cores : " + Runtime.getRuntime().availableProcessors());
        System.out.println();

        // Warm up the JIT and the page cache so trial 1 is not unfairly slow.
        run(originals, 4);

        int[] threadCounts = {1, 2, 4, 8};
        Map<Integer, Long> timings = new LinkedHashMap<>();
        for (int t : threadCounts) {
            long best = Long.MAX_VALUE;
            // Best of three: the shortest run is the one least disturbed by
            // background load, so it is the fairest comparison between counts.
            for (int rep = 0; rep < 3; rep++) {
                best = Math.min(best, run(originals, t));
            }
            timings.put(t, best);
            System.out.printf("threads=%-2d  %6d ms%n", t, best);
        }

        long base = timings.get(1);
        System.out.println();
        System.out.println("threads,ms,speedup");
        for (Map.Entry<Integer, Long> e : timings.entrySet()) {
            System.out.printf("%d,%d,%.2f%n", e.getKey(), e.getValue(), base / (double) e.getValue());
        }
    }

    /** One trial: fresh copies, N threads, parse everything, return elapsed ms. */
    private static long run(List<Path> originals, int threads) throws Exception {
        // HeadingExtractor deletes the file it parses, so every trial needs
        // its own copies or the second trial would find nothing to read.
        Path work = Files.createTempDirectory("bench-");
        List<Paper> papers = new ArrayList<>();
        for (int i = 0; i < originals.size(); i++) {
            Path copy = work.resolve(i + ".pdf");
            Files.copy(originals.get(i), copy, StandardCopyOption.REPLACE_EXISTING);
            Paper p = new Paper("P" + i, originals.get(i).getFileName().toString(), 2024, "");
            p.pdfPath = copy.toString();
            papers.add(p);
        }

        Aggregator agg = new Aggregator();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch done = new CountDownLatch(papers.size());

        long start = System.nanoTime();
        for (Paper p : papers) {
            pool.submit(() -> {
                try {
                    new HeadingExtractor(agg).extract(p);
                } catch (Exception ignored) {
                    // A failed parse still counts as finished for timing.
                } finally {
                    done.countDown();
                }
            });
        }
        done.await();
        long ms = (System.nanoTime() - start) / 1_000_000;

        pool.shutdown();
        pool.awaitTermination(1, TimeUnit.MINUTES);
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(work)) {
            for (Path p : ds) Files.deleteIfExists(p);
        }
        Files.deleteIfExists(work);
        return ms;
    }
}
