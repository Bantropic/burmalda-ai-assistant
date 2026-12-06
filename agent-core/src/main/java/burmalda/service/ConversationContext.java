package burmalda.service;

import burmalda.llm.LlmMessage;
import java.util.ArrayList;
import java.util.List;

final class ConversationContext {
    final List<LlmMessage> history;
    String summary;
    // Index in model history, which also includes tool calls and results.
    int summarizedMessageCount;

    ConversationContext() {
        history = new ArrayList<>();
    }

    ConversationContext(ConversationContext saved) {
        history = new ArrayList<>(saved.history);
        summary = saved.summary;
        summarizedMessageCount = saved.summarizedMessageCount;
    }
}
