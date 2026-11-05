package com.nexoxyz;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Resolves a point to the municipal polygon containing it. */
@Service
public class MunicipalityLookupService {
    public record City(String city, String state) {}
    private record CachedCity(City city, Instant expiresAt) {}

    private static final Duration SUCCESS_TTL = Duration.ofDays(30);
    private static final Duration MISS_TTL = Duration.ofMinutes(5);
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper json;
    private final String queryUrl;
    private final String municipalSeatsUrl;
    private final ConcurrentHashMap<String, CachedCity> cache = new ConcurrentHashMap<>();

    public MunicipalityLookupService(ObjectMapper json,
            @Value("${nexo.routes.municipality-query-url:https://geoportal.sgb.gov.br/server/rest/services/cartografia/divisao_politica/MapServer/0/query}") String queryUrl,
            @Value("${nexo.routes.municipal-seats-query-url:https://geo.infrasa.gov.br/server/rest/services/Hosted/Sedes_Municipais/FeatureServer/17/query}") String municipalSeatsUrl) {
        this.json = json;
        this.queryUrl = queryUrl;
        this.municipalSeatsUrl = municipalSeatsUrl;
    }

    public City lookup(double latitude, double longitude) {
        if (!Double.isFinite(latitude) || !Double.isFinite(longitude)
                || latitude < -90 || latitude > 90 || longitude < -180 || longitude > 180)
            return new City(null, null);
        String key = String.format(Locale.ROOT, "%.4f,%.4f", latitude, longitude);
        CachedCity cached = cache.get(key);
        if (cached != null && cached.expiresAt().isAfter(Instant.now())) return cached.city();
        City result;
        try { result = polygonCity(latitude, longitude); }
        catch (InterruptedException ex) { Thread.currentThread().interrupt(); return new City(null, null); }
        catch (IOException | RuntimeException ex) { result = null; }
        if (result == null) try { result = nearestMunicipalSeat(latitude, longitude); }
        catch (InterruptedException ex) { Thread.currentThread().interrupt(); return new City(null, null); }
        catch (IOException | RuntimeException ex) { result = null; }
        if (result == null) result = new City(null, null);
        cache.put(key, new CachedCity(result, Instant.now().plus(result.city() == null ? MISS_TTL : SUCCESS_TTL)));
        return result;
    }

    private City polygonCity(double latitude, double longitude) throws IOException, InterruptedException {
        String geometry = "{\"x\":" + longitude + ",\"y\":" + latitude + "}";
        String query = "?where=1%3D1&geometry=" + URLEncoder.encode(geometry, StandardCharsets.UTF_8)
                + "&geometryType=esriGeometryPoint&inSR=4326&spatialRel=esriSpatialRelIntersects"
                + "&outFields=nome%2Cuf&returnGeometry=false&f=json";
        JsonNode features = get(queryUrl + query).path("features");
        City result = null;
        if (features.isArray()) for (JsonNode feature : features) {
            JsonNode attributes = feature.path("attributes");
            String city = text(attributes, "nome", "NOME");
            String state = text(attributes, "uf", "UF");
            if (city == null || state == null || !state.matches("(?i)[a-z]{2}")) continue;
            City candidate = new City(city, state.toUpperCase(Locale.ROOT));
            if (result != null && !result.equals(candidate)) return null;
            result = candidate;
        }
        return result;
    }

    private City nearestMunicipalSeat(double latitude, double longitude) throws IOException, InterruptedException {
        String geometry = "{\"x\":" + longitude + ",\"y\":" + latitude + "}";
        String query = "?geometry=" + URLEncoder.encode(geometry, StandardCharsets.UTF_8)
                + "&geometryType=esriGeometryPoint&inSR=4326&spatialRel=esriSpatialRelIntersects"
                + "&distance=25000&units=esriSRUnit_Meter&outFields=sede_municipal%2Cuf&returnGeometry=true&outSR=4326&f=json";
        JsonNode features = get(municipalSeatsUrl + query).path("features");
        City nearest = null;
        double minDistance = 25_000;
        if (features.isArray()) for (JsonNode feature : features) {
            JsonNode point = feature.path("geometry");
            if (!point.has("x") || !point.has("y")) continue;
            double distance = distanceMeters(latitude, longitude, point.path("y").asDouble(), point.path("x").asDouble());
            JsonNode attributes = feature.path("attributes");
            String city = text(attributes, "sede_municipal", "SEDE_MUNICIPAL");
            String state = text(attributes, "uf", "UF");
            if (distance < minDistance && city != null && state != null && state.matches("(?i)[a-z]{2}")) {
                minDistance = distance;
                nearest = new City(city, state.toUpperCase(Locale.ROOT));
            }
        }
        return nearest;
    }

    private JsonNode get(String url) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(8))
                .header("Accept", "application/json").header("User-Agent", "NEXO XYZ LogicFlow/1.0").GET().build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) throw new IOException("HTTP " + response.statusCode());
        return json.readTree(response.body());
    }

    private static double distanceMeters(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1), dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 6_371_000 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    private static String text(JsonNode object, String... fields) {
        for (String field : fields) {
            String value = object.path(field).asText("").trim();
            if (!value.isEmpty()) return value;
        }
        return null;
    }
}
