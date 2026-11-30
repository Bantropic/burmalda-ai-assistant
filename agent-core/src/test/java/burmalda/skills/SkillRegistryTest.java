package burmalda.skills;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SkillRegistryTest {
    @Test void discoversBundledSkillAndRejectsUnknownIds() throws Exception {
        var skills = new SkillRegistry();
        assertTrue(skills.catalog().contains("study-quiz"));
        assertTrue(skills.load("study-quiz").contains("задавай по одному"));
        assertThrows(IllegalArgumentException.class, () -> skills.load("../prompts/AGENTS.md"));
    }
    @Test void validatesMetadataAndBody() {
        for (String invalid : new String[]{"text", "---\nname: test\n", 
                "---\nname: test\n---\nbody", "---\nname: test\ndescription: test\n---\n"}) {
            assertThrows(IllegalArgumentException.class, () -> SkillRegistry.parse(invalid));
        }
        assertEquals("body", SkillRegistry.parse("---\nname: test\ndescription: test\n---\nbody").instructions());
    }
}
