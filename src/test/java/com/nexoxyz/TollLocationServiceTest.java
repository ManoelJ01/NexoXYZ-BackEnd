package com.nexoxyz;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TollLocationServiceTest {
    @Test void normalizesSourceStatusAndHidesInactiveOrUnlocatedRecords() {
        assertEquals("ATIVO", TollLocationService.normalizeSituation("Ativo"));
        assertEquals("ATIVO", TollLocationService.normalizeSituation("ativa"));
        assertEquals("INATIVO", TollLocationService.normalizeSituation("Inativo"));
        assertEquals("DESCONHECIDO", TollLocationService.normalizeSituation("Em implantação"));
        assertTrue(TollLocationService.displayable("ATIVO", -8.05, -34.9));
        assertFalse(TollLocationService.displayable("INATIVO", -8.05, -34.9));
        assertFalse(TollLocationService.displayable("DESCONHECIDO", -8.05, -34.9));
        assertFalse(TollLocationService.displayable("ATIVO", Double.NaN, Double.NaN));
        assertFalse(TollLocationService.displayable("ATIVO", 40, -8));
        assertEquals("CONFIRMADA", TollLocationService.geolocationStatus(-8.05, -34.9, 5));
        assertEquals("PENDENTE", TollLocationService.geolocationStatus(-8.05, -34.9, 2));
        assertEquals("PENDENTE", TollLocationService.geolocationStatus(null, null, 6));
    }

    @Test void computesPointToRouteSegmentDistanceInMeters() {
        double[] a = {-34.9, -8.05}, b = {-34.8, -8.05};
        assertEquals(0, TollLocationService.pointSegmentMeters(new double[]{-34.85, -8.05}, a, b), 0.5);
        assertTrue(TollLocationService.pointSegmentMeters(new double[]{-34.85, -8.051}, a, b) > 100);
        assertTrue(TollLocationService.pointSegmentMeters(new double[]{-34.7, -8.05}, a, b) > 10_000,
                "Projeção além do fim deve medir até o endpoint.");
    }

    @Test void deduplicatesNearbyRecordsOnlyOnCompatibleRoads() {
        var catalog = new TollLocationService.Toll("a", "Praça A", "BR-101", "100", "PE", "Cidade", "FEDERAL",
                "Concessionária", -8.0, -34.9, null, null, "SEMPARAR_CATALOG_0.2.1",
                "https://dados.antt.gov.br/dataset/praca-de-pedagio", 0);
        var duplicate = new TollLocationService.Toll("b", "Praça A", "BR-101", null, "PE", null, null, null,
                -8.0005, -34.9, null, null, "OUTRA_FONTE", "https://example.org/source", 0);
        var otherRoad = new TollLocationService.Toll("c", "Praça C", "BR-232", null, "PE", null, null, null,
                -8.0005, -34.9, null, null, "OUTRA_FONTE", "https://example.org/source", 0);
        assertTrue(TollLocationService.sameStation(catalog, duplicate));
        assertFalse(TollLocationService.sameStation(catalog, otherRoad));
    }

    @Test void parsesQuotedCsvFieldsAndEmbeddedCommas() {
        assertEquals(java.util.List.of("F1", "Praça, setor Norte", "nota com \"aspas\""),
                TollLocationService.parseCsvLine("F1,\"Praça, setor Norte\",\"nota com \"\"aspas\"\"\""));
    }

    @Test void countsOnlyReliableDecimalPlacesForCoordinatePrecision() {
        assertEquals(2, TollLocationService.coordinatePrecision("-22.93"));
        assertEquals(4, TollLocationService.coordinatePrecision("-8.123400"));
        assertEquals(0, TollLocationService.coordinatePrecision("-8"));
    }
}
