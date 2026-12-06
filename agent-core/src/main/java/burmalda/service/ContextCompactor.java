package burmalda.service;

import burmalda.llm.*;
import burmalda.tools.ToolDefinition;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.springframework.web.server.ResponseStatusException;
import java.util.ArrayList;
import java.util.List;
import static org.springframework.http.HttpStatus.BAD_GATEWAY;

final class ContextCompactor {
    private static final ObjectWriter TRANSCRIPT = JsonMapper.builder().build().writer();
    private final LlmGatewayClient gateway;
    private final String model;
    private final String instructions;
    private final int budget;
    private final int outputLimit;

    ContextCompactor(LlmGatewayClient gateway, String model, String instructions, int budget, int outputLimit) {
        this.gateway = gateway;
        this.model = model;
        this.instructions = instructions;
        this.budget = budget;
        this.outputLimit = outputLimit;
    }

    LlmRequest prepare(ConversationContext context, int currentTurn, String system, List<ToolDefinition> tools) {
        var request = chatRequest(system, context.summary,
                context.history.subList(context.summarizedMessageCount, context.history.size()), tools);
        if (gateway.countTokens(request) <= budget) return request;

        var active = context.history.subList(currentTurn, context.history.size());
        if (currentTurn == context.summarizedMessageCount && context.summary == null)
            throw new ContextWindowExceededException();
        long mandatorySize = gateway.countTokens(chatRequest(system, null, active, tools));
        if (mandatorySize >= budget) throw new ContextWindowExceededException();

        // Prefer to retain the entire previous turn as well as the active one.
        int previousTurn = currentTurn - 1;
        while (previousTurn > context.summarizedMessageCount
                && !context.history.get(previousTurn).role().equals("user")) previousTurn--;
        int target = budget - Math.max(1, budget / 8);
        while (context.summarizedMessageCount < currentTurn) {
            int end = context.summarizedMessageCount < previousTurn ? previousTurn : currentTurn;
            summarizeChunk(context, end);
            request = chatRequest(system, context.summary,
                    context.history.subList(context.summarizedMessageCount, context.history.size()), tools);
            long size = gateway.countTokens(request);
            if (size <= target || (context.summarizedMessageCount == currentTurn && size <= budget))
                return request;
        }
        // The active tool results may have grown after all preceding messages were summarized.
        // Try a shorter summary once, then check the actual assembled request again.
        int remaining = (int) (budget - mandatorySize);
        var shorter = summaryRequest(context.summary, List.of(), Math.min(remaining, Math.max(1, outputLimit / 2)));
        if (gateway.countTokens(shorter) <= budget) {
            String summary = completeSummary(shorter);
            request = chatRequest(system, summary, active, tools);
            if (gateway.countTokens(request) <= budget) {
                context.summary = summary;
                return request;
            }
        }
        throw new ContextWindowExceededException();
    }

    private LlmRequest chatRequest(String system, String summary, List<LlmMessage> tail, List<ToolDefinition> tools) {
        var messages = new ArrayList<LlmMessage>();
        messages.add(new LlmMessage("system", system));
        if (summary != null) messages.add(new LlmMessage("assistant", "Резюме предыдущего разговора:\n" + summary));
        messages.addAll(tail);
        return new LlmRequest(model, messages, false, tools, outputLimit);
    }

    private void summarizeChunk(ConversationContext context, int limit) {
        int start = context.summarizedMessageCount;
        var ends = new ArrayList<Integer>();
        for (int i = start; i < limit;) {
            i++;
            // All consecutive tool results belong to the preceding assistant call.
            while (i < limit && context.history.get(i).role().equals("tool")) i++;
            ends.add(i);
        }
        int low = 0, high = ends.size() - 1;
        LlmRequest best = null;
        int next = start;
        while (low <= high) {
            int mid = low + (high - low) / 2;
            int end = ends.get(mid);
            var candidate = summaryRequest(context.summary, context.history.subList(start, end), outputLimit);
            if (gateway.countTokens(candidate) <= budget) {
                best = candidate;
                next = end;
                low = mid + 1;
            } else {
                high = mid - 1;
            }
        }
        if (best == null) {
            var message = context.history.get(start);
            if (ends.get(0) != start + 1 || message.toolCalls() != null || message.content() == null)
                throw new ContextWindowExceededException();
            context.summary = summarizeTextParts(context.summary, message.role(), message.content());
            context.summarizedMessageCount = start + 1;
            return;
        }
        context.summary = completeSummary(best);
        context.summarizedMessageCount = next;
    }

    // Only split plain text. A tool call and all its results remain one protocol unit.
    private String summarizeTextParts(String previous, String role, String text) {
        int length = text.codePointCount(0, text.length());
        if (length < 2) throw new ContextWindowExceededException();
        int middle = text.offsetByCodePoints(0, length / 2);
        for (String part : List.of(text.substring(0, middle), text.substring(middle))) {
            var request = summaryRequest(previous, List.of(new LlmMessage(role, part)), outputLimit);
            previous = gateway.countTokens(request) <= budget
                    ? completeSummary(request) : summarizeTextParts(previous, role, part);
        }
        return previous;
    }

    private String completeSummary(LlmRequest request) {
        var answer = gateway.complete(request).choices().get(0).message();
        if (answer.hasToolCalls() || answer.content() == null || answer.content().isBlank())
            throw new ResponseStatusException(BAD_GATEWAY, "Model returned an invalid context summary");
        return answer.content().strip();
    }

    private LlmRequest summaryRequest(String previous, List<LlmMessage> messages, int maxTokens) {
        record Transcript(String previousSummary, List<LlmMessage> history) {}
        try {
            var data = TRANSCRIPT.writeValueAsString(new Transcript(previous, messages));
            return new LlmRequest(model, List.of(new LlmMessage("system", instructions),
                    new LlmMessage("user", data)), false, List.of(), Math.min(maxTokens, Math.max(1, budget / 8)));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize conversation for compaction", e);
        }
    }
}
