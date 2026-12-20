package cc.ginpika.rukksh.ai.llm;

import cc.ginpika.rukksh.ai.core.util.SemanticRanker;
import cc.ginpika.rukksh.ai.core.util.VectorMath;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** A single bounded batch. Do not cache user text or mix candidate pools across requests. */
@Component
public class EmbeddingRanker implements SemanticRanker {
    private final EmbeddingClient client;

    public EmbeddingRanker(EmbeddingClient client) { this.client = client; }

    @Override
    public Map<Integer, Double> scores(String query, List<String> candidates) {
        if (query == null || query.isBlank() || candidates.isEmpty()) return Map.of();
        try {
            if (!client.configured()) return Map.of();
            List<String> batch = new ArrayList<>();
            batch.add(clip(query, 1200));
            for (String text : candidates) batch.add(clip(text, 640));
            var vectors = EmbeddingClient.withCallTimeout(900, () -> client.embedBatch(batch));
            if (vectors.size() != batch.size() || vectors.getFirst() == null) return Map.of();
            Map<Integer, Double> scores = new HashMap<>();
            for (int i=1; i<vectors.size(); i++) {
                if (vectors.get(i) == null) continue;
                double similarity = VectorMath.cosine(vectors.getFirst(),vectors.get(i));
                if (Double.isFinite(similarity) && similarity >= 0.55) scores.put(i-1,similarity);
            }
            return scores;
        } catch (RuntimeException unavailable) {
            return Map.of();
        }
    }

    private static String clip(String value, int limit) {
        if (value.length() <= limit) return value;
        return value.substring(0, Character.isHighSurrogate(value.charAt(limit-1)) ? limit-1 : limit);
    }
}
