package serpminer.extract;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Numbering is stripped, synonyms collapse, and tail matter is thrown away. */
class HeadingNormaliserTest {

    private final HeadingNormaliser n = new HeadingNormaliser();

    @Test
    void stripsNumberingAndRecordsDepth() {
        HeadingNormaliser.Heading h = n.normalise("3 Methodology");
        assertNotNull(h);
        assertEquals("methodology", h.name());
        assertEquals(1, h.depth());

        HeadingNormaliser.Heading sub = n.normalise("3.1 Model Architecture");
        assertNotNull(sub);
        assertEquals("architecture", sub.name());
        assertEquals(2, sub.depth(), "3.1 is a sub-heading");

        HeadingNormaliser.Heading deep = n.normalise("4.2.1 Training");
        assertNotNull(deep);
        assertEquals(3, deep.depth());
    }

    @Test
    void collapsesSynonymsToOneCanonicalName() {
        assertEquals("related work", n.canonicalise("Related Works"));
        assertEquals("related work", n.canonicalise("RELATED WORK"));
        assertEquals("related work", n.canonicalise("Literature Review"));

        assertEquals("methodology", n.canonicalise("Method"));
        assertEquals("methodology", n.canonicalise("Methods"));
        assertEquals("methodology", n.canonicalise("Proposed Method"));

        assertEquals("conclusion", n.canonicalise("Conclusions"));
    }

    @Test
    void discardsTailSections() {
        assertNull(n.canonicalise("References"));
        assertNull(n.canonicalise("Bibliography"));
        assertNull(n.canonicalise("Acknowledgements"));
        assertNull(n.normalise("7 References"));
    }

    @Test
    void acceptsUnnumberedLinesOnlyWhenTheyNameAKnownSection() {
        assertNotNull(n.normalise("Introduction"), "known section");
        assertNotNull(n.normalise("Related Works"), "known after synonym mapping");

        assertNull(n.normalise("We now describe our training procedure in detail"),
                "ordinary prose is not a heading");
        assertNull(n.normalise("The Quick Brown Fox"), "title case alone is not enough");
    }

    @Test
    void rejectsEmptyAndOverlongLines() {
        assertNull(n.normalise(""));
        assertNull(n.normalise("   "));
        assertNull(n.normalise(null));
        assertNull(n.normalise("1 " + "x".repeat(200)));
    }

    @Test
    void trailingPunctuationDoesNotCreateADuplicate() {
        assertEquals(n.canonicalise("Introduction"), n.canonicalise("Introduction."));
        assertEquals(n.canonicalise("Results"), n.canonicalise("Results:"));
    }
}
