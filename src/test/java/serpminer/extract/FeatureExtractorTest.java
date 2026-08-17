package serpminer.extract;

import org.junit.jupiter.api.Test;
import serpminer.agg.Aggregator;
import serpminer.model.Paper;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** The feature matcher finds what is there and, just as importantly, nothing else. */
class FeatureExtractorTest {

    private static final String ABSTRACT = """
            This paper presents a mobile crime reporting system that allows citizens to
            submit reports anonymously. The application captures the GPS coordinates of
            the incident and allows the user to attach a photo as evidence. An SMS
            fallback is provided for areas with poor data coverage. Reports are shown to
            officers on an administrative dashboard with a heat map of hotspots.
            """;

    private Paper paper() {
        Paper p = new Paper("P1", "A mobile crime reporting system", 2021, "http://example.org");
        p.abstractText = ABSTRACT;
        return p;
    }

    @Test
    void detectsFeaturesPresentInTheAbstract() {
        Aggregator agg = new Aggregator();
        new FeatureExtractor(agg).extract(paper());

        Set<String> found = agg.itemsFor("P1");

        assertTrue(found.contains("Anonymous reporting"), "anonymous reporting");
        assertTrue(found.contains("Geolocation and GPS tagging"), "gps");
        assertTrue(found.contains("Media evidence upload"), "photo evidence");
        assertTrue(found.contains("SMS or USSD channel"), "sms");
        assertTrue(found.contains("Police or admin dashboard"), "dashboard");
        assertTrue(found.contains("Map and hotspot visualisation"), "hotspots");
    }

    @Test
    void doesNotDetectUnrelatedFeatures() {
        Aggregator agg = new Aggregator();
        new FeatureExtractor(agg).extract(paper());

        Set<String> found = agg.itemsFor("P1");

        assertFalse(found.contains("Emergency panic button"), "no panic button mentioned");
        assertFalse(found.contains("Multi-language support"), "no language support mentioned");
        assertFalse(found.contains("Offline capability and sync"), "no offline sync mentioned");
    }

    @Test
    void matchesAnyOneOfTheListedPhrases() {
        FeatureExtractor.Feature panic = new FeatureExtractor.Feature(
                "Emergency panic button", List.of("panic button", "sos button", "emergency button"));

        assertTrue(FeatureExtractor.matches("the app has an sos button on screen", panic));
        assertTrue(FeatureExtractor.matches("pressing the panic button alerts police", panic));
        assertFalse(FeatureExtractor.matches("the app has a submit button", panic));
    }

    @Test
    void aPaperCountsOnceEvenWhenAPhraseRepeats() {
        Aggregator agg = new Aggregator();
        Paper p = paper();
        p.abstractText = "anonymous anonymous anonymous reporting anonymity";

        new FeatureExtractor(agg).extract(p);

        assertEquals(1, agg.countFor("Anonymous reporting"));
    }
}
