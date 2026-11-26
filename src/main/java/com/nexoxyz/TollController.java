package com.nexoxyz;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/tolls")
public class TollController {
    private final TollLocationService tolls;
    private final SupplementalTollCatalogImporter supplemental;
    private final OperationRepository operations;
    public TollController(TollLocationService tolls, SupplementalTollCatalogImporter supplemental, OperationRepository operations) {
        this.tolls=tolls; this.supplemental=supplemental; this.operations=operations;
    }

    @GetMapping("/routes/{routeId}")
    public List<TollLocationService.Toll> onRoute(@PathVariable String routeId,
            @RequestParam(defaultValue="75") double toleranceMeters, @AuthenticationPrincipal Jwt user) {
        String role=user.getClaimAsString("scope"); JsonNode state=operations.read().data();
        if (!(StateController.viewAllowed(role,"trips",state)||StateController.viewAllowed(role,"territory",state))) throw forbidden();
        return tolls.forRoute(routeId,user.getSubject(),toleranceMeters);
    }

    @PostMapping("/import/catalog")
    public List<TollLocationService.ImportSummary> importCatalog(@AuthenticationPrincipal Jwt user) {
        if (!"Administrador".equals(user.getClaimAsString("scope"))) throw forbidden();
        TollLocationService.ImportSummary base = tolls.importBundledCatalog();
        java.util.ArrayList<TollLocationService.ImportSummary> summaries = new java.util.ArrayList<>();
        summaries.add(base);
        summaries.addAll(supplemental.importCatalog());
        return List.copyOf(summaries);
    }
    private static ResponseStatusException forbidden(){return new ResponseStatusException(HttpStatus.FORBIDDEN,"Perfil sem permissão para importar pedágios.");}
}
