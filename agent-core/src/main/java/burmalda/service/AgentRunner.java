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
    private final String model;
    private final String systemPrompt;
    private final int maxToolRounds;
    private final int maxCallsPerRound;

    public AgentRunner(LlmGatewayClient gateway, ToolRegistry tools, SkillRegistry skills,
            @Value("${llm.model}") String model,
            @Value("${agent.max-tool-rounds:8}") int maxToolRounds,
            @Value("${agent.max-calls-per-round:16}") int maxCallsPerRound) throws IOException {
        if (maxToolRounds < 1 || maxCallsPerRound < 1) throw new IllegalArgumentException("Agent limits must be positive");
        this.gateway = gateway;
        this.tools = tools;
        this.model = model;
        this.maxToolRounds = maxToolRounds;
        this.maxCallsPerRound = maxCallsPerRound;
        String prompt = new ClassPathResource("prompts/AGENTS.md")
                .getContentAsString(StandardCharsets.UTF_8).strip();
        if (prompt.isBlank()) throw new IllegalStateException("System prompt is required");
        this.systemPrompt = prompt + "\n\n" + skills.catalog();
    }

    // Mutates the working context only; SessionService commits it after success.
    public String run(List<LlmMessage> context) {
        for (int round = 0; round <= maxToolRounds; round++) {
            var messages = new ArrayList<LlmMessage>();
            messages.add(new LlmMessage("system", systemPrompt));
            messages.addAll(context);
            var response = gateway.complete(new LlmRequest(model, messages, false, tools.definitions()));
            var answer = response.choices().get(0).message();
            if (!answer.hasToolCalls()) {
                context.add(new LlmMessage("assistant", answer.content()));
                return answer.content();
            }
            if (round == maxToolRounds || answer.toolCalls().size() > maxCallsPerRound)
                throw new ResponseStatusException(BAD_GATEWAY, "Agent tool call limit exceeded");
            context.add(new LlmMessage("assistant", answer.content(), answer.toolCalls(), null));
            for (var call : answer.toolCalls()) {
                String result = tools.execute(call.function().name(), call.function().arguments(), call.id());
                context.add(new LlmMessage("tool", result, null, call.id()));
            }
        }
        throw new IllegalStateException("Unreachable agent state");
    }
}
