# RAG evaluation

How we know the knowledge-base RAG works, and how to tell when a change makes it worse.

## What is measured

| Layer | Metric | Question it answers |
|---|---|---|
| Retrieval | hit rate @1 / @3 / @5 (recall@k) | Is a chunk that contains the answer in the top k results? |
| Retrieval | phrase recall @3 (context recall) | Did we fetch everything needed to answer? |
| Retrieval | precision @3 (context precision) | How much of what we fetched is useful? |
| Retrieval | MRR | How high does the first useful chunk rank? |
| Retrieval | out-of-scope rejection rate | Do unrelated questions retrieve nothing at the production threshold? |
| Answer | faithfulness | Is every claim supported by the retrieved chunks? (Spring AI `FactCheckingEvaluator`) |
| Answer | relevancy | Does the answer address the question using that context? (Spring AI `RelevancyEvaluator`) |
| Answer | correctness | Does the answer agree with a hand-written reference answer? (LLM judge) |
| Answer | abstention | Does the model decline when the context does not cover the question? |

A retrieved chunk counts as **evidence** only if it comes from an expected file **and** contains an expected phrase.
That is stricter than "right file".

## Files

- `src/test/resources/rag-eval/golden-questions.json`: the golden set. 29 answerable questions
  (expected source, evidence phrases, reference answer) and 5 out-of-scope questions.
- `RagEvalMetrics`: the metric maths, plain functions.
- `RagSearchSettings` (main code): top-k and similarity threshold. The chat and the evaluation both read it,
  so the evaluation measures what users get. Set them with `app.rag.top-k` and `app.rag.similarity-threshold`.

## Two kinds of test

**Always on (`mvn test`, no network, no keys):**
- `RagEvalMetricsTest` checks the metric maths on hand-computed examples.
- `GoldenSetTest` checks the golden set against the real docs and the real chunking. Every expected phrase must sit
  inside one chunk of its source, so editing a doc cannot silently break the set.

**Opt-in (`RagLiveEvalTest`, calls OpenAI):**

```bash
OPENAI_API_KEY=... OPENAI_EMBEDDING_KEY=... \
  mvn test -Drag.eval=true -Dtest=RagLiveEvalTest
```

It ingests the real docs with the real `KnowledgeBaseLoader` into a throwaway Qdrant collection (your real collection is
not touched, and the temporary one is deleted afterwards), runs every golden question, and writes
`target/rag-eval/report.md`. Cost is roughly 100 small API calls.

## Hybrid retrieval (BM25 + vector)

Vector search blurs exact tokens, and these docs are full of identifiers such as `IncludeAvailableRoomsOnly`,
`notifyUnReserveOffers` and `RESERVE_OFFER_ID_ALREADY_REDEEMED`. Hybrid retrieval runs BM25 keyword search and
vector search on the same question and merges the two ranked lists with Reciprocal Rank Fusion (RRF): each
chunk scores the sum of `1 / (60 + rank)` over the lists it appears in, so the two score scales never need
to be compared.

**Switch.** `app.rag.hybrid.enabled` in `application.properties`. It is **off by default**. Turn it on after the
comparison below shows it helps. The chat tool and the evaluation's retrieval tests use the same retriever and settings. The evaluation's
answer tests still wrap it in an advisor, so they do not exercise the model's choice to call the tool.

| Class | Job |
|---|---|
| `Bm25Index` | Lucene index over the chunks, rebuilt from the docs on every start. Splits identifiers (`hasMultiRatePlans` becomes words), stems, drops stop words and question words. The question is analysed into plain terms and never parsed as search syntax. |
| `ReciprocalRankFusion` | The merge. |
| `HybridDocumentRetriever` | Runs both searches, applies the relevance gates, fuses, cuts to top-k. |
| `RagAdvisorFactory` | `retriever(...)` builds the retriever the chat uses (hybrid or vector only). `create(...)` builds the advisor variants, now used only by the live evaluation. |
| `KnowledgeBaseTool` | The chat reaches RAG through the `searchKnowledgeBase` tool. The model calls it for policy questions only, so availability and other live requests never run retrieval or show sources. `RagSourceCollector` carries the returned chunks to the controller's trailing `sources` event. |

**Relevance gates.** Fusion only ranks, so each side is gated first. A vector hit must reach the usual similarity
threshold (0.55). A keyword hit must contain at least two of the question's distinct terms and more than half of
them (`app.rag.hybrid.min-term-match`, default 0.6). If both lists are empty, nothing is retrieved.

**Why the gate is 0.6.** `Bm25GoldenSetTest#printGateSweep` prints what each setting keeps and leaks. At 0.5,
"How do I reset my password for the booking engine?" slipped through on the words "booking" and "engine". At 0.6
nothing leaks and one question (M9) loses its keyword evidence, which vector search can still find. This is tuned on a
small set, so re-run the sweep as the golden set grows.

**One trap handled in code.** Spring AI's `RetrievalAugmentationAdvisor` rewrites the user's message into "you cannot
answer" when nothing is retrieved. This chat client also handles bookings and tools, so the factory sets
`allowEmptyContext(true)`. `RagAdvisorFactoryTest` fails if that is ever removed.

**Measured without any API key** (`Bm25GoldenSetTest`, keyword search alone on the real chunks, 29 answerable questions):
hit@1 0.93, hit@3 1.00, hit@5 1.00, MRR 0.96; the gate rejects all 5 out-of-scope questions and costs one
question (M9) its keyword evidence. The golden set includes six identifier-style questions that favour BM25, so this
overstates how it would do on a typical question mix. The honest comparison is the live one:

```bash
OPENAI_API_KEY=... OPENAI_EMBEDDING_KEY=... mvn test -Drag.eval=true -Dtest=RagLiveEvalTest
```

`hybridVsVector` writes a table of vector-only against hybrid (recall@1/3/5, MRR, production hit rate, rejection)
and lists the questions each mode wins. Adopt hybrid only if hit@3 does not drop and rejection stays above its pass mark.
Add `-Drag.eval.hybrid=true` to also run the answer-quality test with hybrid retrieval.

## Pass marks

Defaults, override with `-D`: hit rate 0.85 (`rag.eval.min-hit-rate`), rejection 0.60 (`rag.eval.min-rejection`),
faithfulness 0.85, relevancy 0.85 (`rag.eval.min-faithfulness`, `rag.eval.min-relevancy`), correctness 0.80
(`rag.eval.min-correctness`). Treat the first run as a baseline: record the numbers, then tighten.

## How to read the report

- **Hit rate low, phrase recall low:** retrieval is missing the answer. Look at chunking, the embedding model, and
  whether the question needs query rewriting.
- **Hit rate fine at k=5 but low at k=1 or the production setting:** the answer is retrieved but ranked low or cut by
  the threshold. A reranker or a lower threshold helps.
- **Rejection low:** the threshold is below what unrelated questions score. The calibration block in the report shows the
  weakest in-scope score and the strongest out-of-scope score. If they overlap, no single threshold works, and the
  fix is a reranker, hybrid search, or a better embedding model.
- **Faithfulness low but retrieval good:** the model is adding claims that the chunks do not support. Tighten the prompt.
- **Correctness low but faithfulness high:** the answer is grounded but incomplete or off-target.

## Known limits

- The judge is an LLM. Using the same model family to answer and judge is lenient. Use `-Drag.eval.judge-model`
  with a stronger model for a stricter reading, and spot-check a sample of judgements by hand.
- 34 questions give a rough signal, not statistics. Add a question for every bug a user reports.
- The answering step uses a compact prompt, not the full production prompt with tools, memory and HTML cards.
  It measures the retrieval and grounding behaviour, not the full chat.
