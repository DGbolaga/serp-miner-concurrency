package serpminer.extract;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import serpminer.agg.Aggregator;
import serpminer.model.Paper;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

/**
 * Analysis B. Extracts the text of a downloaded PDF, finds the section
 * headings, and records each distinct one against the paper.
 */
public class HeadingExtractor implements Extractor {

    /** Everything after this point is references and back matter, not sections. */
    private static final Set<String> TAIL_MARKERS =
            Set.of("references", "bibliography", "acknowledgements", "acknowledgments");

    private final Aggregator aggregator;
    private final HeadingNormaliser normaliser;

    public HeadingExtractor(Aggregator aggregator) {
        this(aggregator, new HeadingNormaliser());
    }

    public HeadingExtractor(Aggregator aggregator, HeadingNormaliser normaliser) {
        this.aggregator = aggregator;
        this.normaliser = normaliser;
    }

    @Override
    public void extract(Paper paper) throws Exception {
        if (paper.pdfPath == null) return;

        Path pdf = Path.of(paper.pdfPath);
        try {
            String text = readText(pdf.toFile());
            // A Set per paper, so a heading repeated in a running header
            // counts once for this paper rather than inflating its own total.
            Set<String> seen = new HashSet<>();

            for (String line : text.split("\\R")) {
                HeadingNormaliser.Heading h = normaliser.normalise(line);
                if (h == null) continue;

                // Once references start, the rest is citation titles that look
                // enough like headings to pollute the results.
                if (TAIL_MARKERS.contains(h.name())) break;

                if (seen.add(h.name())) {
                    aggregator.record(h.name(), paper.id, h.depth());
                }
            }
        } finally {
            // Temp files would otherwise accumulate one per paper per run.
            Files.deleteIfExists(pdf);
        }
    }

    private static String readText(File file) throws Exception {
        try (PDDocument doc = Loader.loadPDF(file)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            // Headings live in the body; skipping the tail also skips most
            // reference lists on long papers.
            stripper.setStartPage(1);
            stripper.setEndPage(Math.min(doc.getNumberOfPages(), 40));
            return stripper.getText(doc);
        }
    }
}
