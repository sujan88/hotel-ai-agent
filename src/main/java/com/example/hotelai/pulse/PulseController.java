package com.example.hotelai.pulse;

import com.example.hotelai.pulse.LoyaltyAdvancedModels.*;
import com.example.hotelai.pulse.LoyaltyPulseModels.*;
import com.example.hotelai.pulse.PulseModels.*;
import com.example.hotelai.playerdata.config.PlayerDataDbEnvSelector;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * REST API for the Property Pulse Dashboard.
 *
 * Endpoints:
 *   GET /api/pulse/properties                  — list all properties for the selector
 *   GET /api/pulse/{propertyCode}              — full pulse snapshot for a property
 *   GET /api/pulse/{propertyCode}/loyalty      — loyalty-specific analytics (tier, segment, offers, forecast)
 *
 * The dashboard page calls these on load — no user typing required.
 */
@RestController
@RequestMapping("/api/pulse")
public class PulseController {

    private final PulseService pulseService;
    private final LoyaltyPulseService loyaltyPulseService;
    private final LoyaltyAdvancedService loyaltyAdvancedService;
    private final PlayerDataDbEnvSelector dbEnvSelector;

    public PulseController(PulseService pulseService,
                           LoyaltyPulseService loyaltyPulseService,
                           LoyaltyAdvancedService loyaltyAdvancedService,
                           PlayerDataDbEnvSelector dbEnvSelector) {
        this.pulseService = pulseService;
        this.loyaltyPulseService = loyaltyPulseService;
        this.loyaltyAdvancedService = loyaltyAdvancedService;
        this.dbEnvSelector = dbEnvSelector;
    }

    @GetMapping("/properties")
    public List<PropertySummary> listProperties(
            @RequestParam(defaultValue = "LOCAL") String dbEnv) {
        dbEnvSelector.set(dbEnv);
        try {
            return pulseService.listProperties();
        } finally {
            dbEnvSelector.clear();
        }
    }

    @GetMapping("/{propertyCode}")
    public ResponseEntity<PulseData> getPulse(
            @PathVariable String propertyCode,
            @RequestParam(defaultValue = "LOCAL") String dbEnv) {
        dbEnvSelector.set(dbEnv);
        try {
            PulseData pulse = pulseService.buildPulse(propertyCode.toUpperCase());
            return ResponseEntity.ok(pulse);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        } finally {
            dbEnvSelector.clear();
        }
    }

    @GetMapping("/{propertyCode}/loyalty")
    public ResponseEntity<LoyaltyPulseData> getLoyaltyPulse(
            @PathVariable String propertyCode,
            @RequestParam(defaultValue = "LOCAL") String dbEnv) {
        dbEnvSelector.set(dbEnv);
        try {
            LoyaltyPulseData data = loyaltyPulseService.buildLoyaltyPulse(propertyCode.toUpperCase());
            return ResponseEntity.ok(data);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        } finally {
            dbEnvSelector.clear();
        }
    }

    @GetMapping("/{propertyCode}/loyalty-advanced")
    public ResponseEntity<LoyaltyAdvancedData> getLoyaltyAdvanced(
            @PathVariable String propertyCode,
            @RequestParam(defaultValue = "LOCAL") String dbEnv) {
        dbEnvSelector.set(dbEnv);
        try {
            LoyaltyAdvancedData data = loyaltyAdvancedService.build(propertyCode.toUpperCase());
            return ResponseEntity.ok(data);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        } finally {
            dbEnvSelector.clear();
        }
    }
}
