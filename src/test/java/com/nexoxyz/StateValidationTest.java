package com.nexoxyz;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import static org.junit.jupiter.api.Assertions.*;

class StateValidationTest {
    private final ObjectMapper json = new ObjectMapper();

    private ObjectNode emptyState() {
        ObjectNode state = json.createObjectNode();
        state.put("version", 1);
        state.set("vehicles", json.createArrayNode());
        state.set("drivers", json.createArrayNode());
        state.set("trips", json.createArrayNode());
        state.set("fuels", json.createArrayNode());
        state.set("maintenances", json.createArrayNode());
        state.set("history", json.createArrayNode());
        state.set("resolved", json.createObjectNode());
        ObjectNode settings = json.createObjectNode();
        settings.put("stopHours", 2);
        settings.put("consumptionTolerance", 15);
        settings.put("nearKm", 2000);
        state.set("settings", settings);
        return state;
    }

    @Test void emptyStateMatchesContract() {
        var state = emptyState();
        assertDoesNotThrow(() -> StateController.validate(state));
        assertEquals(0, state.path("vehicles").size());
        assertEquals(0, state.path("trips").size());
    }

    @Test void rejectsBrokenReferences() {
        var state = emptyState();
        ObjectNode trip = json.createObjectNode();
        trip.put("id", "trip-1");
        trip.put("vehicleId", "missing");
        trip.put("driverId", "missing");
        state.withArray("trips").add(trip);
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
            () -> StateController.validate(state));
    }

    @Test void rejectsRoleEscalation() {
        var previous = emptyState();
        var changed = previous.deepCopy();
        ((ObjectNode) changed.path("settings")).put("nearKm", 1000);
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
            () -> StateController.validatePermissions("Financeiro", previous, changed));
    }
}
