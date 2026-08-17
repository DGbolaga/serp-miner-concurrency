package serpminer.extract;

import serpminer.model.Paper;

/** Stage 3. Reads one paper and records what it found into the aggregator. */
public interface Extractor {
    void extract(Paper paper) throws Exception;
}
