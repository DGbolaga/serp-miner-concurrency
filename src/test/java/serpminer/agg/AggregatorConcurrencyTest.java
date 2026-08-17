package serpminer.agg;

import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The aggregator is the only object every extract worker writes to at once, so
 * it is the one place a race would actually cost us results.
 *
 * Repeated 50 times because a race that only fires occasionally is exactly the
 * kind this is meant to catch - one passing run proves nothing.
 */
class AggregatorConcurrencyTest {

    private static final int THREADS = 8;
    private static final int PER_THREAD = 1000;

    @RepeatedTest(50)
    void concurrentWritesProduceExactCounts() throws Exception {
        Aggregator agg = new Aggregator();

        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(THREADS);

        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        try {
            for (int t = 0; t < THREADS; t++) {
                final int threadNo = t;
                pool.submit(() -> {
                    try {
                        // Release them together, so the writes genuinely overlap.
                        startGate.await();
                        for (int i = 0; i < PER_THREAD; i++) {
                            agg.record("shared-item", "paper-" + threadNo + "-" + i);
                            agg.record("thread-" + threadNo, "paper-" + threadNo + "-" + i);
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }

            startGate.countDown();
            assertTrue(done.await(30, TimeUnit.SECONDS), "workers finished");

            assertEquals(THREADS * PER_THREAD, agg.countFor("shared-item"),
                    "every distinct paper id counted exactly once");

            for (int t = 0; t < THREADS; t++) {
                assertEquals(PER_THREAD, agg.countFor("thread-" + t));
            }

            assertEquals(THREADS + 1, agg.distinctItems());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void theSamePaperRecordedTwiceStillCountsOnce() {
        Aggregator agg = new Aggregator();
        agg.record("gps", "P1");
        agg.record("gps", "P1");
        agg.record("gps", "P2");

        assertEquals(2, agg.countFor("gps"));
    }

    @Test
    void rankingIsHighestFirstThenAlphabetical() {
        Aggregator agg = new Aggregator();
        agg.record("beta", "P1");
        agg.record("beta", "P2");
        agg.record("alpha", "P1");
        agg.record("alpha", "P2");
        agg.record("gamma", "P1");

        var ranked = agg.ranked();
        assertEquals("alpha", ranked.get(0).getKey(), "ties break alphabetically");
        assertEquals("beta", ranked.get(1).getKey());
        assertEquals("gamma", ranked.get(2).getKey());
    }
}
