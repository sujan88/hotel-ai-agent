package com.example.hotelai.tools;

import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.RegexPatternTypeFilter;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Every class in the app with a {@code @Tool} method must label each one with {@code @ToolRisk}.
 * This covers the chats, the Insights SQL tool and the MCP server, so a new tool cannot skip the check.
 */
class EveryToolHasARiskLabelTest {
    @Test void everyToolMethodInTheApplicationHasARiskLabel() throws Exception {
        var scanner = new ClassPathScanningCandidateComponentProvider(false) {
            @Override protected boolean isCandidateComponent(org.springframework.beans.factory.annotation.AnnotatedBeanDefinition d) { return true; }
            @Override protected boolean isCandidateComponent(org.springframework.core.type.classreading.MetadataReader r) { return true; }
        };
        scanner.addIncludeFilter(new RegexPatternTypeFilter(Pattern.compile(".*")));
        List<String> toolClasses = new ArrayList<>();
        for (var bean : scanner.findCandidateComponents("com.example.hotelai")) {
            Class<?> type = ClassUtils.forName(bean.getBeanClassName(), getClass().getClassLoader());
            // test fixtures leave tools unlabelled on purpose
            if (type.getProtectionDomain().getCodeSource().getLocation().getPath().contains("test-classes")) continue;
            boolean hasTool = false;
            for (var m : ReflectionUtils.getUniqueDeclaredMethods(type)) if (m.isAnnotationPresent(Tool.class)) hasTool = true;
            if (!hasTool) continue;
            toolClasses.add(type.getSimpleName());
            // riskByToolName throws, naming the tool, when any @Tool method has no @ToolRisk
            assertDoesNotThrow(() -> ToolGuard.riskByToolName(type), type.getName());
        }
        assertTrue(toolClasses.containsAll(List.of("LoyaltyConciergeTools", "PlayerPreferenceTools", "SqlQueryTool", "McpLoyaltyTools")),
                "scan did not find the expected tool classes: " + toolClasses);
    }
}
