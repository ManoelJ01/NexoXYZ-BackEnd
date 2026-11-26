package com.nexoxyz;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SupplementalTollCatalogImporter {
    private static final String PATH = "data/pracas-estaduais-complementares.csv";
    private final JdbcTemplate db;

    public SupplementalTollCatalogImporter(JdbcTemplate db) { this.db = db; }

    @Transactional
    public List<TollLocationService.ImportSummary> importCatalog() {
        Map<String, Counters> counters = new HashMap<>();
        Map<String, Set<String>> seenBySource = new HashMap<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new ClassPathResource(PATH).getInputStream(), StandardCharsets.UTF_8))) {
            String headerLine = reader.readLine();
            if (headerLine == null) throw new IllegalStateException("Catálogo estadual complementar vazio");
            List<String> header = List.of(headerLine.split(",", -1));
            for (String key : List.of("external_id", "name", "road", "km", "uf", "municipality", "sphere",
                    "concessionaire", "latitude", "longitude", "direction", "situation", "geolocation_status",
                    "source", "source_url", "updated_at")) {
                if (!header.contains(key)) throw new IllegalStateException("Catálogo estadual sem coluna: " + key);
            }
            String line; int lineNumber = 1;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                if (line.isBlank()) continue;
                try {
                    String[] values = line.split(",", -1);
                    String id = field(header, values, "external_id");
                    String source = field(header, values, "source");
                    String name = field(header, values, "name");
                    String road = field(header, values, "road");
                    String uf = field(header, values, "uf");
                    String sourceUrl = field(header, values, "source_url");
                    Double lat = Double.valueOf(field(header, values, "latitude"));
                    Double lng = Double.valueOf(field(header, values, "longitude"));
                    String status = field(header, values, "situation");
                    String geolocation = field(header, values, "geolocation_status");
                    if (id.isBlank() || source.isBlank() || name.isBlank() || uf.length() != 2
                            || !sourceUrl.startsWith("https://") || !insideBrazil(lat, lng))
                        throw new IllegalArgumentException("identificador, fonte, URL ou coordenada inválida");
                    if (!List.of("ATIVO", "INATIVO", "DESCONHECIDO").contains(status))
                        throw new IllegalArgumentException("situação inválida: " + status);
                    if (!List.of("CONFIRMADA", "PENDENTE").contains(geolocation))
                        throw new IllegalArgumentException("status de geolocalização inválido: " + geolocation);

                    Counters count = counters.computeIfAbsent(source, ignored -> new Counters());
                    Set<String> seen = seenBySource.computeIfAbsent(source, ignored -> new HashSet<>());
                    count.read++;
                    seen.add(id);
                    boolean exists = !db.query("SELECT id FROM toll_location WHERE source=? AND external_source_id=?",
                            (rs, n) -> rs.getString(1), source, id).isEmpty();
                    Timestamp now = Timestamp.from(Instant.now());
                    LocalDate sourceDate = LocalDate.parse(field(header, values, "updated_at"));
                    String sql = "INSERT INTO toll_location(id,name,road,km,uf,municipality,sphere,concessionaire,latitude,longitude,geolocation_status,direction,situation,inactivation_date,source,source_url,external_source_id,collected_at,updated_at) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,NULL,?,?,?,?,?) ON DUPLICATE KEY UPDATE name=VALUES(name),road=VALUES(road),km=VALUES(km),uf=VALUES(uf),municipality=VALUES(municipality),sphere=VALUES(sphere),concessionaire=VALUES(concessionaire),latitude=VALUES(latitude),longitude=VALUES(longitude),geolocation_status=VALUES(geolocation_status),direction=VALUES(direction),situation=VALUES(situation),inactivation_date=NULL,source_url=VALUES(source_url),updated_at=VALUES(updated_at)";
                    db.update(sql, UUID.randomUUID().toString(), name, blankNull(road), blankNull(field(header, values, "km")),
                            uf, blankNull(field(header, values, "municipality")), field(header, values, "sphere"),
                            blankNull(field(header, values, "concessionaire")), lat, lng, geolocation,
                            blankNull(field(header, values, "direction")), status, source, sourceUrl, id, now,
                            Timestamp.valueOf(sourceDate.atStartOfDay()));
                    if (exists) count.updated++; else count.inserted++;
                    if ("PENDENTE".equals(geolocation)) count.pending++;
                } catch (Exception ex) {
                    String source = line.split(",", -1).length > 13 ? line.split(",", -1)[13] : "unknown";
                    Counters count = counters.computeIfAbsent(source, ignored -> new Counters());
                    count.read++;
                    count.ignored++;
                    count.issues.add("linha " + lineNumber + ": " + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()));
                }
            }
        } catch (Exception ex) {
            throw new IllegalStateException("Falha ao ler catálogo estadual complementar: " + ex.getMessage(), ex);
        }
        if (counters.isEmpty()) throw new IllegalStateException("Catálogo estadual complementar sem registros");
        for (var entry : seenBySource.entrySet()) {
            Set<String> seen = entry.getValue();
            List<Object> args = new ArrayList<>(); args.add(Timestamp.from(Instant.now())); args.add(entry.getKey()); args.addAll(seen);
            db.update("UPDATE toll_location SET situation='DESCONHECIDO',updated_at=? WHERE source=? AND external_source_id NOT IN ("+
                    String.join(",", java.util.Collections.nCopies(seen.size(), "?"))+")", args.toArray());
        }
        List<TollLocationService.ImportSummary> summaries = new ArrayList<>();
        for (var entry : counters.entrySet()) {
            Counters c = entry.getValue();
            summaries.add(new TollLocationService.ImportSummary(entry.getKey(), c.read, c.inserted, c.updated,
                    c.ignored, c.pending, List.copyOf(c.issues)));
            System.out.printf("[toll-import][%s] lidos=%d inseridos=%d atualizados=%d ignorados=%d geolocalizacao_pendente=%d%n",
                    entry.getKey(), c.read, c.inserted, c.updated, c.ignored, c.pending);
            c.issues.forEach(issue -> System.err.println("[toll-import]["+entry.getKey()+"] "+issue));
        }
        return List.copyOf(summaries);
    }

    private static String field(List<String> header, String[] row, String key) {
        int index = header.indexOf(key);
        return index >= 0 && index < row.length ? row[index].trim() : "";
    }
    private static boolean insideBrazil(double lat, double lng) {
        return Double.isFinite(lat) && Double.isFinite(lng) && lat >= -34.5 && lat <= 5.3 && lng >= -74 && lng <= -28;
    }
    private static String blankNull(String value) { return value == null || value.isBlank() ? null : value; }
    private static final class Counters {
        int read, inserted, updated, ignored, pending;
        final List<String> issues = new ArrayList<>();
    }
}
