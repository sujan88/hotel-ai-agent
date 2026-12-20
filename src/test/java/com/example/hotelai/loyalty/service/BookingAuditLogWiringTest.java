package com.example.hotelai.loyalty.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

/** The class has two constructors; Spring must pick the public one, with and without a metrics registry. */
class BookingAuditLogWiringTest {
    private static JdbcTemplate jdbc() {
        return new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", ""));
    }
    @Test void springCreatesTheBeanAndCountsOutcomesWhenARegistryExists() {
        var registry = new SimpleMeterRegistry();
        try (var ctx = new AnnotationConfigApplicationContext()) {
            ctx.registerBean(JdbcTemplate.class, () -> jdbc());
            ctx.registerBean(io.micrometer.core.instrument.MeterRegistry.class, () -> registry);
            ctx.register(BookingAuditLog.class);
            ctx.refresh();
            ctx.getBean(BookingAuditLog.class).record("CONFIRM", "d1", "scope", 200, "SUCCEEDED", 5);
            assertEquals(1.0, registry.counter("booking.outcomes", "action", "CONFIRM", "state", "SUCCEEDED").count());
        }
    }
    @Test void springCreatesTheBeanWithoutAMetricsRegistry() {
        try (var ctx = new AnnotationConfigApplicationContext()) {
            ctx.registerBean(JdbcTemplate.class, () -> jdbc());
            ctx.register(BookingAuditLog.class);
            ctx.refresh();
            assertNotNull(ctx.getBean(BookingAuditLog.class));
        }
    }
}
