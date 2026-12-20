package cc.ginpika.rukksh.ai.core.util;

import java.util.List;
import java.util.Map;

/** Only caller-authorized candidates may enter the ranking request. Keys are local candidate indices. */
@FunctionalInterface
public interface SemanticRanker {
    Map<Integer, Double> scores(String query, List<String> candidates);

    SemanticRanker DISABLED = (query, candidates) -> Map.of();
}
