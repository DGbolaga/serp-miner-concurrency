package serpminer.source;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import serpminer.model.Paper;
import serpminer.net.HttpFetcher;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Analysis B's source. arXiv answers in Atom XML, parsed with the JDK's DOM
 * parser so no XML library is needed beyond the two allowed dependencies.
 */
public class ArxivSource implements PaperSource {

    private final HttpFetcher http;

    public ArxivSource(HttpFetcher http) {
        this.http = http;
    }

    @Override
    public List<Paper> search(String query, int count) throws Exception {
        String url = "http://export.arxiv.org/api/query"
                + "?search_query=all:" + URLEncoder.encode(query, StandardCharsets.UTF_8)
                + "&max_results=" + count;

        String xml = http.getString(url);
        Document doc = parse(xml);

        List<Paper> papers = new ArrayList<>();
        NodeList entries = doc.getElementsByTagName("entry");

        for (int i = 0; i < entries.getLength() && papers.size() < count; i++) {
            Element entry = (Element) entries.item(i);

            String rawId = child(entry, "id");
            String title = clean(child(entry, "title"));
            if (title == null || title.isBlank()) continue;

            Integer year = parseYear(child(entry, "published"));
            String pdfUrl = findPdfLink(entry, rawId);
            if (pdfUrl == null) continue;

            Paper p = new Paper(arxivId(rawId), title, year, pdfUrl);
            papers.add(p);
        }
        return papers;
    }

    /**
     * arXiv gives a link with title="pdf". When it doesn't, the abs URL can be
     * rewritten to the pdf URL, which is a documented, stable mapping.
     */
    private static String findPdfLink(Element entry, String rawId) {
        NodeList links = entry.getElementsByTagName("link");
        for (int i = 0; i < links.getLength(); i++) {
            Element link = (Element) links.item(i);
            if ("pdf".equals(link.getAttribute("title"))) {
                return link.getAttribute("href");
            }
        }
        return rawId == null ? null : rawId.replace("/abs/", "/pdf/");
    }

    private static Document parse(String xml) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        // Refuse external entity references - standard hardening for any XML
        // arriving over the network.
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        DocumentBuilder b = f.newDocumentBuilder();
        return b.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    }

    private static String child(Element parent, String tag) {
        NodeList list = parent.getElementsByTagName(tag);
        for (int i = 0; i < list.getLength(); i++) {
            Node n = list.item(i);
            // Only direct children - an <entry> also contains <author><name>.
            if (n.getParentNode() == parent) return n.getTextContent();
        }
        return null;
    }

    /** Atom wraps titles across lines; collapse to a single line. */
    private static String clean(String s) {
        return s == null ? null : s.replaceAll("\\s+", " ").trim();
    }

    private static Integer parseYear(String published) {
        if (published == null || published.length() < 4) return null;
        try {
            return Integer.parseInt(published.substring(0, 4));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** http://arxiv.org/abs/2401.12345v1 -> 2401.12345v1 */
    private static String arxivId(String rawId) {
        if (rawId == null) return "unknown";
        int slash = rawId.lastIndexOf('/');
        return slash >= 0 ? rawId.substring(slash + 1) : rawId;
    }
}
