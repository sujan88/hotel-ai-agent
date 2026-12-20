package com.example.hotelai.tools;

import com.example.hotelai.cards.ToolCards;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Turns tool objects (classes with {@code @Tool} methods) into tool callbacks that are risk-checked,
 * audited and timed. Use it in place of {@code ChatClient.Builder.defaultTools(...)}.
 *
 * Fails at startup when a {@code @Tool} method has no {@code @ToolRisk}. Which levels may run is set by
 * app.tools.allowed-risk (default READ,WRITE: nothing that moves money can run until it is enabled).
 */
@Component
public class ToolGuard {

    private final ToolAuditLog audit;
    private final ObjectProvider<MeterRegistry> registry;
    private final Set<ToolRiskLevel> allowed;

    private final ToolCards cards;

    @Autowired
    public ToolGuard(ToolAuditLog audit, ObjectProvider<MeterRegistry> registry,
                     @Value("${app.tools.allowed-risk:READ,WRITE}") String allowedRisk, ToolCards cards) {
        this.audit = audit;
        this.registry = registry;
        this.allowed = parse(allowedRisk);
        this.cards = cards;
    }

    /** Without HTML cards. Used by tests. */
    public ToolGuard(ToolAuditLog audit, ObjectProvider<MeterRegistry> registry, String allowedRisk) {
        this(audit, registry, allowedRisk, ToolCards.none());
    }

    public List<ToolCallback> wrap(Object... toolObjects) {
        List<ToolCallback> wrapped = new ArrayList<>();
        for (Object toolObject : toolObjects) {
            Map<String, ToolRiskLevel> risks = riskByToolName(ClassUtils.getUserClass(toolObject));
            for (ToolCallback callback : ToolCallbacks.from(toolObject)) {
                String name = callback.getToolDefinition().name();
                ToolRiskLevel risk = risks.get(name);
                if (risk == null) {
                    throw new IllegalStateException("Tool '" + name + "' has no @ToolRisk");
                }
                wrapped.add(new AuditedToolCallback(callback, risk, allowed, audit, registry::getIfAvailable, cards));
            }
        }
        return wrapped;
    }

    /** Tool name to risk level for every {@code @Tool} method of a class. Fails if one has no {@code @ToolRisk}. */
    public static Map<String, ToolRiskLevel> riskByToolName(Class<?> type) {
        Map<String, ToolRiskLevel> risks = new HashMap<>();
        for (Method method : ReflectionUtils.getUniqueDeclaredMethods(type)) {
            Tool tool = method.getAnnotation(Tool.class);
            if (tool == null) {
                continue;
            }
            String name = tool.name().isBlank() ? method.getName() : tool.name();
            ToolRisk risk = method.getAnnotation(ToolRisk.class);
            if (risk == null) {
                throw new IllegalStateException("Tool '" + name + "' (" + type.getSimpleName() + "."
                        + method.getName() + ") has no @ToolRisk");
            }
            risks.put(name, risk.value());
        }
        return risks;
    }

    static Set<ToolRiskLevel> parse(String csv) {
        Set<ToolRiskLevel> levels = EnumSet.noneOf(ToolRiskLevel.class);
        if (csv != null) {
            for (String part : csv.split(",")) {
                if (!part.isBlank()) {
                    levels.add(ToolRiskLevel.valueOf(part.trim().toUpperCase()));
                }
            }
        }
        return levels;
    }
}
