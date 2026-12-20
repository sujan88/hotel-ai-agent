package com.example.hotelai.limits;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.ai.model.tool.ToolCallingManager;

/**
 * Wraps Spring AI's own ToolCallingManager so its normal setup (tool resolver, observations) is kept
 * and only the per-message cap on tool rounds is added.
 */
@Configuration
public class LimitsConfig {

    @Bean
    static BeanPostProcessor toolRoundLimitPostProcessor(ObjectProvider<LimitsSettings> limits,
                                                         ObjectProvider<MeterRegistry> registry) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof ToolCallingManager manager && !(bean instanceof LimitedToolCallingManager)) {
                    return new LimitedToolCallingManager(manager, limits::getIfAvailable, registry::getIfAvailable);
                }
                return bean;
            }
        };
    }
}
