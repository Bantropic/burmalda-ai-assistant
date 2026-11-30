package burmalda.llm;

public record ToolCall(String id, String type, Function function) {
    public record Function(String name, String arguments) {}
}
