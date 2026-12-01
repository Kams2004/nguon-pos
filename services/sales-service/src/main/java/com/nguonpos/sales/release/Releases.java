package com.nguonpos.sales.release;

import com.nguonpos.sales.audit.AuditService;
import io.jsonwebtoken.Claims;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Desktop till versions and which one each establishment deploys (or none: frozen). */
@Service
public class Releases {

    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final AuditService audit;
    /** Where the installers sit (nginx serves them at /releases/); absent in tests and dev. */
    @org.springframework.beans.factory.annotation.Value("${nguon.releases-dir:/app/releases}")
    java.nio.file.Path releasesDir;

    public Releases(JdbcTemplate jdbc, JsonMapper json, AuditService audit) {
        this.jdbc = jdbc;
        this.json = json;
        this.audit = audit;
    }

    public List<Map<String, Object>> all() {
        return jdbc.query("SELECT version, notes, files, created_at FROM sales.release ORDER BY created_at DESC", (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("version", rs.getString(1));
            m.put("notes", rs.getString(2));
            m.put("files", json.readTree(rs.getString(3)));
            m.put("createdAt", rs.getTimestamp(4).toInstant());
            return m;
        });
    }

    public Optional<String> target(UUID establishmentId) {
        return jdbc.queryForList("SELECT target_version FROM sales.release_policy WHERE establishment_id = ?", String.class, establishmentId)
                .stream().filter(v -> v != null).findFirst();
    }

    /** The release the establishment's tills should install, as sent over their channel. */
    public Optional<Map<String, Object>> targetRelease(UUID establishmentId) {
        return target(establishmentId).flatMap(v -> jdbc.query("SELECT version, notes, files FROM sales.release WHERE version = ?", (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("version", rs.getString(1));
            m.put("notes", rs.getString(2) == null ? "" : rs.getString(2));
            JsonNode files = json.readTree(rs.getString(3));
            m.put("files", files);
            return m;
        }, v).stream().findFirst());
    }

    /** Publish `version` to the establishment's tills, or freeze them where they are (null). */
    /**
     * Removes a version from the list and its installers from the server.
     * Never the one deployed to the tills, nor one newer than it (about to be).
     */
    public void delete(UUID establishmentId, String version, Claims admin) {
        if (protectedVersions(establishmentId).contains(version)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cette version est déployée ou plus récente que la version déployée.");
        }
        if (jdbc.update("DELETE FROM sales.release WHERE version = ?", version) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Version inconnue.");
        }
        deleteFiles(version);
        audit.record(admin, "TERMINAL", "RELEASE_DELETED", "RELEASE", version, "Version " + version + " des caisses supprimée");
    }

    /** Every version older than the deployed one (or, frozen, than the newest). Returns how many. */
    public int deleteOld(UUID establishmentId, Claims admin) {
        java.util.Set<String> keep = protectedVersions(establishmentId);
        List<String> old = jdbc.queryForList("SELECT version FROM sales.release", String.class).stream().filter(v -> !keep.contains(v)).toList();
        for (String v : old) {
            jdbc.update("DELETE FROM sales.release WHERE version = ?", v);
            deleteFiles(v);
        }
        if (!old.isEmpty()) {
            audit.record(admin, "TERMINAL", "RELEASE_DELETED", "RELEASE", null,
                    old.size() + " anciennes versions des caisses supprimées (" + String.join(", ", old) + ")");
        }
        return old.size();
    }

    /** The deployed version and any newer one; frozen: the newest. */
    java.util.Set<String> protectedVersions(UUID establishmentId) {
        List<String> all = jdbc.queryForList("SELECT version FROM sales.release", String.class);
        java.util.Set<String> keep = new java.util.HashSet<>();
        Optional<String> target = target(establishmentId);
        if (target.isPresent()) {
            for (String v : all) if (compare(v, target.get()) >= 0) keep.add(v);
        } else {
            all.stream().max(Releases::compare).ifPresent(keep::add);
        }
        return keep;
    }

    /** MAJOR.MINOR.PATCH order (a version that isn't one sorts first). */
    static int compare(String a, String b) {
        int[] x = parts(a), y = parts(b);
        for (int i = 0; i < 3; i++) if (x[i] != y[i]) return Integer.compare(x[i], y[i]);
        return 0;
    }

    private static int[] parts(String v) {
        int[] out = {-1, -1, -1};
        String[] p = v.split("[.+-]");
        for (int i = 0; i < 3 && i < p.length; i++) {
            try {
                out[i] = Integer.parseInt(p[i]);
            } catch (NumberFormatException e) {
                return new int[]{-1, -1, -1};
            }
        }
        return out;
    }

    private void deleteFiles(String version) {
        if (releasesDir == null || !version.matches("[0-9]{1,5}\\.[0-9]{1,5}\\.[0-9]{1,5}")) return;
        java.nio.file.Path dir = releasesDir.resolve(version).normalize();
        if (!dir.startsWith(releasesDir.normalize()) || !java.nio.file.Files.isDirectory(dir)) return;
        try (var files = java.nio.file.Files.walk(dir)) {
            for (java.nio.file.Path f : files.sorted(java.util.Comparator.reverseOrder()).toList()) java.nio.file.Files.deleteIfExists(f);
        } catch (java.io.IOException e) {
            org.slf4j.LoggerFactory.getLogger(Releases.class).warn("Release {} files not removed: {}", version, e.getMessage());
        }
    }

    public void setTarget(UUID establishmentId, String version, Claims admin) {
        if (version != null && jdbc.queryForObject("SELECT COUNT(*) FROM sales.release WHERE version = ?", Integer.class, version) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Version inconnue.");
        }
        jdbc.update("""
                INSERT INTO sales.release_policy (establishment_id, target_version, updated_at, updated_by_user_id) VALUES (?, ?, now(), ?)
                ON CONFLICT (establishment_id) DO UPDATE SET target_version = excluded.target_version, updated_at = now(),
                    updated_by_user_id = excluded.updated_by_user_id""", establishmentId, version, AuditService.actorId(admin));
        audit.record(admin, "TERMINAL", version == null ? "RELEASE_FROZEN" : "RELEASE_PUBLISHED", "RELEASE", version,
                version == null ? "Mises à jour des caisses gelées" : "Version " + version + " publiée aux caisses");
    }
}
