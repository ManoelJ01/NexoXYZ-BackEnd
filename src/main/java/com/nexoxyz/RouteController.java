package com.nexoxyz;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/routes")
public class RouteController {
    private final RouteService routes;
    private final OperationRepository operations;
    private final MunicipalityLookupService municipalities;
    public RouteController(RouteService routes, OperationRepository operations, MunicipalityLookupService municipalities) {
        this.routes = routes;
        this.operations = operations;
        this.municipalities = municipalities;
    }

    @GetMapping
    public List<RouteService.RouteView> list(@AuthenticationPrincipal Jwt user) {
        requireReadable(user, false);
        return routes.list(user.getSubject());
    }

    @GetMapping("/summary")
    public RouteService.RouteSummary summary(@AuthenticationPrincipal Jwt user) {
        requireReadable(user, true);
        return routes.summary(user.getSubject());
    }

    @GetMapping("/reverse-geocode")
    public MunicipalityLookupService.City reverseGeocode(@RequestParam double lat, @RequestParam double lon,
            @AuthenticationPrincipal Jwt user) {
        requireReadable(user, false);
        return municipalities.lookup(lat, lon);
    }

    @GetMapping("/{id}")
    public RouteService.RouteView get(@PathVariable String id, @AuthenticationPrincipal Jwt user) {
        requireReadable(user, false);
        return routes.getRoute(id);
    }

    @PostMapping("/trips/{tripId}/estimate")
    public RouteService.RouteView estimateForTrip(@PathVariable String tripId, @AuthenticationPrincipal Jwt user) {
        JsonNode state = operations.read().data();
        if (!StateController.writeAllowed(user.getClaimAsString("scope"), "trips", state)) throw forbidden();
        return routes.calculateForTrip(user.getSubject(), tripId);
    }

    @PostMapping("/{id}/refresh")
    public RouteService.RouteView refresh(@PathVariable String id, @AuthenticationPrincipal Jwt user) {
        JsonNode state = operations.read().data();
        if (!StateController.writeAllowed(user.getClaimAsString("scope"), "trips", state)) throw forbidden();
        RouteService.RouteView current = routes.getRoute(id);
        return routes.calculateForTrip(user.getSubject(), current.linkedTripId());
    }

    private void requireReadable(Jwt user, boolean dashboardAllowed) {
        String role = user.getClaimAsString("scope");
        JsonNode state = operations.read().data();
        boolean allowed = StateController.viewAllowed(role, "trips", state)
                || StateController.viewAllowed(role, "finance", state)
                || StateController.viewAllowed(role, "territory", state)
                || dashboardAllowed && StateController.viewAllowed(role, "dashboard", state);
        if (!allowed) throw forbidden();
    }
    private static ResponseStatusException forbidden() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "Perfil sem permissão para acessar dados das rotas.");
    }
}
