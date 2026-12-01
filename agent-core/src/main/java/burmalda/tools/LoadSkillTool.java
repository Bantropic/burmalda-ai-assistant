package burmalda.tools;

import burmalda.skills.SkillRegistry;
import org.springframework.stereotype.Component;

@Component
public class LoadSkillTool implements AgentTool<LoadSkillTool.Params> {
    public record Params(@ToolParam(description = "Идентификатор скилла из каталога") String id) {}
    private final SkillRegistry skills;
    public LoadSkillTool(SkillRegistry skills) { this.skills = skills; }
    public String name() { return "load_skill"; }
    public String description() { return "Загрузить полную инструкцию скилла из каталога"; }
    public Class<Params> parametersType() { return Params.class; }
    public String execute(Params params) { return skills.load(params.id()); }
}
