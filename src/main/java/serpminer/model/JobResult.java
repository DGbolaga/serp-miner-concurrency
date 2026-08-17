package serpminer.model;

import java.util.ArrayList;
import java.util.List;

/** Everything the UI needs once a job finishes: rankings, papers, and timings. */
public class JobResult {

    /** One row of the ranked table: a feature or heading and how many papers had it. */
    public static class Ranked {
        public String name;
        public int count;
        public double percentage;
        /** Analysis B only: 1 for a section, 2+ for a sub-section. */
        public int depth;

        public Ranked() {}

        public Ranked(String name, int count, double percentage, int depth) {
            this.name = name;
            this.count = count;
            this.percentage = percentage;
            this.depth = depth;
        }
    }

    /** Analysis A only: which features one paper turned out to have. */
    public static class MatrixRow {
        public String paperId;
        public String title;
        public List<String> featureNames = new ArrayList<>();

        public MatrixRow() {}

        public MatrixRow(String paperId, String title, List<String> featureNames) {
            this.paperId = paperId;
            this.title = title;
            this.featureNames = featureNames;
        }
    }

    public String analysis;
    public String query;
    public int paperCount;
    public int fetchThreads;
    public int extractThreads;

    public List<Ranked> ranked = new ArrayList<>();
    public List<Paper> papers = new ArrayList<>();
    public List<MatrixRow> matrix = new ArrayList<>();
    /** Column order for the matrix, so the grid lines up with the ranking. */
    public List<String> columns = new ArrayList<>();

    public int found;
    public int extracted;
    public int failed;

    public long elapsedMs;
    /** Set only when the same job was also run single threaded. */
    public Long sequentialMs;
    public Double speedup;
}
