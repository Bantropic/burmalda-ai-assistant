package burmalda.skills;

import org.springframework.stereotype.Component;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Component
public class SkillRegistry {
    public record Skill(String id, String description, String instructions) {}
    private final Map<String, Skill> skills = new TreeMap<>();

    public SkillRegistry() throws IOException {
        var resources = new PathMatchingResourcePatternResolver()
                .getResources("classpath*:skills/*/SKILL.md");
        for (var resource : resources) {
            var source = resource.getContentAsString(StandardCharsets.UTF_8).replace("\r\n", "\n");
            var skill = parse(source);
            var path = resource.getURL().toString();
            if (!path.endsWith("/" + skill.id() + "/SKILL.md"))
                throw new IllegalArgumentException("Skill name must match directory: " + path);
            if (skills.putIfAbsent(skill.id(), skill) != null)
                throw new IllegalArgumentException("Duplicate skill: " + skill.id());
        }
    }

    static Skill parse(String source) {
        if (!source.startsWith("---\n")) throw new IllegalArgumentException("Skill requires YAML front matter");
        int end = source.indexOf("\n---\n", 4);
        if (end < 0) throw new IllegalArgumentException("Unclosed skill front matter");
        var options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        Object parsed = new Yaml(new SafeConstructor(options)).load(source.substring(4, end));
        if (!(parsed instanceof Map<?, ?> metadata)
                || !(metadata.get("name") instanceof String id) || !id.matches("[a-z0-9]+(?:-[a-z0-9]+)*")
                || !(metadata.get("description") instanceof String description) || description.isBlank())
            throw new IllegalArgumentException("Skill requires name and description");
        String instructions = source.substring(end + 5).strip();
        if (instructions.isBlank()) throw new IllegalArgumentException("Skill instructions are empty: " + id);
        return new Skill(id, description.strip(), instructions);
    }

    public String catalog() {
        var result = new StringBuilder("Доступные скиллы. Для полной инструкции вызови load_skill(id):\n");
        skills.values().forEach(s -> result.append("- ").append(s.id()).append(": ")
                .append(s.description()).append("\n"));
        return result.toString().strip();
    }

    public String load(String id) {
        var skill = skills.get(id);
        if (skill == null) throw new IllegalArgumentException("Unknown skill: " + id);
        return skill.instructions();
    }
}
