package com.nexoxyz;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class TollLocationService {
    public record Toll(String id, String name, String road, String km, String uf, String municipality,
            String sphere, String concessionaire, double latitude, double longitude, String direction,
            BigDecimal tariffCategory1, String source, String sourceUrl, double distanceFromOriginMeters) {}
    public record ImportSummary(String source, int read, int inserted, int updated, int ignored,
            int pendingCoordinates, List<String> issues) {}
    private record RouteData(String owner, String json, String id) {}
    private record CatalogRecord(String id, String name, String road, String uf, String municipality, String km,
            String direction, String concessionaire, String sphere, String situation, Double latitude,
            Double longitude, int coordinatePrecision, String sourceUrl, LocalDate updatedAt) {}

    private static final String CATALOG_SOURCE = "SEMPARAR_CATALOG_0.2.1";
    private static final String CATALOG_PATH = "data/pracas-de-pedagio.csv";
    private final JdbcTemplate db;
    private final ObjectMapper json;

    public TollLocationService(JdbcTemplate db, ObjectMapper json) { this.db = db; this.json = json; }

    @Transactional
    public ImportSummary importBundledCatalog() {
        int read = 0, inserted = 0, updated = 0, ignored = 0, pendingCoordinates = 0;
        List<String> issues = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new ClassPathResource(CATALOG_PATH).getInputStream(), StandardCharsets.UTF_8))) {
            String headerLine = reader.readLine();
            if (headerLine == null) throw new IllegalStateException("Catálogo local vazio");
            List<String> header = parseCsvLine(headerLine.replaceFirst("^\\uFEFF", ""));
            for (String required : List.of("id_praca", "praca", "rodovia", "uf", "municipio", "km",
                    "sentidos_cobrados", "concessao", "esfera", "situacao", "latitude", "longitude", "fonte", "atualizado_em")) {
                if (header.stream().noneMatch(h -> h.trim().equalsIgnoreCase(required)))
                    throw new IllegalStateException("Catálogo local sem coluna obrigatória: " + required);
            }
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) continue;
                read++;
                try {
                    List<String> cells = parseCsvLine(line);
                    CatalogRecord item = catalogRecord(header, cells);
                    seen.add(item.id());
                    if (item.name().isBlank() || item.uf().length() != 2 || !validSourceUrl(item.sourceUrl()))
                        throw new IllegalArgumentException("nome, UF ou URL da fonte inválido");
                    if ((item.latitude() == null) != (item.longitude() == null))
                        throw new IllegalArgumentException("coordenada incompleta");
                    Double lat = item.latitude(), lng = item.longitude();
                    if (lat != null && !inBrazil(lat, lng)) { lat = null; lng = null; }
                    String geolocation = geolocationStatus(lat, lng, item.coordinatePrecision());
                    if ("PENDENTE".equals(geolocation)) pendingCoordinates++;
                    boolean exists = !db.query("SELECT id FROM toll_location WHERE source=? AND external_source_id=?",
                            (rs, n) -> rs.getString(1), CATALOG_SOURCE, item.id()).isEmpty();
                    String sql = "INSERT INTO toll_location(id,name,road,km,uf,municipality,sphere,concessionaire,latitude,longitude,geolocation_status,direction,situation,inactivation_date,source,source_url,external_source_id,collected_at,updated_at) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,NULL,?,?,?,?,?) ON DUPLICATE KEY UPDATE name=VALUES(name),road=VALUES(road),km=VALUES(km),uf=VALUES(uf),municipality=VALUES(municipality),sphere=VALUES(sphere),concessionaire=VALUES(concessionaire),latitude=VALUES(latitude),longitude=VALUES(longitude),geolocation_status=VALUES(geolocation_status),direction=VALUES(direction),situation=VALUES(situation),inactivation_date=NULL,source_url=VALUES(source_url),updated_at=VALUES(updated_at)";
                    Timestamp now = Timestamp.from(Instant.now());
                    db.update(sql, UUID.randomUUID().toString(), item.name(), blankNull(item.road()), blankNull(item.km()),
                            item.uf().toUpperCase(Locale.ROOT), blankNull(item.municipality()), item.sphere(), blankNull(item.concessionaire()),
                            lat, lng, geolocation, blankNull(item.direction()), item.situation(), CATALOG_SOURCE,
                            item.sourceUrl(), item.id(), now, item.updatedAt() == null ? now : Timestamp.valueOf(item.updatedAt().atStartOfDay()));
                    if (exists) updated++; else inserted++;
                } catch (Exception ex) {
                    ignored++;
                    issues.add("linha " + (read + 1) + ": " + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()));
                }
            }
        } catch (Exception ex) {
            throw new IllegalStateException("Falha ao ler catálogo local de pedágios: " + ex.getMessage(), ex);
        }
        if (read == 0) throw new IllegalStateException("Catálogo local sem registros; importação cancelada.");
        if (ignored == 0 && !seen.isEmpty()) {
            List<Object> args = new ArrayList<>(); args.add(Timestamp.from(Instant.now())); args.add(CATALOG_SOURCE); args.addAll(seen);
            db.update("UPDATE toll_location SET situation='DESCONHECIDO',updated_at=? WHERE source=? AND external_source_id NOT IN (" +
                    String.join(",", java.util.Collections.nCopies(seen.size(), "?")) + ")", args.toArray());
        }
        ImportSummary summary = new ImportSummary(CATALOG_SOURCE, read, inserted, updated, ignored,
                pendingCoordinates, List.copyOf(issues));
        System.out.printf("[toll-import][%s] lidos=%d inseridos=%d atualizados=%d ignorados=%d geolocalizacao_pendente=%d%n",
                CATALOG_SOURCE, read, inserted, updated, ignored, pendingCoordinates);
        issues.forEach(issue -> System.err.println("[toll-import][" + CATALOG_SOURCE + "] " + issue));
        return summary;
    }

    public List<Toll> forRoute(String routeId, String owner, double toleranceMeters) {
        if (!Double.isFinite(toleranceMeters) || toleranceMeters < 1 || toleranceMeters > 250)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Tolerância deve estar entre 1 e 250 metros.");
        RouteData route = route(routeId, owner);
        try {
            JsonNode points = json.readTree(route.json());
            List<double[]> line = new ArrayList<>();
            for (JsonNode p : points) if (p.size() > 1) line.add(new double[]{p.get(0).asDouble(), p.get(1).asDouble()});
            if (line.size() < 2) return List.of();
            double[] lengths = new double[line.size() - 1]; double total = 0;
            for (int i = 0; i < lengths.length; i++) { lengths[i] = haversine(line.get(i), line.get(i + 1)); total += lengths[i]; }
            final double routeLength = total;
            List<Toll> found = db.query("SELECT * FROM toll_location WHERE situation='ATIVO' AND geolocation_status='CONFIRMADA' AND latitude IS NOT NULL AND longitude IS NOT NULL AND latitude BETWEEN ? AND ? AND longitude BETWEEN ? AND ?",
                    (rs, n) -> toll(rs), minLat(line,toleranceMeters), maxLat(line,toleranceMeters), minLng(line,toleranceMeters), maxLng(line,toleranceMeters));
            List<Toll> matched = new ArrayList<>();
            for (Toll t : found) {
                double[] point = {t.longitude(), t.latitude()};
                double traversed = 0, nearest = Double.MAX_VALUE, along = 0;
                for (int i = 0; i < lengths.length; i++) {
                    double d = pointSegmentMeters(point, line.get(i), line.get(i + 1));
                    if (d < nearest) { nearest = d; along = traversed + Math.min(lengths[i], projectedMeters(point, line.get(i), line.get(i + 1))); }
                    traversed += lengths[i];
                }
                if (nearest <= toleranceMeters && displayable("ATIVO", t.latitude(), t.longitude()))
                    matched.add(new Toll(t.id(), t.name(), t.road(), t.km(), t.uf(), t.municipality(), t.sphere(), t.concessionaire(), t.latitude(), t.longitude(), t.direction(), t.tariffCategory1(), t.source(), t.sourceUrl(), Math.min(routeLength, along)));
            }
            matched.sort((a,b) -> Double.compare(a.distanceFromOriginMeters(), b.distanceFromOriginMeters()));
            List<Toll> deduped = new ArrayList<>();
            for (Toll candidate : matched) {
                int duplicate = -1;
                for (int i=0;i<deduped.size();i++) if (sameStation(candidate, deduped.get(i))) { duplicate=i; break; }
                if (duplicate < 0) deduped.add(candidate);
                else if (deduped.get(duplicate).source().startsWith("ANTT") && candidate.source().equals(CATALOG_SOURCE)) deduped.set(duplicate,candidate);
            }
            return List.copyOf(deduped);
        } catch (ResponseStatusException ex) { throw ex; }
        catch (Exception ex) { throw new IllegalStateException("Não foi possível filtrar pedágios na rota", ex); }
    }

    private RouteData route(String id,String owner) {
        List<RouteData> rows=db.query("SELECT id,owner_email,geometry_json FROM route_plan WHERE id=? AND owner_email=?",
                (rs,n)->new RouteData(rs.getString(2),rs.getString(3),rs.getString(1)),id,owner);
        if(rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Rota não encontrada."); return rows.getFirst();
    }
    private static Toll toll(ResultSet r) throws SQLException { return new Toll(r.getString("id"),r.getString("name"),r.getString("road"),r.getString("km"),r.getString("uf"),r.getString("municipality"),r.getString("sphere"),r.getString("concessionaire"),r.getDouble("latitude"),r.getDouble("longitude"),r.getString("direction"),r.getBigDecimal("category1_tariff"),r.getString("source"),r.getString("source_url"),0); }
    private static CatalogRecord catalogRecord(List<String> h, List<String> c) {
        String status = normalizeSituation(value(h,c,"situacao"));
        return new CatalogRecord(value(h,c,"id_praca"), value(h,c,"praca"), value(h,c,"rodovia"), value(h,c,"uf"),
                value(h,c,"municipio"), value(h,c,"km"), value(h,c,"sentidos_cobrados"), value(h,c,"concessao"),
                normalizeSphere(value(h,c,"esfera")), status, number(value(h,c,"latitude")), number(value(h,c,"longitude")),
                Math.min(coordinatePrecision(value(h,c,"latitude")), coordinatePrecision(value(h,c,"longitude"))),
                value(h,c,"fonte"), date(value(h,c,"atualizado_em")));
    }
    static List<String> parseCsvLine(String line) {
        List<String> cells = new ArrayList<>(); StringBuilder cell = new StringBuilder(); boolean quoted = false;
        for (int i=0;i<line.length();i++) { char ch=line.charAt(i);
            if (ch=='"') { if (quoted && i+1<line.length() && line.charAt(i+1)=='"') { cell.append('"'); i++; } else quoted=!quoted; }
            else if (ch==',' && !quoted) { cells.add(cell.toString().trim()); cell.setLength(0); }
            else cell.append(ch);
        }
        cells.add(cell.toString().trim()); return cells;
    }
    static String normalizeSituation(String value) { return value!=null&&(value.trim().equalsIgnoreCase("ativa")||value.trim().equalsIgnoreCase("ativo"))?"ATIVO":value!=null&&(value.trim().equalsIgnoreCase("inativa")||value.trim().equalsIgnoreCase("inativo"))?"INATIVO":"DESCONHECIDO"; }
    static String geolocationStatus(Double lat,Double lng,int precision){return lat!=null&&lng!=null&&precision>=4&&inBrazil(lat,lng)?"CONFIRMADA":"PENDENTE";}
    static boolean displayable(String situation,double latitude,double longitude){return "ATIVO".equals(situation)&&Double.isFinite(latitude)&&Double.isFinite(longitude)&&inBrazil(latitude,longitude);}
    static boolean sameStation(Toll a,Toll b){return haversine(new double[]{a.longitude(),a.latitude()},new double[]{b.longitude(),b.latitude()})<300&&similarRoad(a.road(),b.road());}
    static double pointSegmentMeters(double[] p,double[] a,double[] b){double lat0=Math.toRadians(p[1]),sx=111320*Math.cos(lat0),sy=110540;double ax=(a[0]-p[0])*sx,ay=(a[1]-p[1])*sy,bx=(b[0]-p[0])*sx,by=(b[1]-p[1])*sy,dx=bx-ax,dy=by-ay,t=(dx*dx+dy*dy)==0?0:Math.max(0,Math.min(1,-(ax*dx+ay*dy)/(dx*dx+dy*dy)));return Math.hypot(ax+dx*t,ay+dy*t);}
    private static String value(List<String> h,List<String> c,String key){for(int i=0;i<h.size();i++)if(h.get(i).trim().equalsIgnoreCase(key))return i<c.size()?c.get(i).trim():"";return "";}
    private static String normalizeSphere(String s){return switch(s.toLowerCase(Locale.ROOT)){case "federal","federal "->"FEDERAL";case "estadual"->"ESTADUAL";case "municipal"->"MUNICIPAL";case "privada"->"PRIVADA";default->null;};}
    private static Double number(String s){try{return s==null||s.isBlank()?null:Double.valueOf(s.replace(',','.'));}catch(Exception e){return null;}}
    static int coordinatePrecision(String s){if(s==null)return 0;int dot=s.indexOf('.');if(dot<0)return 0;String fraction=s.substring(dot+1).replaceAll("0+$","");return fraction.length();}
    private static LocalDate date(String s){try{return s==null||s.isBlank()?null:LocalDate.parse(s.substring(0,10));}catch(Exception e){return null;}}
    private static boolean validSourceUrl(String s){return s!=null&&(s.startsWith("https://")||s.startsWith("http://"));}
    private static String blankNull(String s){return s==null||s.isBlank()?null:s;}
    private static boolean inBrazil(double lat,double lng){return lat>=-34.5&&lat<=5.3&&lng>=-74.0&&lng<=-28.0;}
    private static boolean similarRoad(String a,String b){return a==null||b==null||a.isBlank()||b.isBlank()||a.equalsIgnoreCase(b);}
    private static double latPadding(double meters){return meters/110540.0;}
    private static double lngPadding(List<double[]> p,double meters){double lat=p.stream().mapToDouble(x->x[1]).average().orElse(0);return meters/Math.max(1000,111320*Math.cos(Math.toRadians(lat)));}
    private static double minLat(List<double[]> p,double meters){return p.stream().mapToDouble(x->x[1]).min().orElse(-90)-latPadding(meters);}
    private static double maxLat(List<double[]> p,double meters){return p.stream().mapToDouble(x->x[1]).max().orElse(90)+latPadding(meters);}
    private static double minLng(List<double[]> p,double meters){return p.stream().mapToDouble(x->x[0]).min().orElse(-180)-lngPadding(p,meters);}
    private static double maxLng(List<double[]> p,double meters){return p.stream().mapToDouble(x->x[0]).max().orElse(180)+lngPadding(p,meters);}
    private static double haversine(double[] a,double[] b){double lat1=Math.toRadians(a[1]),lat2=Math.toRadians(b[1]),dlat=lat2-lat1,dlng=Math.toRadians(b[0]-a[0]);double h=Math.sin(dlat/2)*Math.sin(dlat/2)+Math.cos(lat1)*Math.cos(lat2)*Math.sin(dlng/2)*Math.sin(dlng/2);return 6371000*2*Math.atan2(Math.sqrt(h),Math.sqrt(1-h));}
    private static double projectedMeters(double[] p,double[] a,double[] b){double total=haversine(a,b);if(total==0)return 0;double da=haversine(a,p),db=haversine(p,b);return Math.max(0,Math.min(total,(da*da+total*total-db*db)/(2*total)));}
}
