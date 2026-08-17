package serpminer.source;

import serpminer.model.Paper;

import java.util.List;

/** Stage 1 of the pipeline: one API call that returns the papers to work on. */
public interface PaperSource {
    List<Paper> search(String query, int count) throws Exception;
}
