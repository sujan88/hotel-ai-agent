package com.example.hotelai.rag;

import com.example.hotelai.rag.Bm25Index.KeywordHit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The keyword index on tiny hand-made chunks. No network, no Spring. */
class Bm25IndexTest {

    private Bm25Index index;

    private static Document chunk(String id, String text) {
        return Document.builder().id(id).text(text).metadata("source", id + ".md").build();
    }

    @BeforeEach
    void setUp() {
        index = new Bm25Index();
        index.replaceAll(List.of(
                chunk("flag", "Multi-rate combinations are created only when IncludeAvailableRoomsOnly = true is set on the request."),
                chunk("api", "The response includes hasMultiRatePlans on each availableRatePlans object."),
                chunk("comp", "Comp restrictions limit how many comp nights a guest can book each month."),
                chunk("codes", "Failure codes include RESERVE_OFFER_ID_ALREADY_REDEEMED and REDEEM_POINTS_FAILED."),
                chunk("saga", "Redeem first, then save the reservation. A later failure voids the offer.")));
    }

    @Test
    void anExactIdentifierFindsItsChunkFirst() {
        List<KeywordHit> hits = index.search("IncludeAvailableRoomsOnly", 3);
        assertFalse(hits.isEmpty());
        assertEquals("flag", hits.get(0).document().getId());
    }

    @Test
    void aCamelCaseIdentifierIsFoundThroughItsWords() {
        // Nobody types the identifier. They type the words. The analyser splits hasMultiRatePlans into them.
        List<KeywordHit> hits = index.search("has multi rate plans", 3);
        assertEquals("api", hits.get(0).document().getId());
        assertEquals(hits.get(0).queryTerms(), hits.get(0).matchedTerms(), "every query term is in the chunk");
    }

    @Test
    void anUnderscoreConstantIsFoundThroughItsWords() {
        List<KeywordHit> hits = index.search("offer id already redeemed", 3);
        assertEquals("codes", hits.get(0).document().getId());
    }

    @Test
    void stemmingMatchesSingularAndPlural() {
        assertEquals("comp", index.search("restriction", 3).get(0).document().getId());
        assertEquals("comp", index.search("restricting nights", 3).get(0).document().getId());
    }

    @Test
    void stopWordsAreIgnored() {
        assertTrue(index.search("what is the", 5).isEmpty());
    }

    @Test
    void termCoverageCountsDistinctQueryTermsFoundInTheChunk() {
        // Four distinct terms (france, capital, comp, nights). Only comp and nights are in the "comp" chunk.
        KeywordHit hit = index.search("france capital comp nights", 3).get(0);
        assertEquals("comp", hit.document().getId());
        assertEquals(4, hit.queryTerms());
        assertEquals(2, hit.matchedTerms());
        assertEquals(0.5, hit.termCoverage(), 1e-9);
    }

    @Test
    void aQuestionWithNoMatchingWordFindsNothing() {
        assertTrue(index.search("capital of France", 5).isEmpty());
    }

    @Test
    void searchSyntaxInTheQuestionHasNoSpecialMeaning() {
        // The text is analysed into plain terms, never parsed as a Lucene query.
        assertDoesNotThrow(() -> index.search("comp AND (nights OR \"month\") * ~2 -guest field:text", 5));
        assertDoesNotThrow(() -> index.search("(((", 5));
        assertTrue(index.search("*:*", 5).isEmpty(), "a match-everything query must not match everything");
    }

    @Test
    void anEmptyIndexOrBlankQueryReturnsNothing() {
        assertTrue(new Bm25Index().search("comp", 5).isEmpty());
        assertTrue(index.search("   ", 5).isEmpty());
        assertTrue(index.search(null, 5).isEmpty());
        assertTrue(index.search("comp", 0).isEmpty());
    }

    @Test
    void replaceAllSwapsTheWholeIndex() {
        assertEquals(5, index.size());
        index.replaceAll(List.of(chunk("new", "Totally different content about parking.")));
        assertEquals(1, index.size());
        assertTrue(index.search("comp restrictions", 5).isEmpty());
        assertEquals("new", index.search("parking", 5).get(0).document().getId());
        index.replaceAll(List.of());
        assertEquals(0, index.size());
    }

    @Test
    void hitsKeepTheOriginalChunkAndItsMetadata() {
        Document found = index.search("IncludeAvailableRoomsOnly", 1).get(0).document();
        assertEquals("flag.md", found.getMetadata().get("source"));
        assertTrue(found.getText().contains("IncludeAvailableRoomsOnly"));
    }
}
