package serpminer.extract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a raw line of PDF text into a canonical heading, or rejects it.
 *
 * Without this step "3.1 Related Works", "Related Work" and "RELATED WORK"
 * would count as three different sections and the ranking would be meaningless.
 */
public class HeadingNormaliser {

    /** e.g. "3.1.2 Model Architecture" - the numbered form, the reliable signal. */
    private static final Pattern NUMBERED =
            Pattern.compile("^\\s*(\\d+(\\.\\d+)*)[.)]?\\s+([A-Z][A-Za-z0-9 ,:\\-]{2,60})\\s*$");

    private final Map<String, String> synonyms;
    private final Set<String> known;
    private final Set<String> discard;

    public HeadingNormaliser() {
        this(load());
    }

    HeadingNormaliser(Config config) {
        this.synonyms = config.synonyms;
        this.known = config.known;
        this.discard = config.discard;
    }

    /** A heading plus how deep it sits: 1 for "3", 2 for "3.1". */
    public record Heading(String name, int depth) {}

    /**
     * @return the canonical heading, or null if this line isn't one.
     */
    public Heading normalise(String rawLine) {
        if (rawLine == null) return null;
        String line = rawLine.replaceAll("\\s+", " ").trim();
        if (line.isEmpty() || line.length() > 80) return null;

        String name;
        int depth;

        Matcher m = NUMBERED.matcher(line);
        if (m.matches()) {
            // "3.1" has one dot, so depth 2.
            depth = m.group(1).split("\\.").length;
            name = m.group(3);
        } else {
            // Unnumbered lines are only accepted if they name a section we
            // already know - otherwise ordinary sentences leak in as headings.
            depth = 1;
            name = line;
        }

        String canonical = canonicalise(name);
        if (canonical == null) return null;
        if (!m.matches() && !known.contains(canonical)) return null;

        return new Heading(canonical, depth);
    }

    /** Lowercase, strip trailing punctuation, then map through the synonym table. */
    public String canonicalise(String name) {
        if (name == null) return null;
        String s = name.toLowerCase().trim()
                .replaceAll("[.:;,]+$", "")
                .replaceAll("\\s+", " ");
        if (s.isEmpty()) return null;
        if (discard.contains(s)) return null;

        String mapped = synonyms.getOrDefault(s, s);
        return discard.contains(mapped) ? null : mapped;
    }

    public boolean isDiscarded(String canonical) {
        return canonical == null || discard.contains(canonical);
    }

    static class Config {
        Map<String, String> synonyms = new HashMap<>();
        Set<String> known = new HashSet<>();
        Set<String> discard = new HashSet<>();
    }

    static Config load() {
        try (InputStream in = HeadingNormaliser.class.getResourceAsStream("/headings.json")) {
            if (in == null) throw new IllegalStateException("headings.json missing from resources");
            JsonNode root = new ObjectMapper().readTree(in);
            Config c = new Config();
            root.path("synonyms").fields().forEachRemaining(
                    e -> c.synonyms.put(e.getKey(), e.getValue().asText()));
            for (JsonNode n : root.path("known")) c.known.add(n.asText());
            for (JsonNode n : root.path("discard")) c.discard.add(n.asText());
            return c;
        } catch (Exception e) {
            throw new IllegalStateException("Could not load headings.json", e);
        }
    }
}
