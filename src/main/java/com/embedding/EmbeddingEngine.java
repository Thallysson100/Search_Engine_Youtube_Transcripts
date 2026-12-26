package com.embedding;

import ai.djl.MalformedModelException;
import ai.djl.huggingface.tokenizers.Encoding;
import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer;
import ai.djl.inference.Predictor;
import ai.djl.ndarray.NDArray;
import ai.djl.ndarray.NDList;
import ai.djl.repository.zoo.Criteria;
import ai.djl.repository.zoo.ModelNotFoundException;
import ai.djl.repository.zoo.ZooModel;
import ai.djl.translate.Batchifier;
import ai.djl.translate.TranslateException;
import ai.djl.translate.Translator;
import ai.djl.translate.TranslatorContext;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import org.springframework.stereotype.Component;

/**
 * Engine for all-MiniLM-L6-v2.
 *
 * Expects:
 *  - model.onnx
 *  - tokenizer.json
 */
@Component
public class EmbeddingEngine implements AutoCloseable {

    private static final int MAX_SEQ_LENGTH = 256;

    private final ZooModel<String, float[]> model;
    private final Predictor<String, float[]> predictor;

    public EmbeddingEngine() throws IOException, ModelNotFoundException, MalformedModelException {
        this(Path.of("models/all-MiniLM-L6-v2/model.onnx"), Path.of("models/all-MiniLM-L6-v2/tokenizer.json"));
    }

    public EmbeddingEngine(Path modelPath, Path tokenizerPath)
            throws IOException, ModelNotFoundException, MalformedModelException {

        HuggingFaceTokenizer tokenizer = HuggingFaceTokenizer.newInstance(tokenizerPath);

        Criteria<String, float[]> criteria = Criteria.builder()
                .setTypes(String.class, float[].class)
                .optModelPath(modelPath)
                .optTranslator(new MiniLmEmbedTranslator(tokenizer))
                .optEngine("OnnxRuntime")
                .build();

        this.model = criteria.loadModel();
        this.predictor = model.newPredictor();
    }

    public List<Float> getEmbedding(String text) {
        try {
            float[] embedding = predictor.predict(text);
            List<Float> embeddingList = new java.util.ArrayList<>(embedding.length);
            for (float value : embedding) {embeddingList.add(value);}
            return embeddingList;
        } catch (TranslateException e) {
            throw new RuntimeException("Error during embedding generation", e);
        }
    }

    @Override
    public void close() {
        predictor.close();
        model.close();
    }

    private static final class MiniLmEmbedTranslator implements Translator<String, float[]> {

        private final HuggingFaceTokenizer tokenizer;
        private final ThreadLocal<long[]> attentionMaskHolder = new ThreadLocal<>();

        private MiniLmEmbedTranslator(HuggingFaceTokenizer tokenizer) {
            this.tokenizer = tokenizer;
        }

        @Override
        public NDList processInput(TranslatorContext ctx, String input) {
            Encoding encoding = tokenizer.encode(input);

            long[] inputIds = encoding.getIds();
            long[] attentionMask = encoding.getAttentionMask();

            // Dynamic sequence length: only the real tokens are sent to the model (capped at
            // MAX_SEQ_LENGTH). Padding to a fixed length would not change the embedding, since
            // padded positions are masked out of attention and pooling, but it makes every layer
            // process hundreds of empty positions (~9x slower for a typical ~15-token query).
            int length = Math.min(inputIds.length, MAX_SEQ_LENGTH);

            long[] ids = Arrays.copyOf(inputIds, length);
            long[] mask = Arrays.copyOf(attentionMask, length);

            attentionMaskHolder.set(mask);

            NDArray inputIdsArray = ctx.getNDManager().create(ids).reshape(1, length);
            NDArray attentionMaskArray = ctx.getNDManager().create(mask).reshape(1, length);

            inputIdsArray.setName("input_ids");
            attentionMaskArray.setName("attention_mask");

            return new NDList(inputIdsArray, attentionMaskArray);
        }

        @Override
        public Batchifier getBatchifier() {
            // Retornar null desabilita o batching automático do DJL.
            // O modelo receberá exatamente as dimensões definidas no processInput.
            return null;
        }

        @Override
        public float[] processOutput(TranslatorContext ctx, NDList list) {
            long[] attentionMask = attentionMaskHolder.get();
            attentionMaskHolder.remove();

            if (attentionMask == null) {
                throw new IllegalStateException("Attention mask não disponível para o pooling.");
            }

            NDArray tokenEmbeddings = list.get(0);

            // Esperado: [batch, seq_len, hidden_size]
            if (tokenEmbeddings.getShape().dimension() != 3) {
                throw new IllegalArgumentException(
                        "Formato inesperado de saída: " + tokenEmbeddings.getShape());
            }

            NDArray mask = ctx.getNDManager()
                    .create(attentionMask)
                    .reshape(1, attentionMask.length, 1)
                    .toType(tokenEmbeddings.getDataType(), false);

            NDArray maskedEmbeddings = tokenEmbeddings.mul(mask);
            NDArray sumEmbeddings = maskedEmbeddings.sum(new int[]{1});          // [1, hidden]
            NDArray sumMask = mask.sum(new int[]{1});                            // [1, 1]

            NDArray meanEmbeddings = sumEmbeddings.div(sumMask);                 // [1, hidden]

            // L2 normalization
            NDArray squared = meanEmbeddings.mul(meanEmbeddings).sum(new int[]{1}); // [1]
            NDArray norm = squared.sqrt().add(1e-12f).reshape(1, 1);
            NDArray normalized = meanEmbeddings.div(norm);

            return normalized.squeeze(0).toFloatArray();
        }
    }
}
