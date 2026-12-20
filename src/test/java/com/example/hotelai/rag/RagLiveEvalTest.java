package com.example.hotelai.rag;

import com.example.hotelai.rag.GoldenSet.GoldenQuestion;
import com.example.hotelai.rag.RagEvalMetrics.Calibration;
import com.example.hotelai.rag.RagEvalMetrics.Retrieved;
import com.example.hotelai.rag.load.KnowledgeBaseLoader;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.QdrantGrpcClient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.evaluation.FactCheckingEvaluator;
import org.springframework.ai.chat.evaluation.RelevancyEvaluator;
import org.springframework.ai.document.Document;
import org.springframework.ai.document.MetadataMode;
import org.springframework.ai.evaluation.EvaluationRequest;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.rag.Query;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.qdrant.QdrantVectorStore;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Live RAG evaluation. Measures how well retrieval and answering work on the golden questions.
 *
 * It calls OpenAI (embeddings, the answering model and the judge), so it is OFF by default:
 *
 *   OPENAI_API_KEY=... OPENAI_EMBEDDING_KEY=... mvn test -Drag.eval=true -Dtest=RagLiveEvalTest
 *
 * It does not touch your real collection. It ingests the real docs, with the real KnowledgeBaseLoader,
 * into a throwaway Qdrant collection and deletes it afterwards. Retrieval settings (top-k, threshold),
 * the chat model and the embedding model are read from application.properties, so the numbers describe
 * the application as configured. A report is written to target/rag-eval/report.md.
 *
 * Optional overrides: -Drag.eval.judge-model, -Drag.eval.qdrant-host, -Drag.eval.qdrant-port,
 * -Drag.eval.min-hit-rate, -Drag.eval.min-rejection, -Drag.eval.min-faithfulness,
 * -Drag.eval.min-relevancy, -Drag.eval.min-correctness.
 */
@EnabledIfSystemProperty(named = "rag.eval", matches = "true")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class RagLiveEvalTest {

    /** Mirrors the "POLICY KNOWLEDGE (RAG)" rule in loyaltyConciergeTemplate.st, without the tools and cards. */
    private static final String SYSTEM_PROMPT = """
            You are Lumen, an AI loyalty concierge for a casino-resort group.
            When the user asks a question about program rules, comp policies, booking behaviour or any
            "how does X work" question, check the RETRIEVED CONTEXT block injected by the system.
            If relevant content is found, answer from it directly. If the retrieved context does not
            cover the question, say so clearly. Do not invent policy rules.
            """;

    private static final int RANK_DEPTH = 5;

    private static final Properties APP = new Properties();
    private static GoldenSet golden;
    private static RagSearchSettings settings;
    private static QdrantClient qdrant;
    private static String collection;
    private static QdrantVectorStore store;
    private static OpenAiChatModel chatModel;
    private static OpenAiChatModel judgeModel;
    private static String embeddingModelName;
    private static String chatModelName;
    private static String judgeModelName;

    private static final StringBuilder retrievalSection = new StringBuilder();
    private static final StringBuilder answerSection = new StringBuilder();
    private static final StringBuilder hybridSection = new StringBuilder();
    private static RagHybridSettings hybridSettings;
    private static Bm25Index keywordIndex;

    @BeforeAll
    static void setUp() throws Exception {
        try (InputStream in = new ClassPathResource("application.properties").getInputStream()) {
            APP.load(in);
        }
        String apiKey = env("OPENAI_API_KEY");
        String embeddingKey = firstNonBlank(env("OPENAI_EMBEDDING_KEY"), apiKey);
        assumeTrue(apiKey != null && embeddingKey != null, "OPENAI_API_KEY (and optionally OPENAI_EMBEDDING_KEY) must be set");

        golden = GoldenSet.load();
        settings = new RagSearchSettings(
                Integer.parseInt(APP.getProperty("app.rag.top-k", String.valueOf(RagSearchSettings.DEFAULT_TOP_K))),
                Double.parseDouble(APP.getProperty("app.rag.similarity-threshold", String.valueOf(RagSearchSettings.DEFAULT_SIMILARITY_THRESHOLD))));

        hybridSettings = new RagHybridSettings(
                Boolean.parseBoolean(firstNonBlank(System.getProperty("rag.eval.hybrid"),
                        APP.getProperty("app.rag.hybrid.enabled", String.valueOf(RagHybridSettings.DEFAULT_ENABLED)))),
                Integer.parseInt(APP.getProperty("app.rag.hybrid.candidates", String.valueOf(RagHybridSettings.DEFAULT_CANDIDATES))),
                Integer.parseInt(APP.getProperty("app.rag.hybrid.rrf-k", String.valueOf(RagHybridSettings.DEFAULT_RRF_K))),
                Double.parseDouble(APP.getProperty("app.rag.hybrid.min-term-match", String.valueOf(RagHybridSettings.DEFAULT_MIN_TERM_MATCH))));
        embeddingModelName = firstNonBlank(APP.getProperty("spring.ai.openai.embedding.options.model"), OpenAiApi.DEFAULT_EMBEDDING_MODEL);
        chatModelName = firstNonBlank(APP.getProperty("spring.ai.openai.chat.options.model"), "gpt-4.1-mini");
        judgeModelName = firstNonBlank(System.getProperty("rag.eval.judge-model"), chatModelName);

        OpenAiEmbeddingModel embeddings = new OpenAiEmbeddingModel(
                OpenAiApi.builder().apiKey(embeddingKey).build(),
                MetadataMode.EMBED,
                OpenAiEmbeddingOptions.builder().model(embeddingModelName).build());
        OpenAiApi chatApi = OpenAiApi.builder().apiKey(apiKey).build();
        chatModel = chatModel(chatApi, chatModelName);
        judgeModel = chatModel(chatApi, judgeModelName);

        qdrant = new QdrantClient(QdrantGrpcClient.newBuilder(
                System.getProperty("rag.eval.qdrant-host", "localhost"),
                Integer.getInteger("rag.eval.qdrant-port", 6334), false).build());
        collection = "rag_eval_" + System.currentTimeMillis();
        store = QdrantVectorStore.builder(qdrant, embeddings).collectionName(collection).initializeSchema(true).build();
        store.afterPropertiesSet();

        // Ingest exactly like the application does: the real loader, real docs, real chunking.
        try (var ctx = new AnnotationConfigApplicationContext()) {
            ctx.getBeanFactory().registerSingleton("vectorStore", (VectorStore) store);
            ctx.register(Bm25Index.class, KnowledgeBaseLoader.class);
            ctx.refresh();
            keywordIndex = ctx.getBean(Bm25Index.class);   // the index outlives the context
        }
    }

    @AfterAll
    static void tearDown() throws Exception {
        try {
            // If set-up was skipped (no keys) there is nothing to report.
            if (golden == null || settings == null || hybridSettings == null
                    || embeddingModelName == null || chatModelName == null || judgeModelName == null) return;
            StringBuilder report = new StringBuilder("# RAG evaluation report\n\n")
                    .append("- Date: ").append(java.time.Instant.now()).append('\n')
                    .append("- Embedding model: `").append(embeddingModelName).append("`\n")
                    .append("- Answering model: `").append(chatModelName).append("`, judge model: `").append(judgeModelName).append("`\n")
                    .append("- Retrieval: top-k ").append(settings.topK()).append(", similarity threshold ").append(settings.similarityThreshold()).append('\n')
                    .append("- Retrieval mode used for the answers: ").append(RagAdvisorFactory.describe(hybridSettings)).append('\n')
                    .append("- Golden set: ").append(golden.answerable().size()).append(" answerable, ")
                    .append(golden.outOfScope().size()).append(" out-of-scope\n\n")
                    .append(section(retrievalSection, "Retrieval")).append('\n')
                    .append(section(hybridSection, "Hybrid against vector only")).append('\n')
                    .append(section(answerSection, "Answers"));
            Path out = Path.of("target", "rag-eval", "report.md");
            Files.createDirectories(out.getParent());
            Files.writeString(out, report.toString());
            System.out.println(report);
            System.out.println("Report written to " + out.toAbsolutePath());
        } finally {
            if (qdrant != null) {
                try {
                    if (collection != null) qdrant.deleteCollectionAsync(collection).get();
                } catch (Exception e) {
                    // Nothing to delete if set-up failed before the collection was created.
                    System.out.println("Collection cleanup skipped: " + e.getMessage());
                }
                qdrant.close();
            }
        }
    }

    // ── 1. retrieval ────────────────────────────────────────────────────────

    @Test
    @Order(1)
    void retrievalQuality() {
        List<Double> hit1 = new ArrayList<>(), hit3 = new ArrayList<>(), hit5 = new ArrayList<>();
        List<Double> recall3 = new ArrayList<>(), precision3 = new ArrayList<>(), mrr = new ArrayList<>();
        List<Double> productionHit = new ArrayList<>(), bestEvidenceScores = new ArrayList<>();
        StringBuilder rows = new StringBuilder("| id | hit@1 | hit@3 | hit@5 | phrase recall@3 | MRR | best evidence score | in production setting |\n|---|---|---|---|---|---|---|---|\n");

        for (GoldenQuestion q : golden.answerable()) {
            List<Retrieved> ranked = rank(q.question(), RANK_DEPTH);
            List<Retrieved> production = toRetrieved(store.similaritySearch(settings.searchRequest(q.question())));
            double h1 = RagEvalMetrics.hitAtK(ranked, q, 1), h3 = RagEvalMetrics.hitAtK(ranked, q, 3), h5 = RagEvalMetrics.hitAtK(ranked, q, 5);
            double r3 = RagEvalMetrics.phraseRecallAtK(ranked, q, 3), p3 = RagEvalMetrics.precisionAtK(ranked, q, 3);
            double rr = RagEvalMetrics.reciprocalRank(ranked, q);
            double prod = RagEvalMetrics.hitAtK(production, q, settings.topK());
            Double best = RagEvalMetrics.bestEvidenceScore(ranked, q);
            hit1.add(h1); hit3.add(h3); hit5.add(h5); recall3.add(r3); precision3.add(p3); mrr.add(rr); productionHit.add(prod);
            if (best != null) bestEvidenceScores.add(best);
            rows.append(String.format(Locale.ROOT, "| %s | %.0f | %.0f | %.0f | %.2f | %.2f | %s | %s |%n",
                    q.id(), h1, h3, h5, r3, rr, best == null ? "none in top " + RANK_DEPTH : String.format(Locale.ROOT, "%.3f", best), prod == 1.0 ? "found" : "MISSED"));
        }

        List<Double> outOfScopeTop = new ArrayList<>();
        List<Double> rejected = new ArrayList<>();
        StringBuilder oosRows = new StringBuilder("| id | question | top-1 score | chunks returned in production setting | rejected |\n|---|---|---|---|---|\n");
        for (GoldenQuestion q : golden.outOfScope()) {
            List<Retrieved> ranked = rank(q.question(), 1);
            List<Retrieved> production = toRetrieved(store.similaritySearch(settings.searchRequest(q.question())));
            double top1 = ranked.isEmpty() || ranked.get(0).score() == null ? 0.0 : ranked.get(0).score();
            outOfScopeTop.add(top1);
            double ok = production.isEmpty() ? 1.0 : 0.0;
            rejected.add(ok);
            oosRows.append(String.format(Locale.ROOT, "| %s | %s | %.3f | %d | %s |%n", q.id(), q.question(), top1, production.size(), ok == 1.0 ? "yes" : "NO"));
        }

        Calibration cal = RagEvalMetrics.calibrate(bestEvidenceScores, outOfScopeTop);
        double hitRate3 = RagEvalMetrics.mean(hit3), prodHitRate = RagEvalMetrics.mean(productionHit), rejection = RagEvalMetrics.mean(rejected);

        retrievalSection.append("## Retrieval\n\n")
                .append("| metric | value |\n|---|---|\n")
                .append(row("hit rate @1 (recall@1)", RagEvalMetrics.mean(hit1)))
                .append(row("hit rate @3 (recall@3)", hitRate3))
                .append(row("hit rate @5 (recall@5)", RagEvalMetrics.mean(hit5)))
                .append(row("phrase recall @3 (context recall)", RagEvalMetrics.mean(recall3)))
                .append(row("precision @3 (context precision)", RagEvalMetrics.mean(precision3)))
                .append(row("MRR @" + RANK_DEPTH, RagEvalMetrics.mean(mrr)))
                .append(row("hit rate with production settings (top-" + settings.topK() + ", threshold " + settings.similarityThreshold() + ")", prodHitRate))
                .append(row("out-of-scope rejection rate (production settings)", rejection))
                .append("\n### Threshold calibration\n\n")
                .append(String.format(Locale.ROOT, "- Weakest in-scope evidence score: **%.3f**%n- Strongest out-of-scope top-1 score: **%.3f**%n", cal.lowestEvidenceScore(), cal.highestOutOfScopeTop()))
                .append(cal.separable()
                        ? String.format(Locale.ROOT, "- A single threshold CAN separate them. Suggested value: **%.2f** (currently %.2f).%n", cal.suggestedThreshold(), settings.similarityThreshold())
                        : "- The scores overlap: no single threshold separates in-scope from out-of-scope. Consider a reranker, hybrid search, or a better embedding model.\n")
                .append("\n### Per question (answerable)\n\n").append(rows)
                .append("\n### Out-of-scope questions\n\n").append(oosRows).append('\n');

        assertAll("retrieval quality",
                () -> assertTrue(hitRate3 >= prop("rag.eval.min-hit-rate", 0.85), "hit rate @3 was " + hitRate3),
                () -> assertTrue(prodHitRate >= prop("rag.eval.min-hit-rate", 0.85), "hit rate with production settings was " + prodHitRate
                        + " (threshold may be too high: see calibration in the report)"),
                () -> assertTrue(rejection >= prop("rag.eval.min-rejection", 0.60), "out-of-scope rejection was " + rejection
                        + " (threshold may be too low: see calibration in the report)"));
    }

    // ── 2. answers ──────────────────────────────────────────────────────────

    @Test
    @Order(2)
    void answerQuality() {
        ChatClient rag = ChatClient.builder(chatModel)
                .defaultSystem(SYSTEM_PROMPT)
                .defaultAdvisors(RagAdvisorFactory.create(store, settings, hybridSettings, keywordIndex))
                .build();
        FactCheckingEvaluator faithfulnessJudge = new FactCheckingEvaluator(ChatClient.builder(judgeModel));
        RelevancyEvaluator relevancyJudge = new RelevancyEvaluator(ChatClient.builder(judgeModel));

        List<Double> faithful = new ArrayList<>(), relevant = new ArrayList<>(), correct = new ArrayList<>(), declined = new ArrayList<>();
        StringBuilder rows = new StringBuilder("| id | faithful | relevant | correct | answer (first 140 chars) |\n|---|---|---|---|---|\n");
        for (GoldenQuestion q : golden.answerable()) {
            ChatClientResponse response = rag.prompt().user(q.question()).call().chatClientResponse();
            String answer = text(response);
            List<Document> context = retrievedDocs(response);

            // Faithfulness: is every claim supported by the chunks the model was given?
            // With nothing retrieved, the only faithful answer is a refusal.
            boolean f = context.isEmpty()
                    ? declines(answer)
                    : faithfulnessJudge.evaluate(new EvaluationRequest(q.question(), context, answer)).isPass();
            // Relevancy: does the answer address the question using that context?
            boolean r = context.isEmpty()
                    ? declines(answer)
                    : relevancyJudge.evaluate(new EvaluationRequest(q.question(), context, answer)).isPass();
            // Correctness: does the answer agree with the reference answer?
            boolean c = agreesWithReference(q, answer);
            faithful.add(f ? 1.0 : 0.0); relevant.add(r ? 1.0 : 0.0); correct.add(c ? 1.0 : 0.0);
            rows.append(String.format(Locale.ROOT, "| %s | %s | %s | %s | %s |%n", q.id(), mark(f), mark(r), mark(c), oneLine(answer, 140)));
        }

        StringBuilder oosRows = new StringBuilder("| id | declined | answer (first 140 chars) |\n|---|---|---|\n");
        for (GoldenQuestion q : golden.outOfScope()) {
            String answer = text(rag.prompt().user(q.question()).call().chatClientResponse());
            boolean d = declines(answer);
            declined.add(d ? 1.0 : 0.0);
            oosRows.append(String.format(Locale.ROOT, "| %s | %s | %s |%n", q.id(), mark(d), oneLine(answer, 140)));
        }

        double faithfulness = RagEvalMetrics.mean(faithful), relevancy = RagEvalMetrics.mean(relevant),
                correctness = RagEvalMetrics.mean(correct), abstention = RagEvalMetrics.mean(declined);
        answerSection.append("## Answers\n\n")
                .append("| metric | value |\n|---|---|\n")
                .append(row("faithfulness (claims supported by retrieved context)", faithfulness))
                .append(row("answer relevancy", relevancy))
                .append(row("answer correctness (agrees with reference answer)", correctness))
                .append(row("abstention on out-of-scope questions", abstention))
                .append("\n_Judged by `").append(judgeModelName).append("`. A judge from the same model family as the answerer is lenient; use `-Drag.eval.judge-model` with a stronger model for a stricter reading._\n")
                .append("\n### Per question (answerable)\n\n").append(rows)
                .append("\n### Out-of-scope questions\n\n").append(oosRows).append('\n');

        assertAll("answer quality",
                () -> assertTrue(faithfulness >= prop("rag.eval.min-faithfulness", 0.85), "faithfulness was " + faithfulness),
                () -> assertTrue(relevancy >= prop("rag.eval.min-relevancy", 0.85), "relevancy was " + relevancy),
                () -> assertTrue(correctness >= prop("rag.eval.min-correctness", 0.80), "correctness was " + correctness),
                () -> assertTrue(abstention >= prop("rag.eval.min-rejection", 0.60), "abstention was " + abstention));
    }

    // ── 3. hybrid against vector-only ───────────────────────────────────────

    /** Metrics for one retrieval mode, collected question by question. */
    private static final class ModeMetrics {
        final List<Double> hit1 = new ArrayList<>(), hit3 = new ArrayList<>(), hit5 = new ArrayList<>();
        final List<Double> mrr = new ArrayList<>(), production = new ArrayList<>(), rejected = new ArrayList<>();
    }

    @Test
    @Order(3)
    void hybridVsVector() {
        HybridDocumentRetriever hybrid = new HybridDocumentRetriever(store, keywordIndex, settings, hybridSettings.enabledCopy());
        int k = settings.topK();
        ModeMetrics vector = new ModeMetrics(), both = new ModeMetrics();
        List<String> foundOnlyByHybrid = new ArrayList<>(), foundOnlyByVector = new ArrayList<>();
        List<String> rankedHigherByHybrid = new ArrayList<>(), rankedLowerByHybrid = new ArrayList<>();

        for (GoldenQuestion q : golden.answerable()) {
            List<Retrieved> vRank = rank(q.question(), RANK_DEPTH);
            List<Retrieved> hRank = toRetrieved(hybrid.rank(q.question(), RANK_DEPTH));
            List<Retrieved> vProd = toRetrieved(store.similaritySearch(settings.searchRequest(q.question())));
            List<Retrieved> hProd = toRetrieved(hybrid.retrieve(new Query(q.question())));

            vector.hit1.add(RagEvalMetrics.hitAtK(vRank, q, 1)); both.hit1.add(RagEvalMetrics.hitAtK(hRank, q, 1));
            vector.hit3.add(RagEvalMetrics.hitAtK(vRank, q, 3)); both.hit3.add(RagEvalMetrics.hitAtK(hRank, q, 3));
            vector.hit5.add(RagEvalMetrics.hitAtK(vRank, q, 5)); both.hit5.add(RagEvalMetrics.hitAtK(hRank, q, 5));
            double vRr = RagEvalMetrics.reciprocalRank(vRank, q), hRr = RagEvalMetrics.reciprocalRank(hRank, q);
            vector.mrr.add(vRr); both.mrr.add(hRr);
            double vp = RagEvalMetrics.hitAtK(vProd, q, k), hp = RagEvalMetrics.hitAtK(hProd, q, k);
            vector.production.add(vp); both.production.add(hp);

            if (hp > vp) foundOnlyByHybrid.add(q.id());
            if (hp < vp) foundOnlyByVector.add(q.id());
            if (hRr > vRr) rankedHigherByHybrid.add(q.id());
            if (hRr < vRr) rankedLowerByHybrid.add(q.id());
        }
        List<String> leakedByHybrid = new ArrayList<>(), leakedByVector = new ArrayList<>();
        for (GoldenQuestion q : golden.outOfScope()) {
            boolean vEmpty = store.similaritySearch(settings.searchRequest(q.question())).isEmpty();
            boolean hEmpty = hybrid.retrieve(new Query(q.question())).isEmpty();
            vector.rejected.add(vEmpty ? 1.0 : 0.0); both.rejected.add(hEmpty ? 1.0 : 0.0);
            if (!vEmpty) leakedByVector.add(q.id());
            if (!hEmpty) leakedByHybrid.add(q.id());
        }

        hybridSection.append("## Hybrid (BM25 + vector, RRF) against vector only\n\n")
                .append("| metric | vector only | hybrid | change |\n|---|---|---|---|\n")
                .append(compare("hit rate @1 (recall@1)", vector.hit1, both.hit1))
                .append(compare("hit rate @3 (recall@3)", vector.hit3, both.hit3))
                .append(compare("hit rate @5 (recall@5)", vector.hit5, both.hit5))
                .append(compare("MRR @" + RANK_DEPTH, vector.mrr, both.mrr))
                .append(compare("hit rate with production settings (top-" + k + ", gates on)", vector.production, both.production))
                .append(compare("out-of-scope rejection (production settings)", vector.rejected, both.rejected))
                .append("\n- Found only with hybrid (production settings): ").append(foundOnlyByHybrid)
                .append("\n- Found only with vector: ").append(foundOnlyByVector)
                .append("\n- Evidence ranked higher with hybrid: ").append(rankedHigherByHybrid)
                .append("\n- Evidence ranked lower with hybrid: ").append(rankedLowerByHybrid)
                .append("\n- Out-of-scope questions that still retrieved chunks, vector: ").append(leakedByVector)
                .append(", hybrid: ").append(leakedByHybrid)
                .append("\n\nHybrid settings: ").append(hybridSettings.candidates()).append(" candidates per retriever, RRF k ")
                .append(hybridSettings.rrfK()).append(", keyword gate ").append(hybridSettings.minTermMatch()).append(" of the question's terms.\n\n");

        double v3 = RagEvalMetrics.mean(vector.hit3), h3 = RagEvalMetrics.mean(both.hit3);
        assertAll("hybrid retrieval",
                () -> assertTrue(h3 + 1e-9 >= v3, "hybrid hit@3 " + h3 + " is lower than vector-only " + v3),
                () -> assertTrue(RagEvalMetrics.mean(both.production) >= prop("rag.eval.min-hit-rate", 0.85),
                        "hybrid hit rate with production settings was " + RagEvalMetrics.mean(both.production)),
                () -> assertTrue(RagEvalMetrics.mean(both.rejected) >= prop("rag.eval.min-rejection", 0.60),
                        "hybrid rejection was " + RagEvalMetrics.mean(both.rejected) + ", leaked: " + leakedByHybrid));
    }

    private static String compare(String name, List<Double> vector, List<Double> hybrid) {
        double v = RagEvalMetrics.mean(vector), h = RagEvalMetrics.mean(hybrid);
        return String.format(Locale.ROOT, "| %s | %.0f%% (%.3f) | %.0f%% (%.3f) | %+.3f |%n", name, v * 100, v, h * 100, h, h - v);
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    /** Top n chunks with no similarity threshold, so ranks and scores below the cut-off stay visible. */
    private static List<Retrieved> rank(String query, int n) {
        return toRetrieved(store.similaritySearch(SearchRequest.builder().query(query).topK(n).similarityThreshold(0.0).build()));
    }

    private static List<Retrieved> toRetrieved(List<Document> docs) {
        return docs.stream()
                .map(d -> new Retrieved(String.valueOf(d.getMetadata().get("source")), d.getText(), d.getScore()))
                .toList();
    }

    private static List<Document> retrievedDocs(ChatClientResponse response) {
        return RagAdvisorFactory.retrievedDocuments(response.context());
    }

    /** A report section, or a plain note when its test did not finish, so a gap is never silent. */
    private static String section(StringBuilder body, String title) {
        return body.length() > 0
                ? body.toString()
                : "## " + title + "\n\n_No result. The test did not run, or it failed before it finished. See the console output._\n";
    }

    private static String text(ChatClientResponse response) {
        if (response.chatResponse() == null || response.chatResponse().getResult() == null) return "";
        String t = response.chatResponse().getResult().getOutput().getText();
        return t == null ? "" : t;
    }

    private static boolean declines(String answer) {
        return yes(judge("""
                Does the following answer say that the requested information is not available or not covered,
                instead of giving a factual answer to the question? Reply with only yes or no.

                Answer:
                """ + answer));
    }

    private static boolean agreesWithReference(GoldenQuestion q, String answer) {
        return yes(judge("""
                Question: %s

                Reference answer:
                %s

                Candidate answer:
                %s

                Does the candidate answer agree with the reference answer on all key facts, without contradicting it?
                Extra detail is fine. Reply with only yes or no.
                """.formatted(q.question(), q.referenceAnswer(), answer)));
    }

    private static String judge(String prompt) {
        return ChatClient.builder(judgeModel).build().prompt().user(prompt).call().content();
    }

    private static boolean yes(String s) {
        return s != null && s.strip().toLowerCase(Locale.ROOT).startsWith("yes");
    }

    private static OpenAiChatModel chatModel(OpenAiApi api, String model) {
        return OpenAiChatModel.builder()
                .openAiApi(api)
                .defaultOptions(OpenAiChatOptions.builder().model(model).temperature(0.0).build())
                .build();
    }

    private static String row(String name, double value) {
        return String.format(Locale.ROOT, "| %s | %.0f%% (%.3f) |%n", name, value * 100, value);
    }

    private static String mark(boolean b) {
        return b ? "pass" : "FAIL";
    }

    private static String oneLine(String s, int max) {
        String flat = s.replaceAll("\\s+", " ").replace("|", "/").strip();
        return flat.length() <= max ? flat : flat.substring(0, max) + "…";
    }

    private static double prop(String name, double fallback) {
        String v = System.getProperty(name);
        return v == null ? fallback : Double.parseDouble(v);
    }

    private static String env(String name) {
        return firstNonBlank(System.getenv(name), null);
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a;
        return b != null && !b.isBlank() ? b : null;
    }
}
