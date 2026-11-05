package com.nexoxyz;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.text.Normalizer;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/esg")
public class EsgController {
  private static final ZoneId BUSINESS_ZONE = ZoneId.of("America/Sao_Paulo");
  private final OperationRepository operations;
  private final JdbcTemplate db;

  public EsgController(OperationRepository operations, JdbcTemplate db) {
    this.operations = operations;
    this.db = db;
  }

  public record Factor(long id, String fuelType, BigDecimal kgCo2PerLiter, String sourceName,
      String sourceUrl, String methodology, int referenceYear, boolean active) {}
  public record AppliedFactor(String fuelType, BigDecimal kgCo2PerLiter, int referenceYear) {}
  public record TripPoint(String tripId, String date, String plate, String fuel, double liters,
      Double emissionsKg, Double savingsLiters) {}
  public record EmissionCalculation(String tripId, String vehicleId, String plate, String date,
      String fuel, double liters, AppliedFactor factor, double emissionsKg) {}
  public record Dashboard(double emissionsKg, double consumedLiters, double distanceKm,
      double efficiencyKmL, int calculatedTrips, int tripsWithoutFactor,
      double avoidedCo2Kg, double additionalCo2Kg, int co2ComparedTrips,
      int tripsWithoutReference, int tripsWithoutAvoidedFactor,
      Map<String, Integer> comparisonMethods, List<TripPoint> tripSeries,
      List<EmissionCalculation> calculations, List<AvoidedCalculation> avoidedCalculations) {}
  public record ReferenceTrip(String tripId, String date, String plate) {}
  public record AvoidedCalculation(String tripId, String vehicleId, String plate, String date,
      String fuel, List<ReferenceTrip> referenceTrips, String referenceSource, int referenceTripCount,
      double referenceEfficiencyKmL, double distanceKm, double expectedLiters, double actualLiters,
      double fuelDifferenceLiters, AppliedFactor factor, Double avoidedCo2Kg, Double additionalCo2Kg) {}
  private record Observation(JsonNode trip, JsonNode vehicle, String id, String vehicleId, String plate,
      String fuel, String model, Integer axleCount, String origin, String destination, LocalDate date,
      double distanceKm, double liters) {}
  private record Reference(double efficiencyKmL, String source, List<Observation> observations) {}
  public record FactorInput(String fuelType, BigDecimal kgCo2PerLiter, String sourceName,
      String sourceUrl, String methodology, int referenceYear, boolean active) {}

  @GetMapping("/dashboard")
  public Dashboard dashboard(@RequestParam(required=false) String from, @RequestParam(required=false) String to,
      @RequestParam(required=false) String vehicleId, @RequestParam(required=false) String tripId,
      @RequestParam(required=false) String fuelType, @AuthenticationPrincipal Jwt user) {
    JsonNode data = authorizedData(user);
    LocalDate end = parse(to, LocalDate.now());
    LocalDate start = parse(from, end.minusMonths(11).withDayOfMonth(1));
    if (start.isAfter(end)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Período inválido.");

    Map<String, JsonNode> vehicles = new HashMap<>();
    data.path("vehicles").forEach(vehicle -> vehicles.put(vehicle.path("id").asText(), vehicle));
    Map<String, Factor> factors = factorMap();
    List<TripPoint> tripSeries = new ArrayList<>();
    List<EmissionCalculation> calculations = new ArrayList<>();
    List<AvoidedCalculation> avoidedCalculations = new ArrayList<>();
    Map<String, Integer> comparisonMethods = new LinkedHashMap<>();
    double liters = 0, kilometers = 0, emissions = 0;
    double avoidedCo2 = 0, additionalCo2 = 0;
    int calculatedTrips = 0, tripsWithoutFactor = 0;

    List<Observation> history = new ArrayList<>();
    Set<String> seenTripIds = new HashSet<>();
    for (JsonNode trip : data.path("trips")) {
      Observation observation = observation(trip, vehicles);
      if (observation != null && !trip.path("fuelType").asText("").isBlank()
          && seenTripIds.add(observation.id())) history.add(observation);
    }
    int tripsWithoutReference = 0, tripsWithoutAvoidedFactor = 0, co2ComparedTrips = 0;

    for (JsonNode trip : data.path("trips")) {
      if (!"Concluída".equals(trip.path("status").asText()) || !within(tripDate(trip), start, end)) continue;
      String id = trip.path("id").asText();
      String tripVehicleId = trip.path("vehicleId").asText();
      if (vehicleId != null && !vehicleId.isBlank() && !vehicleId.equals(tripVehicleId)) continue;
      if (tripId != null && !tripId.isBlank() && !tripId.equals(id)) continue;

      JsonNode vehicle = vehicles.get(tripVehicleId);
      if (vehicle == null) continue;
      String fuel = trip.path("fuelType").asText(vehicle.path("fuel").asText(""));
      if (fuel.isBlank()) fuel = vehicle.path("fuel").asText("");
      if (fuelType != null && !fuelType.isBlank() && !fuelType.equalsIgnoreCase(fuel)) continue;
      double tripLiters = number(trip, "consumedLiters");
      double tripKm = number(trip, "endKm") - number(trip, "startKm");
      if (tripLiters <= 0 || tripKm <= 0) continue;

      liters += tripLiters;
      kilometers += tripKm;
      calculatedTrips++;
      Factor factor = findFactor(factors, fuel);
      Double tripEmissions = null;
      if (factor == null) {
        tripsWithoutFactor++;
      } else {
        tripEmissions = tripLiters * factor.kgCo2PerLiter().doubleValue();
        emissions += tripEmissions;
        calculations.add(new EmissionCalculation(id, tripVehicleId, vehicle.path("plate").asText(),
            tripDate(trip).toString(), fuel, round(tripLiters), appliedFactor(factor), round(tripEmissions)));
      }

      Observation current = observation(trip, vehicles);
      Reference reference = current == null ? null : referenceFor(current, history);
      if (reference == null) {
        tripsWithoutReference++;
        if (factor == null) tripsWithoutAvoidedFactor++;
        tripSeries.add(new TripPoint(id, tripDate(trip).toString(), vehicle.path("plate").asText(), fuel,
            round(tripLiters), tripEmissions == null ? null : round(tripEmissions), null));
        continue;
      }

      double expectedLiters = current.distanceKm() / reference.efficiencyKmL();
      double differenceLiters = expectedLiters - current.liters();
      Double avoided = null, additional = null;
      if (factor == null) {
        tripsWithoutAvoidedFactor++;
      } else {
        double kg = Math.abs(differenceLiters) * factor.kgCo2PerLiter().doubleValue();
        avoided = round(differenceLiters > 0 ? kg : 0);
        additional = round(differenceLiters < 0 ? kg : 0);
        avoidedCo2 += avoided;
        additionalCo2 += additional;
        co2ComparedTrips++;
        comparisonMethods.merge(reference.source(), 1, Integer::sum);
      }
      List<ReferenceTrip> referenceTrips = reference.observations().stream()
          .map(sample -> new ReferenceTrip(sample.id(), sample.date().toString(), sample.plate())).toList();
      avoidedCalculations.add(new AvoidedCalculation(current.id(), current.vehicleId(), current.plate(),
          current.date().toString(), current.fuel(), referenceTrips, reference.source(),
          reference.observations().size(), round(reference.efficiencyKmL()), round(current.distanceKm()),
          round(expectedLiters), round(current.liters()), round(differenceLiters),
          factor == null ? null : appliedFactor(factor), avoided, additional));
      tripSeries.add(new TripPoint(id, current.date().toString(), current.plate(), current.fuel(),
          round(current.liters()), tripEmissions == null ? null : round(tripEmissions), round(Math.max(0, differenceLiters))));
    }

    tripSeries.sort(Comparator.comparing(TripPoint::date).thenComparing(TripPoint::tripId));

    double efficiency = liters == 0 ? 0 : kilometers / liters;
    return new Dashboard(round(emissions), round(liters), round(kilometers), round(efficiency), calculatedTrips,
        tripsWithoutFactor, round(avoidedCo2), round(additionalCo2), co2ComparedTrips, tripsWithoutReference,
        tripsWithoutAvoidedFactor, comparisonMethods, tripSeries, calculations, avoidedCalculations);
  }

  private static AppliedFactor appliedFactor(Factor factor) {
    return new AppliedFactor(factor.fuelType(), factor.kgCo2PerLiter(), factor.referenceYear());
  }

  private static Observation observation(JsonNode trip, Map<String, JsonNode> vehicles) {
    if (!"Concluída".equals(trip.path("status").asText())) return null;
    String id = trip.path("id").asText("");
    String vehicleId = trip.path("vehicleId").asText("");
    JsonNode vehicle = vehicles.get(vehicleId);
    if (id.isBlank() || vehicle == null) return null;
    double distance = number(trip, "endKm") - number(trip, "startKm");
    double liters = number(trip, "consumedLiters");
    String fuel = trip.path("fuelType").asText(vehicle.path("fuel").asText(""));
    if (fuel.isBlank()) fuel = vehicle.path("fuel").asText("");
    LocalDate date = tripDate(trip);
    if (distance <= 0 || liters <= 0 || fuel.isBlank() || date == null
        || !Double.isFinite(distance / liters) || distance / liters <= 0) return null;
    JsonNode axle = vehicle.path("axleCount");
    Integer axleCount = axle.isNumber() && axle.asInt() > 0 ? axle.asInt() : null;
    return new Observation(trip, vehicle, id, vehicleId, vehicle.path("plate").asText(""), fuel,
        vehicle.path("model").asText(""), axleCount, trip.path("origin").asText(""),
        trip.path("destination").asText(""), date, distance, liters);
  }

  private static Reference referenceFor(Observation current, List<Observation> history) {
    List<Observation> prior = history.stream()
        .filter(item -> !item.id().equals(current.id()) && item.date().isBefore(current.date())
            && normalize(item.fuel()).equals(normalize(current.fuel())) && comparableRoute(current, item))
        .sorted(Comparator.comparing(Observation::date).reversed()).toList();

    List<Observation> own = prior.stream().filter(item -> item.vehicleId().equals(current.vehicleId()))
        .limit(12).toList();
    if (own.size() >= 2) return reference(own, "HISTORICO_VEICULO");

    String model = normalize(current.model());
    List<Observation> fleet = prior.stream().filter(item -> !item.vehicleId().equals(current.vehicleId())
        && !model.isBlank() && normalize(item.model()).equals(model)
        && Objects.equals(item.axleCount(), current.axleCount())).limit(12).toList();
    long fleetVehicles = fleet.stream().map(Observation::vehicleId).distinct().count();
    if (fleet.size() >= 3 && fleetVehicles >= 2) return reference(fleet, "MEDIA_FROTA");

    double registered = current.vehicle().path("reference").asDouble(0);
    if (Double.isFinite(registered) && registered > 0)
      return new Reference(registered, "EFICIENCIA_CADASTRADA", List.of());
    return null;
  }

  private static Reference reference(List<Observation> samples, String source) {
    double distance = samples.stream().mapToDouble(Observation::distanceKm).sum();
    double liters = samples.stream().mapToDouble(Observation::liters).sum();
    double efficiency = distance / liters;
    return Double.isFinite(efficiency) && efficiency > 0 ? new Reference(efficiency, source, samples) : null;
  }

  private static boolean comparableRoute(Observation current, Observation candidate) {
    String origin = normalize(current.origin()), destination = normalize(current.destination());
    String otherOrigin = normalize(candidate.origin()), otherDestination = normalize(candidate.destination());
    if (!origin.isBlank() && !destination.isBlank() && origin.equals(otherOrigin) && destination.equals(otherDestination)) return true;
    boolean sharesEndpoint = (!origin.isBlank() && (origin.equals(otherOrigin) || origin.equals(otherDestination)))
        || (!destination.isBlank() && (destination.equals(otherOrigin) || destination.equals(otherDestination)));
    double ratio = candidate.distanceKm() / current.distanceKm();
    return sharesEndpoint && ratio >= 0.8 && ratio <= 1.2;
  }

  @GetMapping("/factors")
  public List<Factor> factors(@AuthenticationPrincipal Jwt user) {
    authorizedData(user);
    return factorList();
  }

  @PutMapping("/factors")
  public Factor updateFactor(@RequestBody FactorInput input, @AuthenticationPrincipal Jwt user) {
    authorizedData(user);
    if (!"Administrador".equals(user.getClaimAsString("scope"))) {
      throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Somente administradores podem alterar fatores.");
    }
    if (input.fuelType() == null || input.fuelType().isBlank() || input.fuelType().length() > 80
        || input.kgCo2PerLiter() == null || input.kgCo2PerLiter().signum() <= 0
        || input.referenceYear() < 1900 || input.referenceYear() > LocalDate.now().getYear() + 1
        || input.sourceName() == null || input.sourceName().isBlank()
        || input.sourceUrl() == null || input.sourceUrl().isBlank()
        || input.methodology() == null || input.methodology().isBlank()) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
          "Informe combustível, fator positivo, ano, fonte e metodologia.");
    }
    db.update("""
        INSERT INTO emission_factor(fuel_type,kg_co2_per_liter,source_name,source_url,methodology,reference_year,active)
        VALUES(?,?,?,?,?,?,?)
        ON DUPLICATE KEY UPDATE kg_co2_per_liter=VALUES(kg_co2_per_liter),source_name=VALUES(source_name),
          source_url=VALUES(source_url),methodology=VALUES(methodology),reference_year=VALUES(reference_year),active=VALUES(active)
        """, input.fuelType().trim(), input.kgCo2PerLiter(), input.sourceName().trim(), input.sourceUrl().trim(),
        input.methodology().trim(), input.referenceYear(), input.active());
    return factorList().stream().filter(factor -> factor.fuelType().equalsIgnoreCase(input.fuelType().trim()))
        .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "O fator foi desativado."));
  }

  private JsonNode authorizedData(Jwt user) {
    JsonNode data = operations.read().data();
    if (!StateController.viewAllowed(user.getClaimAsString("scope"), "esg", data)) {
      throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Acesso ao módulo ESG não permitido.");
    }
    return data;
  }

  private List<Factor> factorList() {
    return db.query("SELECT id,fuel_type,kg_co2_per_liter,source_name,source_url,methodology,reference_year,active "
        + "FROM emission_factor WHERE active=TRUE ORDER BY fuel_type",
        (rs, row) -> new Factor(rs.getLong(1), rs.getString(2), rs.getBigDecimal(3), rs.getString(4),
            rs.getString(5), rs.getString(6), rs.getInt(7), rs.getBoolean(8)));
  }

  private Map<String, Factor> factorMap() {
    Map<String, Factor> factors = new HashMap<>();
    for (Factor factor : factorList()) factors.put(normalize(factor.fuelType()), factor);
    return factors;
  }

  private static Factor findFactor(Map<String, Factor> factors, String fuel) {
    String normalized = normalize(fuel);
    if (normalized.isBlank()) return null;
    Factor exact = factors.get(normalized);
    if (exact != null) return exact;
    return factors.entrySet().stream()
        .filter(entry -> normalized.contains(entry.getKey()) || entry.getKey().contains(normalized))
        .max(Comparator.comparingInt(entry -> entry.getKey().length()))
        .map(Map.Entry::getValue).orElse(null);
  }

  private static String normalize(String value) {
    return value == null ? "" : value.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
  }

  private static LocalDate tripDate(JsonNode trip) {
    LocalDate arrival = parseTripDate(trip.path("arrival").asText());
    return arrival != null ? arrival : parseTripDate(trip.path("departure").asText());
  }

  private static LocalDate parseTripDate(String value) {
    if (value == null || value.isBlank()) return null;
    try { return LocalDate.parse(value); }
    catch (Exception ignored) {}
    try { return OffsetDateTime.parse(value).atZoneSameInstant(BUSINESS_ZONE).toLocalDate(); }
    catch (Exception ignored) {}
    try { return LocalDateTime.parse(value).toLocalDate(); }
    catch (Exception ignored) {}
    return null;
  }

  private static LocalDate parse(String value, LocalDate fallback) {
    try {
      return value == null || value.isBlank() ? fallback : LocalDate.parse(value.substring(0, 10));
    } catch (Exception ignored) {
      return fallback;
    }
  }

  private static boolean within(LocalDate date, LocalDate from, LocalDate to) {
    return date != null && !date.isBefore(from) && !date.isAfter(to);
  }

  private static double number(JsonNode node, String field) {
    return node.path(field).asDouble(0);
  }

  private static double round(double value) {
    return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).doubleValue();
  }
}
