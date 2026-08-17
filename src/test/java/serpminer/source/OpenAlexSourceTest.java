package serpminer.source;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * OpenAlex ships abstracts as {word: [positions]}. Getting the word order back
 * is the whole job, so it is worth pinning down.
 */
class OpenAlexSourceTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void rebuildsTheOriginalWordOrder() throws Exception {
        String inverted = """
            {
              "The": [0],
              "system": [1, 6],
              "supports": [2],
              "anonymous": [3],
              "reporting": [4],
              "and": [5],
              "uses": [7],
              "GPS": [8]
            }
            """;

        String text = OpenAlexSource.reconstructAbstract(JSON.readTree(inverted));

        assertEquals("The system supports anonymous reporting and system uses GPS", text);
    }

    @Test
    void handlesAWordAppearingAtSeveralPositions() throws Exception {
        String inverted = """
            {"data": [0, 2, 4], "and": [1, 3]}
            """;

        assertEquals("data and data and data",
                OpenAlexSource.reconstructAbstract(JSON.readTree(inverted)));
    }

    @Test
    void positionsOutOfOrderInTheJsonStillRebuildCorrectly() throws Exception {
        // Field order in JSON carries no meaning; only the positions do.
        String inverted = """
            {"world": [1], "hello": [0]}
            """;

        assertEquals("hello world", OpenAlexSource.reconstructAbstract(JSON.readTree(inverted)));
    }

    @Test
    void missingOrNullAbstractGivesEmptyStringNotAnException() throws Exception {
        assertEquals("", OpenAlexSource.reconstructAbstract(null));
        assertEquals("", OpenAlexSource.reconstructAbstract(JSON.readTree("null")));
        assertEquals("", OpenAlexSource.reconstructAbstract(JSON.readTree("{}")));
    }
}
