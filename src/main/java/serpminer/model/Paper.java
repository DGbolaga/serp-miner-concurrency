package serpminer.model;

/**
 * One paper as it moves through the pipeline. Stage 2 fills in either the
 * abstract (analysis A) or a downloaded PDF path (analysis B).
 */
public class Paper {

    public String id;
    public String title;
    public Integer year;
    public String sourceUrl;

    /** Analysis A: reconstructed from the OpenAlex inverted index. */
    public String abstractText;

    /** Analysis B: local temp file holding the downloaded PDF. */
    public String pdfPath;

    public Paper() {}

    public Paper(String id, String title, Integer year, String sourceUrl) {
        this.id = id;
        this.title = title;
        this.year = year;
        this.sourceUrl = sourceUrl;
    }

    /** Title plus abstract, lowercased - what the feature matcher searches. */
    public String searchableText() {
        String t = title == null ? "" : title;
        String a = abstractText == null ? "" : abstractText;
        return (t + " " + a).toLowerCase();
    }
}
