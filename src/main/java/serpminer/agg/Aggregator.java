package serpminer.agg;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The shared result table. Every extract worker writes into this at once.
 *
 * Maps a feature or heading to the set of paper IDs that had it. Storing IDs
 * rather than a counter makes it naturally idempotent - a paper that mentions
 * "GPS" four times still counts once, with no extra bookkeeping.
 */
public class Aggregator {

    private final Map<String, Set<String>> hits = new ConcurrentHashMap<>();
    private final Map<String, Integer> depths = new ConcurrentHashMap<>();

    /**
     * Record that one paper had one item.
     *
     * computeIfAbsent plus newKeySet is the whole trick: the map creates the set
     * atomically for the first thread to arrive, and every later thread adds to
     * that same concurrent set. No synchronized block, no lost entries.
     */
    public void record(String item, String paperId) {
        hits.computeIfAbsent(item, k -> ConcurrentHashMap.newKeySet()).add(paperId);
    }

    public void record(String item, String paperId, int depth) {
        record(item, paperId);
        depths.merge(item, depth, Math::min);
    }

    public int countFor(String item) {
        Set<String> s = hits.get(item);
        return s == null ? 0 : s.size();
    }

    public Set<String> itemsFor(String paperId) {
        Set<String> out = ConcurrentHashMap.newKeySet();
        for (Map.Entry<String, Set<String>> e : hits.entrySet()) {
            if (e.getValue().contains(paperId)) out.add(e.getKey());
        }
        return out;
    }

    /** Highest count first, then alphabetical so equal counts have a stable order. */
    public List<Map.Entry<String, Integer>> ranked() {
        List<Map.Entry<String, Integer>> out = new ArrayList<>();
        for (Map.Entry<String, Set<String>> e : hits.entrySet()) {
            out.add(Map.entry(e.getKey(), e.getValue().size()));
        }
        out.sort(Comparator
                .comparingInt((Map.Entry<String, Integer> e) -> e.getValue()).reversed()
                .thenComparing(Map.Entry::getKey));
        return out;
    }

    public int depthOf(String item) {
        return depths.getOrDefault(item, 1);
    }

    public int distinctItems() {
        return hits.size();
    }
}
