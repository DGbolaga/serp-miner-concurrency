package serpminer.extract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import serpminer.agg.Aggregator;
import serpminer.model.Paper;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Analysis A. Tests one paper's title and abstract against the feature
 * vocabulary in features.json and records every feature it matches.
 *
 * This is keyword matching, not comprehension. The vocabulary is a visible,
 * editable file precisely so the method can be inspected rather than trusted.
 */
public class FeatureExtractor implements Extractor {

    /** One vocabulary entry: a display name and the phrases that trigger it. */
    public record Feature(String name, List<String> phrases) {}

    private final List<Feature> vocabulary;
    private final Aggregator aggregator;

    public FeatureExtractor(Aggregator aggregator) {
        this.aggregator = aggregator;
        this.vocabulary = loadVocabulary();
    }

    FeatureExtractor(Aggregator aggregator, List<Feature> vocabulary) {
        this.aggregator = aggregator;
        this.vocabulary = vocabulary;
    }

    @Override
    public void extract(Paper paper) {
        String text = paper.searchableText();
        for (Feature f : vocabulary) {
            if (matches(text, f)) {
                aggregator.record(f.name(), paper.id);
            }
        }
    }

    /** Present if any one phrase appears. Phrases are already lowercase. */
    public static boolean matches(String lowercasedText, Feature f) {
        for (String phrase : f.phrases()) {
            if (lowercasedText.contains(phrase)) return true;
        }
        return false;
    }

    public List<Feature> vocabulary() {
        return vocabulary;
    }

    /** Names in file order, which is the matrix's column order. */
    public List<String> featureNames() {
        List<String> names = new ArrayList<>();
        for (Feature f : vocabulary) names.add(f.name());
        return names;
    }

    public static List<Feature> loadVocabulary() {
        try (InputStream in = FeatureExtractor.class.getResourceAsStream("/features.json")) {
            if (in == null) throw new IllegalStateException("features.json missing from resources");
            JsonNode root = new ObjectMapper().readTree(in);
            List<Feature> out = new ArrayList<>();
            for (JsonNode f : root.path("features")) {
                List<String> phrases = new ArrayList<>();
                for (JsonNode p : f.path("phrases")) {
                    phrases.add(p.asText().toLowerCase());
                }
                out.add(new Feature(f.path("name").asText(), phrases));
            }
            return out;
        } catch (Exception e) {
            throw new IllegalStateException("Could not load features.json", e);
        }
    }
}
