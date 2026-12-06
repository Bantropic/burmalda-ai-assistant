package burmalda.service;

import burmalda.llm.*;
import burmalda.skills.SkillRegistry;
import burmalda.tools.ToolRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.springframework.http.HttpStatus.BAD_GATEWAY;

@Service
public class AgentRunner {
    private final LlmGatewayClient gateway;
    private final ToolRegistry tools;
    private final String systemPrompt;
    private final int maxToolRounds;
    private final int maxCallsPerRound;
    private final ContextCompactor compactor;

    public AgentRunner(LlmGatewayClient gateway, ToolRegistry tools, SkillRegistry skills,
                       @Value("${llm.model}") String model,
                       @Value("${agent.max-tool-rounds:8}") int maxToolRounds,
                       @Value("${agent.max-calls-per-round:16}") int maxCallsPerRound,
                       @Value("${agent.context-window}") int contextWindow,
                       @Value("${agent.max-output-tokens}") int maxOutputTokens,
                       @Value("${agent.safety-margin}") int safetyMargin) throws IOException {
        if (maxToolRounds < 1 || maxCallsPerRound < 1) throw new IllegalArgumentException("Agent limits must be positive");
        this.gateway = gateway;
        this.tools = tools;
        this.maxToolRounds = maxToolRounds;
        this.maxCallsPerRound = maxCallsPerRound;
        if (maxOutputTokens <= 0 || safetyMargin < 0 || contextWindow <= (long) maxOutputTokens + safetyMargin)
            throw new IllegalArgumentException("Invalid context window, output limit or safety margin");
        this.compactor = new ContextCompactor(gateway, model, skills.load("context-compaction"),
                contextWindow - maxOutputTokens - safetyMargin, maxOutputTokens);
        String prompt = new ClassPathResource("prompts/AGENTS.md")
                .getContentAsString(StandardCharsets.UTF_8).strip();
        if (prompt.isBlank()) throw new IllegalStateException("System prompt is required");
        this.systemPrompt = prompt + "\n\n" + skills.catalog();
    }

    // Mutates the working context only; SessionService commits it after success.
    String run(ConversationContext context) {
        int currentTurn = context.history.size() - 1;
        for (int round = 0; round <= maxToolRounds; round++) {
            var request = compactor.prepare(context, currentTurn, systemPrompt, tools.definitions());
            var response = gateway.complete(request);
            var answer = response.choices().get(0).message();
            if (!answer.hasToolCalls()) {
                context.history.add(new LlmMessage("assistant", answer.content()));
                return answer.content();
            }
            if (round == maxToolRounds || answer.toolCalls().size() > maxCallsPerRound)
                throw new ResponseStatusException(BAD_GATEWAY, "Agent tool call limit exceeded");
            context.history.add(new LlmMessage("assistant", answer.content(), answer.toolCalls(), null));
            for (var call : answer.toolCalls()) {
                String result = tools.execute(call.function().name(), call.function().arguments(), call.id());
                context.history.add(new LlmMessage("tool", result, null, call.id()));
            }
        }
        throw new IllegalStateException("Unreachable agent state");
    }
}
