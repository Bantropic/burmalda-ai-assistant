package burmalda.service;

import burmalda.llm.LlmMessage;
import burmalda.observability.AgentTelemetry;
import burmalda.model.Session;
import burmalda.model.Message;

import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.springframework.http.HttpStatus.*;

@Service
public class SessionService {
    private final Map<String, Chat> chats = new LinkedHashMap<>();
    private final AgentRunner agent;
    private final AgentTelemetry telemetry;

    public SessionService(AgentRunner agent, AgentTelemetry telemetry) {
        this.agent = agent;
        this.telemetry = telemetry;
    }

    public synchronized List<Session> getSessions() {
        return chats.values().stream().map(chat -> chat.session).toList();
    }

    public synchronized Session createSession() {
        var session = new Session(UUID.randomUUID().toString(), "Чат " + (chats.size() + 1));
        chats.put(session.id(), new Chat(session));
        return session;
    }

    public List<Message> getMessages(String id) {
        var chat = findChat(id);
        synchronized (chat.messages) {
            return List.copyOf(chat.messages);
        }
    }

    public Message sendMessage(String id, String content) {
        var chat = findChat(id);
        if (!chat.busy.compareAndSet(false, true)) {
            throw new ResponseStatusException(CONFLICT, "Agent is already running in this session");
        }
        try {
            return telemetry.observe("agent.turn", "AGENT", observation -> {
                var userMessage = Message.create("user", content);
                observation.text("session.id", id);
                observation.text("burmalda.message_id", userMessage.id());
                observation.input(content, false);
                var context = new ArrayList<>(chat.context);
                context.add(new LlmMessage("user", content));
                Message answer;
                try {
                    answer = Message.create("assistant", agent.run(context));
                    chat.context.clear();
                    chat.context.addAll(context);
                } catch (ContextWindowExceededException overflow) {
                    answer = Message.create("assistant", overflow.getMessage());
                }
                synchronized (chat.messages) {
                    chat.messages.addAll(List.of(userMessage, answer));
                }
                observation.output(answer.content(), false);
                return answer;
            });
        } finally {
            chat.busy.set(false);
        }
    }

    private synchronized Chat findChat(String id) {
        var chat = chats.get(id);
        if (chat == null) throw new ResponseStatusException(NOT_FOUND, "Session not found");
        return chat;
    }

    private static class Chat {
        final Session session;
        final List<Message> messages = new ArrayList<>();
        final List<LlmMessage> context = new ArrayList<>();
        final AtomicBoolean busy = new AtomicBoolean();

        Chat(Session session) {
            this.session = session;
        }
    }
}
