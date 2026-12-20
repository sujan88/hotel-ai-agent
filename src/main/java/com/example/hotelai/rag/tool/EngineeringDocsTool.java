package com.example.hotelai.rag.tool;
import com.example.hotelai.tools.ToolRisk;
import com.example.hotelai.tools.ToolRiskLevel;

import com.example.hotelai.rag.tool.KnowledgeBaseTool.KnowledgeBaseResult;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * Search over the engineering documents (system architecture, APIs, data flow, database schema).
 * It has its own Qdrant collection and keyword index, separate from the guest-policy knowledge base,
 * and is offered only to the internal PlayerData chat.
 */
public class EngineeringDocsTool {

    static final String NOT_FOUND = "NO_MATCH: the engineering documents have nothing about this. Tell the user "
            + "you cannot find it in the engineering documents. Do not guess at architecture, APIs or schema.";

    private final KnowledgeBaseTool search;

    public EngineeringDocsTool(DocumentRetriever retriever) {
        this.search = new KnowledgeBaseTool(retriever);
    }

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "searchEngineeringDocs",
            description = "Search the ENGINEERING documents: system architecture, service and API design, "
                    + "the availability chain, the rate calendar, MySQL implementation, and the PlayerData "
                    + "database schema (tables, columns, joins). Call it for any 'how is X built', 'which "
                    + "table holds Y' or 'how does data flow' question. Do NOT call it for live player data; "
                    + "use the database tools for that. Answer only from the returned chunks.")
    public KnowledgeBaseResult searchEngineeringDocs(
            @ToolParam(description = "The engineering question, in the user's own words") String question,
            ToolContext toolContext) {
        return search.search(question, toolContext, NOT_FOUND);
    }
}
