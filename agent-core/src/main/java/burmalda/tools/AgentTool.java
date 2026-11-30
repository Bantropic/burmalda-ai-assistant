package burmalda.tools;

public interface AgentTool<P> {
    String name();
    String description();
    Class<P> parametersType();
    String execute(P parameters);
}
