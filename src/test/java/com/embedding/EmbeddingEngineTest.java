package com.embedding;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StopWatch;

import java.io.File;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class EmbeddingEngineTest {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingEngineTest.class);

    @Test
    @DisplayName("Should measure model loading and inference performance")
    void testPerformanceAndLogging() {
        StopWatch stopWatch = new StopWatch("EmbeddingEngine Metrics");

        // Path validation
        File modelFile = new File("models/all-MiniLM-L6-v2/model.onnx");
        File tokenizerFile = new File("models/all-MiniLM-L6-v2/tokenizer.json");

        if (!modelFile.exists() || !tokenizerFile.exists()) {
            log.error("Model files missing at: {}", modelFile.getAbsolutePath());
            fail("Model files not found. Please check your 'models/' directory.");
        }

        // 1. Measure Model Loading (I/O and Engine Initialization)
        stopWatch.start("Model Loading");
        try (EmbeddingEngine engine = new EmbeddingEngine()) {
            stopWatch.stop();

            String sampleText = "what is the boiling point of water?";

            // 2. Measure First Inference (Cold Start / JIT Warm-up)
            stopWatch.start("First Inference (Cold Start)");
            engine.getEmbedding(sampleText);
            stopWatch.stop();

            // 3. Measure Subsequent Inference (Optimized/Warm)
            stopWatch.start("Subsequent Inference 1 (Warm)");
            List<Float> embedding = engine.getEmbedding(sampleText);
            stopWatch.stop();

            stopWatch.start("Subsequent Inference 2 (Warm)");
            embedding = engine.getEmbedding(sampleText);
            stopWatch.stop();

            stopWatch.start("Subsequent Inference 3 (Warm)");
            embedding = engine.getEmbedding(sampleText);
            stopWatch.stop();

            stopWatch.start("Subsequent Inference 4 (Warm)");
            embedding = engine.getEmbedding(sampleText);
            stopWatch.stop();

            // Basic Validations
            assertNotNull(embedding, "Embedding should not be null");
            assertEquals(384, embedding.size(), "Embedding dimension should be 384");

            // Print formatted results to console
            log.info("\n{}", stopWatch.prettyPrint());
            log.info("Total execution time: {}s", stopWatch.getTotalTimeSeconds());
            log.info("Full embedding vector: \n{}", embedding != null ? java.util.Arrays.toString(embedding.toArray()) : "null");

        } catch (Exception e) {
            log.error("Unexpected error during performance test", e);
            fail(e.getMessage());
        }
    }
}