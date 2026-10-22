package com.nexoxyz;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.node.ObjectNode;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:nexo;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.datasource.driver-class-name=org.h2.Driver",
    "spring.datasource.username=sa", "spring.datasource.password=",
    "nexo.jwt.secret=abcdefghijklmnopqrstuvwxyz123456",
    "nexo.bootstrap.email=admin@example.test", "nexo.bootstrap.password=strong-test-password"
})
class RelationalRepositoryTest {
    @Autowired OperationRepository repository;

    @Test void startsEmptyAndPersistsChanges() {
        var state = repository.read();
        assertEquals(0, state.data().path("vehicles").size());
        assertEquals(0, state.data().path("drivers").size());
        assertEquals(0, state.data().path("trips").size());
        assertEquals(0, state.data().path("fuels").size());
        assertDoesNotThrow(() -> StateController.validate(state.data()));
        ObjectNode changed = (ObjectNode) state.data().deepCopy();
        ((ObjectNode) changed.path("settings")).put("nearKm", 1500);
        var saved = repository.save(state.revision(), changed);
        assertEquals(state.revision() + 1, saved.revision());
        assertEquals(1500, repository.read().data().path("settings").path("nearKm").asInt());
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
            () -> repository.save(state.revision(), changed));
    }
}
