package com.nexoxyz;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
public class AuthController {
    private static final java.util.Set<String> ROLES = java.util.Set.of("Administrador", "Operação", "Manutenção", "Financeiro", "Diretoria");
    private final JdbcTemplate db;
    private final PasswordEncoder passwords;
    private final JwtEncoder jwt;

    public AuthController(JdbcTemplate db, PasswordEncoder passwords, JwtEncoder jwt) {
        this.db = db; this.passwords = passwords; this.jwt = jwt;
    }

    @Bean CommandLineRunner bootstrapUser(JdbcTemplate db, PasswordEncoder passwords,
            @Value("${nexo.bootstrap.email}") String email, @Value("${nexo.bootstrap.password}") String password) {
        return args -> {
            if (email.isBlank() || password.isBlank()) return;
            Integer count = db.queryForObject("SELECT COUNT(*) FROM app_user", Integer.class);
            if (count != null && count == 0)
                db.update("INSERT INTO app_user(email,password_hash,role,active) VALUES(?,?,?,true)",
                    email.toLowerCase().trim(), passwords.encode(password), "Administrador");
        };
    }

    public record Credentials(String email, String password) {}
    public record NewUser(String email, String password, String role) {}
    public record UserUpdate(String role, boolean active, String password) {}

    @GetMapping("/users")
    public List<Map<String,Object>> users() {
        return db.query("SELECT email,role,active FROM app_user ORDER BY email", (rs, row) ->
            Map.of("email", rs.getString("email"), "role", rs.getString("role"), "active", rs.getBoolean("active")));
    }

    @PutMapping("/users/{email}")
    public Map<String,Object> updateUser(@PathVariable String email, @RequestBody UserUpdate user,
            @AuthenticationPrincipal Jwt current) {
        if (!ROLES.contains(user.role()) || (user.password() != null && !user.password().isBlank() && user.password().length() < 12))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Perfil ou senha inválidos.");
        String normalized = email.toLowerCase().trim();
        if (normalized.equalsIgnoreCase(current.getSubject()) &&
            (!user.active() || !"Administrador".equals(user.role())))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Não é possível bloquear ou rebaixar a própria conta.");
        int changed = user.password() == null || user.password().isBlank()
            ? db.update("UPDATE app_user SET role=?,active=? WHERE email=?", user.role(), user.active(), normalized)
            : db.update("UPDATE app_user SET role=?,active=?,password_hash=? WHERE email=?", user.role(), user.active(), passwords.encode(user.password()), normalized);
        if (changed == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Conta não encontrada.");
        return Map.of("email", normalized, "role", user.role(), "active", user.active());
    }

    @DeleteMapping("/users/{email}")
    public Map<String,Boolean> deleteUser(@PathVariable String email, @AuthenticationPrincipal Jwt current) {
        String normalized = email.toLowerCase().trim();
        if (normalized.equalsIgnoreCase(current.getSubject()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Não é possível excluir a própria conta.");
        if (db.update("DELETE FROM app_user WHERE email=?", normalized) == 0)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Conta não encontrada.");
        return Map.of("deleted", true);
    }

    @PostMapping("/auth/login")
    public Map<String,String> login(@RequestBody Credentials credentials) {
        if (credentials.email() == null || credentials.password() == null)
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Credenciais inválidas.");
        var rows = db.queryForList("SELECT email,password_hash,role,active FROM app_user WHERE email=?",
            credentials.email().toLowerCase().trim());
        if (rows.isEmpty() || !Boolean.TRUE.equals(rows.getFirst().get("active")) ||
            !passwords.matches(credentials.password(), (String) rows.getFirst().get("password_hash")))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Credenciais inválidas.");
        String email = (String) rows.getFirst().get("email");
        String role = (String) rows.getFirst().get("role");
        Instant now = Instant.now();
        var claims = JwtClaimsSet.builder().issuer("nexo-backend").subject(email)
            .issuedAt(now).expiresAt(now.plus(8, ChronoUnit.HOURS)).claim("scope", role).build();
        String token = jwt.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
        return Map.of("token", token, "role", role, "email", email);
    }

    @PostMapping("/users")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,String> create(@RequestBody NewUser user) {
        if (user.email() == null || !user.email().matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$") ||
            user.password() == null || user.password().length() < 12 || !ROLES.contains(user.role()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Email, senha ou perfil inválido.");
        try {
            db.update("INSERT INTO app_user(email,password_hash,role,active) VALUES(?,?,?,true)",
                user.email().toLowerCase().trim(), passwords.encode(user.password()), user.role());
            return Map.of("email", user.email().toLowerCase().trim(), "role", user.role());
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Email já cadastrado.");
        }
    }
}
