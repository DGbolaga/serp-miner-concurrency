package serpminer.source;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import serpminer.model.Paper;
import serpminer.net.HttpFetcher;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Analysis A's source. OpenAlex returns the abstract inline, so stage 2 has no
 * second network call to make - it just reconstructs the text in memory.
 */
public class OpenAlexSource implements PaperSource {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpFetcher http;
    private final String email;

    public OpenAlexSource(HttpFetcher http, String email) {
        this.http = http;
        this.email = email;
    }

    @Override
    public List<Paper> search(String query, int count) throws Exception {
        // filter=title_and_abstract.search rather than the generic search= param.
        // The generic one ranks across full text and metadata, which for
        // "crime reporting system" returned the Reuters Digital News Report and
        // a Metaverse survey. Restricting the match to title and abstract, and
        // requiring an abstract to exist at all, returns papers actually about
        // the systems being studied.
        String filter = "title_and_abstract.search:" + query + ",has_abstract:true";

        String url = "https://api.openalex.org/works"
                + "?filter=" + URLEncoder.encode(filter, StandardCharsets.UTF_8)
                + "&per-page=" + Math.min(count, 200)
                + "&mailto=" + URLEncoder.encode(email, StandardCharsets.UTF_8);

        JsonNode root = JSON.readTree(http.getString(url));
        JsonNode results = root.path("results");

        List<Paper> papers = new ArrayList<>();
        for (JsonNode w : results) {
            if (papers.size() >= count) break;

            String id = text(w, "id");
            String title = text(w, "display_name");
            if (title == null || title.isBlank()) continue;

            Integer year = w.hasNonNull("publication_year") ? w.get("publication_year").asInt() : null;
            String link = w.hasNonNull("doi") ? text(w, "doi") : id;

            Paper p = new Paper(shortId(id), title, year, link);
            // Carried through so stage 2 can rebuild it off the calling thread.
            p.abstractText = reconstructAbstract(w.get("abstract_inverted_index"));
            papers.add(p);
        }
        return papers;
    }

    /**
     * OpenAlex stores abstracts as {word: [positions]} to save space. Invert it
     * back into running text by dropping each word at every position it holds.
     *
     * A TreeMap keeps the positions sorted, which is what restores word order -
     * the JSON gives no ordering guarantee of its own.
     */
    public static String reconstructAbstract(JsonNode inverted) {
        if (inverted == null || inverted.isNull() || !inverted.isObject()) return "";

        Map<Integer, String> byPosition = new TreeMap<>();
        Iterator<Map.Entry<String, JsonNode>> it = inverted.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            for (JsonNode pos : e.getValue()) {
                byPosition.put(pos.asInt(), e.getKey());
            }
        }
        return String.join(" ", byPosition.values());
    }

    private static String text(JsonNode n, String field) {
        return n.hasNonNull(field) ? n.get(field).asText() : null;
    }

    /** Turn https://openalex.org/W12345 into W12345 for shorter table cells. */
    private static String shortId(String url) {
        if (url == null) return "unknown";
        int slash = url.lastIndexOf('/');
        return slash >= 0 ? url.substring(slash + 1) : url;
    }
}
