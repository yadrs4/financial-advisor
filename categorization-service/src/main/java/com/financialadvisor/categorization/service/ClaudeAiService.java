package com.financialadvisor.categorization.service;

import com.financialadvisor.categorization.exception.ClaudeApiUnavailableException;
import com.financialadvisor.categorization.model.enums.Category;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class ClaudeAiService {

    private final WebClient anthropicWebClient;
    private final JsonMapper jsonMapper;

    @Value("${anthropic.model}")
    private String model;

    private static final List<String> VALID_CATEGORIES = Arrays.stream(Category.values())
            .filter(c -> c != Category.PENDING && c != Category.INCOME)// INCOME-type transactions never reach Claude at all
            .map(Enum::name)
            .collect(Collectors.toList());

    public record CategorizationRequest(UUID transactionId, String description, String amount) {}


    /**
     * The lightweight single-transaction shape — bare "return one
     * category word" prompt, no JSON array wrapper, no idx correlation
     * needed since there's only one possible answer. Meaningfully cheaper
     * for Claude to produce than the batch format, which matters most for
     * a manual "Add Transaction". Any lone background-
     * flush-of-one (a PLAID_SYNC/SEEDING/RECOVERY buffer that happened to
     * idle-flush with just one item) or any single-row CSV import takes this
     * same path too, for the same efficiency reason.
     */
    public Category categorizeSingle(CategorizationRequest item) {
        String prompt = """
            You are a financial transaction categorizer. Given a transaction description and amount,
            return ONLY one category from this exact list (no other text, no punctuation):
            
            %s
            
            Transaction description: %s
            Amount: $%s
            
            Category:""".formatted(String.join(", ", VALID_CATEGORIES), item.description(), item.amount());

        try {
            Map<String, Object> requestBody = Map.of(
                    "model", model,
                    "max_tokens", 50,
                    "messages", List.of(Map.of("role", "user", "content", prompt))
            );

            String rawResponse = anthropicWebClient.post()
                    .uri("/v1/messages")
                    .bodyValue(requestBody)
                    .retrieve()
                    .bodyToMono(String.class)
                    .block();

            JsonNode root = jsonMapper.readTree(rawResponse);
            String text = root.path("content").get(0).path("text").asString().trim().toUpperCase();

            Category category;
            try {
                category = Category.valueOf(text);
            } catch (IllegalArgumentException e) {
                log.warn("Claude returned unrecognised category for single transactionId={}: {}",
                        item.transactionId(), text);
                category = Category.OTHER;
            }

            return category;

        } catch (Exception e) {
            log.error("Claude single-transaction call failed for transactionId={}: {}",
                    item.transactionId(), e.getMessage());
            return null; // absent, not defaulted — same "unprocessed, retries via SQS" contract as the batch path
        }
    }

    /**
     * Categorizes a batch of transactions in a single Claude call — genuinely
     * size-agnostic here; how many arrive is decided entirely upstream by
     * CategorizationConsumer's source-aware batching policy.
     *
     * The call itself either succeeds or fails as a whole. On failure
     * (network, auth, rate limit, outage), nothing in the batch is touched
     * at all — propagates as ClaudeApiUnavailableException, so every message
     * goes through the same SQS retry path as any other failure and
     * ultimately the DLQ if retries are exhausted. On success, per-entry
     * outcomes are handled by parseBatchResponse — see its own Javadoc for
     * how a present-but-unparseable answer differs from an entry Claude
     * never addressed at all.
     */
    public Map<UUID, Category> categorizeBatch(List<CategorizationRequest> items) {
        if (items.isEmpty()) {
            return Map.of();
        }

        String prompt = buildBatchPrompt(items);

        Map<String, Object> requestBody = Map.of(
                "model", model,
                "max_tokens", 150 + (items.size() * 60),   // budgets ~60/entry —  (this is very likely more headroom than actually needed)
                "messages", List.of(Map.of("role", "user", "content", prompt))
        );

        String rawResponse;
        try {
            rawResponse = anthropicWebClient.post()
                    .uri("/v1/messages")
                    .bodyValue(requestBody)
                    .retrieve()
                    .bodyToMono(String.class)
                    .block();
        } catch (Exception e) {
            log.error("Claude batch API call failed for {} transactions — none processed, " +
                            "propagating so SQS retries {}",
                    items.size(), e.getMessage());
            throw new ClaudeApiUnavailableException(
                    "Claude batch call failed for " + items.size() + " transactions", e);
        }

        return parseBatchResponse(rawResponse, items);
    }

    private String buildBatchPrompt(List<CategorizationRequest> items) {
        StringBuilder transactionList = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            transactionList.append("  {\"idx\": %d, \"description\": \"%s\", \"amount\": %s}"
                    .formatted(i, items.get(i).description().replace("\"", "'"), items.get(i).amount()));
            if (i < items.size() - 1) transactionList.append(",\n");
        }

        return """
            You are a financial transaction categorizer. For EACH transaction below,
            return exactly one category from this list:
            
            %s
            
            Transactions:
            [
            %s
            ]
            
            Respond with ONLY a JSON array, one entry per transaction, no markdown fences,
            no preamble, preserving each transaction's original "idx":
            [{"idx": 0, "category": "..."}, ...]
            """.formatted(String.join(", ", VALID_CATEGORIES), transactionList);
    }


    /**
     * Two distinct per-entry outcomes, handled differently on purpose:
     *   - Entry present, category string unparseable → falls back to OTHER
     *     for that one transaction. Claude did answer, just with something
     *     that doesn't map to a real Category.
     *   - Entry absent entirely (truncated response, or Claude simply
     *     skipped it) → left out of the returned map completely, NOT
     *     defaulted to OTHER. Nothing was learned about that transaction,
     *     so CategorizationService leaves its message unprocessed and lets
     *     SQS retry it, rather than silently marking it "done."
     *
     * A whole-call failure (Claude never responds at all) is not this
     * method's concern — see categorizeBatch, which propagates
     * ClaudeApiUnavailableException before this method is ever reached.
     */
    private Map<UUID, Category> parseBatchResponse(String rawResponse, List<CategorizationRequest> items) {
        Map<UUID, Category> results = new HashMap<>();

        try {
            JsonNode root = jsonMapper.readTree(rawResponse);
            String text = root.path("content").get(0).path("text").asString().trim();
            String stopReason = root.path("stop_reason").asString();

            JsonNode usage = root.path("usage");
            int inputTokens = usage.path("input_tokens").asInt(-1);
            int outputTokens = usage.path("output_tokens").asInt(-1);
            double tokensPerEntry = items.isEmpty() ? 0 : (double) outputTokens / items.size();

            log.info("Claude batch response for {} transactions: input_tokens={}, output_tokens={}, " +
                            "~{}/entry, stop_reason={}",
                    items.size(), inputTokens, outputTokens,
                    String.format("%.1f", tokensPerEntry), stopReason);

            JsonNode categorized;
            try {
                categorized = jsonMapper.readTree(text);
            } catch (Exception parseEx) {
                log.warn("Response truncated or malformed (stop_reason={}) for a {}-item batch — " +
                                "salvaging complete entries, remainder left unprocessed for SQS retry",
                        stopReason, items.size());
                categorized = salvageCompleteEntries(text);
            }

            for (JsonNode entry : categorized) {
                int idx = entry.path("idx").asInt(-1);
                if (idx < 0 || idx >= items.size()) {
                    log.warn("Claude returned an out-of-range idx in batch response: {}", idx);
                    continue;
                }

                String categoryStr = entry.path("category").asString().trim().toUpperCase();
                UUID realId = items.get(idx).transactionId();

                try {
                    results.put(realId, Category.valueOf(categoryStr));
                } catch (IllegalArgumentException e) {
                    results.put(realId, Category.OTHER);
                }
            }
        } catch (Exception e) {
            log.error("Failed to parse Claude batch response: {}", rawResponse, e);
        }

        int recovered = results.size();
        if (recovered < items.size()) {
            log.warn("Batch categorization: {} of {} transactions recovered, {} left unprocessed for retry",
                    recovered, items.size(), items.size() - recovered);
        }

        return results; // absent entries stay absent — CategorizationService leaves them unprocessed, never defaults
    }

    /**
     * Extracts every syntactically complete {"idx": N, "category": "..."}
     * object from raw text via regex, regardless of whether the overall
     * array is well-formed JSON — a truncated trailing entry simply won't
     * match the pattern and is correctly dropped, while every entry that
     * completed before the truncation point is recovered. Matches the
     * current idx-based correlation format (an unquoted integer key).
     */
    private JsonNode salvageCompleteEntries(String text) {
        var pattern = java.util.regex.Pattern.compile(
                "\\{\\s*\"idx\"\\s*:\\s*(\\d+)\\s*,\\s*\"category\"\\s*:\\s*\"([^\"]+)\"\\s*\\}");
        var matcher = pattern.matcher(text);

        var arrayNode = jsonMapper.createArrayNode();
        while (matcher.find()) {
            var obj = jsonMapper.createObjectNode();
            obj.put("idx", Integer.parseInt(matcher.group(1)));
            obj.put("category", matcher.group(2));
            arrayNode.add(obj);
        }
        return arrayNode;
    }
}