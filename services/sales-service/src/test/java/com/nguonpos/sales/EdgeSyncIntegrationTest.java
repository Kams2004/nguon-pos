package com.nguonpos.sales;

import com.nguonpos.sales.edgesync.InternalClients;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.pkcs.jcajce.JcaPKCS10CertificationRequestBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigInteger;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * Desktop tills against a real Postgres: enrollment with a one-time code,
 * the certificate-guarded live channel, signed and ordered records, the
 * gate feed reaching the other tills, voids, and revocation.
 * nginx's certificate check is simulated by the X-Client-* headers it sets.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "jwt.signing-secret=" + EdgeSyncIntegrationTest.SECRET)
class EdgeSyncIntegrationTest {

    static final String SECRET = "integration-test-secret-integration-test-secret-0123456789";
    static final JsonMapper JSON = JsonMapper.builder().build();
    static Path caDir;

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine");

    @MockitoBean
    InternalClients internal;

    @LocalServerPort
    int port;

    @Autowired
    JdbcTemplate jdbc;

    final HttpClient http = HttpClient.newHttpClient();
    final UUID establishment = UUID.randomUUID();
    final UUID gate = UUID.randomUUID();
    final UUID cashier = UUID.randomUUID();
    final UUID ticketType = UUID.randomUUID();

    @BeforeAll
    static void createDeviceCa() throws Exception {
        caDir = Files.createTempDirectory("device-ca");
        KeyPair root = ecKeys();
        X509Certificate rootCert = caCert("CN=Test Root", root, "CN=Test Root", root);
        KeyPair issuing = ecKeys();
        X509Certificate issuingCert = caCert("CN=Test Issuing", issuing, "CN=Test Root", root);
        Files.writeString(caDir.resolve("issuing-ca.crt"), pem("CERTIFICATE", issuingCert.getEncoded()));
        Files.writeString(caDir.resolve("issuing-ca.key"), pem("PRIVATE KEY", issuing.getPrivate().getEncoded()));
        Files.writeString(caDir.resolve("ca-chain.pem"), pem("CERTIFICATE", issuingCert.getEncoded()) + pem("CERTIFICATE", rootCert.getEncoded()));
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("device-ca.dir", () -> caDir.toString());
        r.add("nguon.releases-dir", () -> releasesDir.toString());
    }

    static final java.nio.file.Path releasesDir;

    static {
        try {
            releasesDir = java.nio.file.Files.createTempDirectory("releases");
        } catch (java.io.IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @BeforeEach
    void otherServices() {
        for (String schema : new String[]{"auth", "catalog"}) {
            jdbc.execute("CREATE SCHEMA IF NOT EXISTS " + schema);
            jdbc.execute("CREATE TABLE IF NOT EXISTS " + schema + ".audit_log (LIKE sales.audit_log INCLUDING ALL)");
        }
        when(internal.gateConfig(any(), any())).thenReturn(JSON.readTree(
                "{\"gate\":{\"id\":\"" + gate + "\",\"name\":\"Porte T\",\"code\":\"GATE-T\",\"signingSecret\":\"" + "ab".repeat(32) + "\"},\"ticketTypes\":[]}"));
        when(internal.gateUsers(any(), any())).thenReturn(JSON.readTree(
                "[{\"id\":\"" + cashier + "\",\"username\":\"c1\",\"fullName\":\"Caissière Une\",\"role\":\"CASHIER\",\"passwordHash\":\"$2a$10$x\",\"active\":true}]"));
    }

    @Test
    void anEnrolledTillSyncsLiveAndTheOtherTillsOfItsGateHearAboutIt() throws Exception {
        Till a = enroll("Caisse A");
        Till b = enroll("Caisse B");
        assertThat(a.deviceNo).isEqualTo(1);
        assertThat(b.deviceNo).isEqualTo(2);

        Channel chA = a.connect();
        Channel chB = b.connect();
        assertThat(chA.next("WELCOME").get("watermark").asLong()).isZero();
        JsonNode catalog = chA.next("CATALOG");
        assertThat(catalog.get("bootstrap").get("gate").get("signingSecret").asString()).hasSize(64); // only over this channel
        assertThat(chA.next("USERS").get("users").get(0).get("fullName").asString()).isEqualTo("Caissière Une");
        chB.next("WELCOME");

        // A sells: the signed record is accepted, gets central's number, and lands in the database.
        UUID sale = UUID.randomUUID();
        UUID ticket = UUID.randomUUID();
        chA.send(push(a, 1, "SALE", saleEntry(sale, ticket)));
        JsonNode ack = chA.next("ACK").get("results").get(0);
        assertThat(ack.get("status").asString()).isEqualTo("ACCEPTED");
        assertThat(ack.get("referenceNumber").asString()).startsWith("NG-");
        assertThat(jdbc.queryForObject("SELECT terminal_id FROM sales.transaction WHERE id = ?", UUID.class, sale)).isEqualTo(a.id);

        // B, same gate, hears about A's ticket at once — it can admit it, or refuse a second entry.
        JsonNode feed = chB.next("FEED").get("events").get(0);
        assertThat(feed.get("type").asString()).isEqualTo("SALE");
        assertThat(feed.get("payload").get("tickets").get(0).get("id").asString()).isEqualTo(ticket.toString());

        // Resent after a lost ACK: recognised, not doubled.
        chA.send(push(a, 1, "SALE", saleEntry(sale, ticket)));
        assertThat(chA.next("ACK").get("results").get(0).get("status").asString()).isEqualTo("DUPLICATE");
        // A record skipping one: held back.
        chA.send(push(a, 3, "SALE", saleEntry(UUID.randomUUID(), UUID.randomUUID())));
        assertThat(chA.next("ACK").get("results").get(0).get("status").asString()).isEqualTo("GAP");
        // A record signed by another key: refused.
        String forged = push(a, 2, "SALE", saleEntry(UUID.randomUUID(), UUID.randomUUID())).replaceAll("\"sig\":\"[^\"]+\"", "\"sig\":\"" + sign(ecKeys(), "x") + "\"");
        chA.send(forged);
        assertThat(chA.next("ACK").get("results").get(0).get("status").asString()).isEqualTo("REJECTED");

        // A void at central reaches the gate's tills.
        HttpResponse<String> voided = http.send(HttpRequest.newBuilder(URI.create(base() + "/sales/transactions/" + sale + "/void"))
                .header("Authorization", "Bearer " + adminToken()).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"reason\":\"Erreur\"}")).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(voided.statusCode()).isEqualTo(200);
        chB.send("{\"t\":\"FEED_ACK\",\"cursor\":" + feed.get("cursor").asLong() + "}");
        assertThat(chB.next("FEED").get("events").get(0).get("type").asString()).isEqualTo("SALE_VOIDED");

        // Revoked: cut off now, and refused on reconnection.
        HttpResponse<String> revoked = http.send(HttpRequest.newBuilder(URI.create(base() + "/sales/admin/devices/" + b.id + "/revoke"))
                .header("Authorization", "Bearer " + adminToken()).POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(revoked.statusCode()).isEqualTo(204);
        assertThat(chB.closed.get(5, TimeUnit.SECONDS)).isEqualTo(4403);
        assertThat(b.tryConnect()).isFalse();
        assertThat(b.connect().closed.get(5, TimeUnit.SECONDS)).isEqualTo(4403); // told why, so it shows its enrollment screen
    }

    @Test
    void afterTheDataIsErasedATillIsToldToEnrollAgainAndWhatItMadeBeforeIsNotTakenIn() throws Exception {
        Till t = enroll("Caisse remise à zéro");
        Channel ch = t.connect();
        ch.next("WELCOME");
        ch.send(push(t, 1, "SALE", saleEntry(UUID.randomUUID(), UUID.randomUUID())));
        assertThat(ch.next("ACK").get("results").get(0).get("status").asString()).isEqualTo("ACCEPTED");
        ch.ws.sendClose(1000, "");

        // deploy/vps/reset-data.sh: the till's row goes (its sequence watermark stays), the reset is dated.
        Instant before = Instant.now().minusSeconds(60);
        jdbc.update("DELETE FROM sales.device WHERE id = ?", t.id);
        jdbc.update("INSERT INTO sales.data_reset (id, reset_at) VALUES (1, now()) ON CONFLICT (id) DO UPDATE SET reset_at = excluded.reset_at");
        try {
            // Unknown now, but its certificate is ours: told so (4403), not left retrying.
            assertThat(t.connect().closed.get(5, TimeUnit.SECONDS)).isEqualTo(4403);

            // Enrolled again (same machine, same identity, numbering continues).
            HttpResponse<String> again = enrollRequest(t.id, createCode("Caisse remise à zéro"), t.keys);
            assertThat(again.statusCode()).as(again.body()).isEqualTo(200);
            t.certPem = JSON.readTree(again.body()).get("certificatePem").asString();
            Thread.sleep(31_000); // DataReset reads the date at most every 30 s
            Channel ch2 = t.connect();
            assertThat(ch2.next("WELCOME").get("watermark").asLong()).isEqualTo(1);

            // A sale made before the reset, still waiting on the till: acknowledged, not taken in.
            UUID old = UUID.randomUUID();
            ch2.send(push(t, 2, "SALE", saleEntry(old, UUID.randomUUID()), String.format("%013d-0000", before.toEpochMilli())));
            JsonNode skipped = ch2.next("ACK").get("results").get(0);
            assertThat(skipped.get("status").asString()).isEqualTo("DUPLICATE");
            assertThat(skipped.get("reason").asString()).isEqualTo("BEFORE_RESET");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM sales.transaction WHERE id = ?", Integer.class, old)).isZero();

            // The next one, made after: taken in.
            UUID fresh = UUID.randomUUID();
            ch2.send(push(t, 3, "SALE", saleEntry(fresh, UUID.randomUUID())));
            assertThat(ch2.next("ACK").get("results").get(0).get("status").asString()).isEqualTo("ACCEPTED");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM sales.transaction WHERE id = ?", Integer.class, fresh)).isEqualTo(1);
        } finally {
            jdbc.update("DELETE FROM sales.data_reset");
        }
    }

    @Test
    void aRevokedTillCanBeEnrolledAgainAtAnotherGateButNotByAnotherMachine() throws Exception {
        Till t = enroll("Caisse mobile");
        http.send(HttpRequest.newBuilder(URI.create(base() + "/sales/admin/devices/" + t.id + "/revoke"))
                .header("Authorization", "Bearer " + adminToken()).POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(t.tryConnect()).isFalse();

        // Another machine claiming the same identity: refused.
        assertThat(enrollRequest(t.id, createCode("", gate), ecKeys()).statusCode()).isEqualTo(409);

        // The same till (same key), with a new code for another gate: back in service there.
        UUID otherGate = UUID.randomUUID();
        HttpResponse<String> again = enrollRequest(t.id, createCode("", otherGate), t.keys);
        assertThat(again.statusCode()).as(again.body()).isEqualTo(200);
        JsonNode body = JSON.readTree(again.body());
        assertThat(body.get("gateId").asString()).isEqualTo(otherGate.toString());
        assertThat(body.get("deviceNo").asInt()).isEqualTo(1);
        assertThat(body.get("label").asString()).isEqualTo("Caisse n° 1");
        var row = jdbc.queryForMap("SELECT status, gate_id, revoked_at FROM sales.device WHERE id = ?", t.id);
        assertThat(row.get("status")).isEqualTo("ACTIVE");
        assertThat(row.get("gate_id")).isEqualTo(otherGate);
        assertThat(row.get("revoked_at")).isNull();
        t.certPem = body.get("certificatePem").asString();
        assertThat(t.tryConnect()).isTrue();
    }

    @Test
    void aTillBackFromALongTimeOfflineSendsEverythingInOneBigBatch() throws Exception {
        Till t = enroll("Caisse revenue en ligne");
        Channel ch = t.connect();
        // 60 sales made offline, pushed at once: far above the server's 8 KB default per message.
        List<Map<String, Object>> records = new java.util.ArrayList<>();
        String hlc = String.format("%013d-0000", System.currentTimeMillis());
        for (int seq = 1; seq <= 60; seq++) {
            String payload = saleEntry(UUID.randomUUID(), UUID.randomUUID());
            String signed = String.join("\u001f", t.id.toString(), Long.toString(seq), "SALE", hlc, cashier.toString(), payload);
            records.add(Map.of("origin", t.id.toString(), "seq", seq, "type", "SALE", "hlc", hlc, "actorUserId", cashier.toString(),
                    "payload", payload, "sig", sign(t.keys, signed)));
        }
        String push = JSON.writeValueAsString(Map.of("t", "PUSH", "batchId", "big", "records", records));
        assertThat(push.length()).isGreaterThan(30_000);
        ch.send(push);
        JsonNode results = ch.next("ACK").get("results");
        assertThat(results.size()).isEqualTo(60);
        for (JsonNode r : results) assertThat(r.get("status").asString()).isEqualTo("ACCEPTED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sales.transaction WHERE terminal_id = ?", Integer.class, t.id)).isEqualTo(60);
    }

    @Test
    void aReprintedTicketIsJournaledAnnouncedListedAndCountedOnItsSale() throws Exception {
        Till t = enroll("Caisse réimpression");
        Channel ch = t.connect();
        UUID sale = UUID.randomUUID();
        UUID ticket = UUID.randomUUID();
        ch.send(push(t, 1, "SALE", saleEntry(sale, ticket)));
        assertThat(ch.next("ACK").get("results").get(0).get("status").asString()).isEqualTo("ACCEPTED");

        String number = "GATE-T-" + sale.toString().substring(0, 8) + "-0-0";
        String first = """
                {"printId":"%s","transactionId":"%s","tickets":[{"ticketId":"%s","ticketNumber":"%s","printNo":1}],
                 "reprint":false,"reason":null,"printedAt":"%s"}""".formatted(UUID.randomUUID(), sale, ticket, number, Instant.now()).replace("\n", "");
        ch.send(push(t, 2, "PRINT", first));
        assertThat(ch.next("ACK").get("results").get(0).get("status").asString()).isEqualTo("ACCEPTED");
        String again = """
                {"printId":"%s","transactionId":"%s","tickets":[{"ticketId":"%s","ticketNumber":"%s","printNo":2}],
                 "reprint":true,"reason":"Papier coincé","printedAt":"%s"}""".formatted(UUID.randomUUID(), sale, ticket, number, Instant.now()).replace("\n", "");
        ch.send(push(t, 3, "PRINT", again));
        assertThat(ch.next("ACK").get("results").get(0).get("status").asString()).isEqualTo("ACCEPTED");

        // Journaled under the cashier's name, with the reason.
        String journal = jdbc.queryForObject(
                "SELECT summary FROM sales.audit_log WHERE action = 'TICKET_REPRINTED' AND entity_id = ? ORDER BY occurred_at DESC LIMIT 1",
                String.class, sale.toString());
        assertThat(journal).contains(number).contains("2e impression").contains("Papier coincé");

        // The journal shows it under its gate, as a print — not among back-office activity.
        HttpResponse<String> atGate = http.send(HttpRequest.newBuilder(URI.create(base() + "/sales/admin/audit?category=PRINT&gate=" + gate))
                .header("Authorization", "Bearer " + adminToken()).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(atGate.statusCode()).as(atGate.body()).isEqualTo(200);
        assertThat(atGate.body()).contains(number).contains("\"gateId\":\"" + gate + "\"");
        HttpResponse<String> backOffice = http.send(HttpRequest.newBuilder(URI.create(base() + "/sales/admin/audit?category=PRINT&gate=none"))
                .header("Authorization", "Bearer " + adminToken()).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(backOffice.body()).doesNotContain(number);

        // Listed for the reports (the first print is not a reprint)…
        HttpResponse<String> list = http.send(HttpRequest.newBuilder(URI.create(base() + "/sales/admin/reprints"))
                .header("Authorization", "Bearer " + adminToken()).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(list.statusCode()).as(list.body()).isEqualTo(200);
        int mine = 0;
        for (JsonNode r : JSON.readTree(list.body())) {
            if (r.get("transactionId").asString().equals(sale.toString())) {
                mine++;
                assertThat(r.get("printNo").asInt()).isEqualTo(2);
                assertThat(r.get("deviceLabel").asString()).isEqualTo("Caisse réimpression");
                assertThat(r.get("reference").asString()).startsWith("NG-");
            }
        }
        assertThat(mine).isEqualTo(1);

        // …and counted on the sale.
        HttpResponse<String> sales = http.send(HttpRequest.newBuilder(URI.create(base() + "/sales/transactions?terminalId=" + t.id))
                .header("Authorization", "Bearer " + adminToken()).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(JSON.readTree(sales.body()).get("content").get(0).get("reprints").asInt()).isEqualTo(1);
    }

    @Autowired
    com.nguonpos.sales.sync.PresenceService presence;

    @Test
    void aTillThatGoesSilentEndsItsCashiersSessionAtItsLastContact() throws Exception {
        Till t = enroll("Caisse éteinte");
        Channel ch = t.connect();
        ch.send("{\"t\":\"STATUS\",\"pending\":0,\"userId\":\"" + cashier + "\"}");
        await(() -> jdbc.queryForObject("SELECT COUNT(*) FROM sales.till_session WHERE terminal_id = ? AND ended_at IS NULL", Integer.class, t.id) == 1);
        ch.ws.sendClose(1000, "").join(); // switched off
        jdbc.update("UPDATE sales.terminal SET last_seen_at = now() - interval '2 minutes' WHERE id = ?", t.id);
        jdbc.update("UPDATE sales.till_session SET last_seen_at = now() - interval '2 minutes' WHERE terminal_id = ?", t.id);
        presence.sweep();
        var s = jdbc.queryForMap("SELECT ended_at, last_seen_at FROM sales.till_session WHERE terminal_id = ?", t.id);
        assertThat(s.get("ended_at")).isEqualTo(s.get("last_seen_at")); // ended at the last contact, not "en cours"

        // Back with the same person still signed in: a new session.
        Channel again = t.connect();
        again.send("{\"t\":\"STATUS\",\"pending\":0,\"userId\":\"" + cashier + "\"}");
        await(() -> jdbc.queryForObject("SELECT COUNT(*) FROM sales.till_session WHERE terminal_id = ? AND ended_at IS NULL", Integer.class, t.id) == 1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sales.till_session WHERE terminal_id = ?", Integer.class, t.id)).isEqualTo(2);
    }

    @Test
    void whoWorkedOnWhichTillAndFromWhenToWhenIsKept() throws Exception {
        Till t = enroll("Caisse historique");
        Channel ch = t.connect();
        ch.send("{\"t\":\"STATUS\",\"pending\":0,\"userId\":\"" + cashier + "\"}");
        await(() -> jdbc.queryForObject("SELECT COUNT(*) FROM sales.till_session WHERE terminal_id = ? AND ended_at IS NULL", Integer.class, t.id) == 1);
        ch.send("{\"t\":\"STATUS\",\"pending\":0}"); // the cashier logged out
        await(() -> jdbc.queryForObject("SELECT COUNT(*) FROM sales.till_session WHERE terminal_id = ? AND ended_at IS NOT NULL", Integer.class, t.id) == 1);
        ch.send("{\"t\":\"STATUS\",\"pending\":0,\"update\":\"READY\",\"updateDetail\":{\"state\":\"READY\",\"targetVersion\":\"0.3.11\",\"error\":null}}");
        // still nobody: no new session — and the update state is kept for "Mises à jour"
        await(() -> "READY".equals(jdbc.queryForObject("SELECT update_state FROM sales.device WHERE id = ?", String.class, t.id)));
        assertThat(jdbc.queryForObject("SELECT update_target FROM sales.device WHERE id = ?", String.class, t.id)).isEqualTo("0.3.11");

        HttpResponse<String> res = http.send(HttpRequest.newBuilder(URI.create(base() + "/sales/admin/sync-status/sessions"))
                .header("Authorization", "Bearer " + adminToken()).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
        JsonNode mine = null;
        for (JsonNode s : JSON.readTree(res.body())) if (s.get("terminalId").asString().equals(t.id.toString())) mine = s;
        assertThat(mine).isNotNull();
        assertThat(mine.get("userId").asString()).isEqualTo(cashier.toString());
        assertThat(mine.get("gateId").asString()).isEqualTo(gate.toString());
        assertThat(mine.get("deviceLabel").asString()).isEqualTo("Caisse historique");
        assertThat(mine.get("endedAt").isNull()).isFalse();
        var terminal = jdbc.queryForMap("SELECT logged_in, current_user_id FROM sales.terminal WHERE id = ?", t.id);
        assertThat(terminal.get("logged_in")).isEqualTo(false);
        assertThat(terminal.get("current_user_id")).isNull();
    }

    static void await(java.util.function.BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 50 && !condition.getAsBoolean(); i++) Thread.sleep(100);
        assertThat(condition.getAsBoolean()).isTrue();
    }

    @Test
    void anEnrollmentCodeWorksOnceAndTheChannelNeedsACertificate() throws Exception {
        String code = createCode("Caisse X");
        KeyPair keys = ecKeys();
        assertThat(enrollRequest(UUID.randomUUID(), code, keys).statusCode()).isEqualTo(200);
        HttpResponse<String> again = enrollRequest(UUID.randomUUID(), code, ecKeys());
        assertThat(again.statusCode()).isEqualTo(403);
        assertThat(again.body()).contains("INVALID_CODE");

        HttpResponse<String> noCert = http.send(HttpRequest.newBuilder(URI.create(base() + "/edge/v1/ws")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(noCert.statusCode()).isIn(400, 403); // not a usable channel without nginx's certificate check
        Throwable refused = null;
        try {
            http.newWebSocketBuilder().buildAsync(URI.create("ws://localhost:" + port + "/edge/v1/ws"), new WebSocket.Listener() {
            }).get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            refused = e;
        }
        assertThat(refused).isNotNull();
    }

    @Test
    void tillsAreToldWhichVersionToRunAndAFreezeHoldsThem() throws Exception {
        jdbc.update("""
                INSERT INTO sales.release (version, notes, files) VALUES ('0.9.0', 'Notes',
                  '[{"platform":"linux-deb","url":"/releases/0.9.0/nguon-pos_0.9.0_amd64.deb","sha256":"%s","signature":"s","size":1}]')
                ON CONFLICT (version) DO NOTHING""".formatted("ab".repeat(32)));
        Till till = enroll(""); // no name given: numbered
        assertThat(jdbc.queryForObject("SELECT label FROM sales.device WHERE id = ?", String.class, till.id)).isEqualTo("Caisse n° " + till.deviceNo);
        Channel ch = till.connect();
        assertThat(ch.next("RELEASE").get("frozen").asBoolean()).isTrue(); // nothing published yet
        assertThat(jdbc.queryForObject("SELECT app_version FROM sales.device WHERE id = ?", String.class, till.id)).isEqualTo("test");

        assertThat(setTarget("\"0.9.0\"").statusCode()).isEqualTo(200);
        JsonNode release = ch.next("RELEASE").get("release");
        assertThat(release.get("version").asString()).isEqualTo("0.9.0");
        assertThat(release.get("files").get(0).get("platform").asString()).isEqualTo("linux-deb");

        assertThat(setTarget("\"7.7.7\"").statusCode()).isEqualTo(404); // not a registered version
        assertThat(setTarget("\"1;DROP\"").statusCode()).isEqualTo(400);
        assertThat(setTarget("null").statusCode()).isEqualTo(200);
        assertThat(ch.next("RELEASE").get("frozen").asBoolean()).isTrue();
    }

    @Test
    void oldVersionsAreDeletedWithTheirInstallersButNeverTheDeployedOneOrANewerOne() throws Exception {
        for (String v : List.of("0.8.0", "0.9.0", "0.9.5")) {
            jdbc.update("""
                    INSERT INTO sales.release (version, notes, files) VALUES (?, 'n',
                      '[{"platform":"linux-deb","url":"/releases/x","sha256":"%s","signature":"s","size":1}]')
                    ON CONFLICT (version) DO NOTHING""".formatted("ab".repeat(32)), v);
            java.nio.file.Files.createDirectories(releasesDir.resolve(v));
            java.nio.file.Files.writeString(releasesDir.resolve(v).resolve("nguon-pos_" + v + "_amd64.deb"), "installer");
        }
        assertThat(setTarget("\"0.9.0\"").statusCode()).isEqualTo(200);

        for (String v : List.of("0.9.0", "0.9.5")) { // deployed, and about to be
            HttpResponse<String> refused = http.send(HttpRequest.newBuilder(URI.create(base() + "/sales/admin/releases/" + v))
                    .header("Authorization", "Bearer " + adminToken()).DELETE().build(), HttpResponse.BodyHandlers.ofString());
            assertThat(refused.statusCode()).as(v).isEqualTo(409);
        }
        HttpResponse<String> pruned = http.send(HttpRequest.newBuilder(URI.create(base() + "/sales/admin/releases/delete-old"))
                .header("Authorization", "Bearer " + adminToken()).POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(pruned.statusCode()).as(pruned.body()).isEqualTo(200);
        assertThat(JSON.readTree(pruned.body()).get("deleted").asInt()).isGreaterThanOrEqualTo(1);
        List<String> left = jdbc.queryForList("SELECT version FROM sales.release", String.class);
        assertThat(left).contains("0.9.0", "0.9.5").doesNotContain("0.8.0");
        assertThat(java.nio.file.Files.exists(releasesDir.resolve("0.8.0"))).isFalse();
        assertThat(java.nio.file.Files.exists(releasesDir.resolve("0.9.0").resolve("nguon-pos_0.9.0_amd64.deb"))).isTrue();
    }

    @Test
    void codesWaitingForTheirTillAreListedAndCanBeCancelled() throws Exception {
        String code = createCode("Caisse VIP");
        HttpResponse<String> list = http.send(HttpRequest.newBuilder(URI.create(base() + "/sales/admin/devices/enrollment-codes"))
                .header("Authorization", "Bearer " + adminToken()).GET().build(), HttpResponse.BodyHandlers.ofString());
        JsonNode pending = null;
        for (JsonNode c : JSON.readTree(list.body())) if (c.get("label").asString().equals("Caisse VIP")) pending = c;
        assertThat(pending).as(list.body()).isNotNull();
        assertThat(pending.get("gateId").asString()).isEqualTo(gate.toString());
        assertThat(list.body()).doesNotContain(code); // only shown once, when created

        HttpResponse<String> cancelled = http.send(HttpRequest.newBuilder(URI.create(base() + "/sales/admin/devices/enrollment-codes/" + pending.get("id").asString()))
                .header("Authorization", "Bearer " + adminToken()).DELETE().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(cancelled.statusCode()).isEqualTo(204);
        assertThat(enrollRequest(UUID.randomUUID(), code, ecKeys()).statusCode()).isEqualTo(403);
    }

    @Test
    void tillsOfAGateLearnWhereTheirNeighboursAreAndWhichToRefuse() throws Exception {
        Till a = enroll("Caisse LAN A");
        Till b = enroll("Caisse LAN B");
        Channel chA = a.connect();
        Channel chB = b.connect();
        chB.next("PEERS");
        chA.send("{\"t\":\"STATUS\",\"pending\":0,\"lan\":[\"192.168.1.23:47310\",\"not an address\"]}");
        JsonNode peers = null;
        for (int i = 0; i < 5 && peers == null; i++) {
            for (JsonNode p : chB.next("PEERS").get("peers")) {
                if (p.get("deviceId").asString().equals(a.id.toString()) && !p.get("addresses").isEmpty()) peers = p;
            }
        }
        assertThat(peers).isNotNull();
        assertThat(peers.get("label").asString()).isEqualTo("Caisse LAN A");
        assertThat(peers.get("addresses").size()).isEqualTo(1); // the junk entry is dropped
        assertThat(peers.get("addresses").get(0).asString()).isEqualTo("192.168.1.23:47310");

        HttpResponse<String> revoked = http.send(HttpRequest.newBuilder(URI.create(base() + "/sales/admin/devices/" + a.id + "/revoke"))
                .header("Authorization", "Bearer " + adminToken()).POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(revoked.statusCode()).isEqualTo(204);
        boolean refused = false;
        for (int i = 0; i < 5 && !refused; i++) {
            for (JsonNode r : chB.next("PEERS").get("revoked")) refused |= r.asString().equals(a.id.toString());
        }
        assertThat(refused).isTrue();
    }

    @Test
    void tillsOfAGateLearnWhereTheOthersAreOnTheLanAndWhichWereRevoked() throws Exception {
        Till a = enroll("Caisse LAN A");
        Till b = enroll("Caisse LAN B");
        Channel chA = a.connect();
        Channel chB = b.connect();
        chB.next("PEERS");
        chA.send("{\"t\":\"STATUS\",\"pending\":0,\"lan\":[\"192.168.1.20:47310\",\"not-an-address\"]}");
        JsonNode peers = null;
        for (int i = 0; i < 5 && peers == null; i++) {
            for (JsonNode p : chB.next("PEERS").get("peers")) {
                if (p.get("deviceId").asString().equals(a.id.toString()) && !p.get("addresses").isEmpty()) peers = p;
            }
        }
        assertThat(peers).isNotNull();
        assertThat(peers.get("addresses").toString()).isEqualTo("[\"192.168.1.20:47310\"]"); // garbage dropped
        assertThat(peers.get("label").asString()).isEqualTo("Caisse LAN A");

        http.send(HttpRequest.newBuilder(URI.create(base() + "/sales/admin/devices/" + a.id + "/revoke"))
                .header("Authorization", "Bearer " + adminToken()).POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        boolean told = false;
        for (int i = 0; i < 5 && !told; i++) told = chB.next("PEERS").get("revoked").toString().contains(a.id.toString());
        assertThat(told).isTrue();
    }

    @Test
    void aTicketLetInByTwoTillsThatCouldNotTalkIsASecondEntryNotARefusal() throws Exception {
        Till a = enroll("Caisse D1");
        Till b = enroll("Caisse D2");
        Channel chA = a.connect();
        Channel chB = b.connect();
        chA.next("WELCOME");
        chB.next("WELCOME");
        UUID sale = UUID.randomUUID(), ticket = UUID.randomUUID();
        chA.send(push(a, 1, "SALE", saleEntry(sale, ticket)));
        chA.next("ACK");
        String scan = "{\"clientScanId\":\"%s\",\"ticketId\":\"" + ticket + "\",\"scannedAt\":\"" + Instant.now() + "\",\"localDecision\":\"%s\"}";

        chA.send(push(a, 2, "SCAN", scan.formatted(UUID.randomUUID(), "ACCEPTED")));
        assertThat(chA.next("ACK").get("results").get(0).get("scanResult").asString()).isEqualTo("ACCEPTED");
        chB.send(push(b, 1, "SCAN", scan.formatted(UUID.randomUUID(), "ACCEPTED")));   // B let someone in too
        assertThat(chB.next("ACK").get("results").get(0).get("scanResult").asString()).isEqualTo("DUPLICATE_ENTRY");
        chB.send(push(b, 2, "SCAN", scan.formatted(UUID.randomUUID(), "ALREADY_REDEEMED"))); // B refused this one
        assertThat(chB.next("ACK").get("results").get(0).get("scanResult").asString()).isEqualTo("REJECTED_ALREADY_REDEEMED");

        // A refusal that reaches central before the entry it was refused for (relayed later) is never the entry.
        UUID sale2 = UUID.randomUUID(), ticket2 = UUID.randomUUID();
        chA.send(push(a, 3, "SALE", saleEntry(sale2, ticket2)));
        chA.next("ACK");
        String scan2 = scan.replace(ticket.toString(), ticket2.toString());
        chB.send(push(b, 3, "SCAN", scan2.formatted(UUID.randomUUID(), "ALREADY_REDEEMED")));
        assertThat(chB.next("ACK").get("results").get(0).get("scanResult").asString()).isEqualTo("REJECTED_ALREADY_REDEEMED");
        assertThat(jdbc.queryForObject("SELECT status FROM sales.ticket WHERE id = ?", String.class, ticket2)).isEqualTo("ISSUED");
        chA.send(push(a, 4, "SCAN", scan2.formatted(UUID.randomUUID(), "ACCEPTED")));
        assertThat(chA.next("ACK").get("results").get(0).get("scanResult").asString()).isEqualTo("ACCEPTED");

        // Two real entries: the earlier by the tills' clock is the entry, even when it arrives second — as on the tills.
        UUID sale3 = UUID.randomUUID(), ticket3 = UUID.randomUUID();
        chA.send(push(a, 5, "SALE", saleEntry(sale3, ticket3)));
        chA.next("ACK");
        String scan3 = scan.replace(ticket.toString(), ticket3.toString());
        UUID late = UUID.randomUUID(), early = UUID.randomUUID();
        chA.send(push(a, 6, "SCAN", scan3.formatted(late, "ACCEPTED"), "9999999999000-0000"));
        assertThat(chA.next("ACK").get("results").get(0).get("scanResult").asString()).isEqualTo("ACCEPTED");
        chB.send(push(b, 4, "SCAN", scan3.formatted(early, "ACCEPTED"), "0000000001000-0000"));
        assertThat(chB.next("ACK").get("results").get(0).get("scanResult").asString()).isEqualTo("ACCEPTED");
        assertThat(jdbc.queryForObject("SELECT result FROM sales.entry_scan WHERE id = ?", String.class, late)).isEqualTo("DUPLICATE_ENTRY");
        assertThat(jdbc.queryForObject("SELECT redeemed_by_terminal_id FROM sales.ticket WHERE id = ?", UUID.class, ticket3)).isEqualTo(b.id);
    }

    HttpResponse<String> setTarget(String versionJson) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base() + "/sales/admin/releases/target"))
                .header("Authorization", "Bearer " + adminToken()).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("{\"version\":" + versionJson + "}")).build(), HttpResponse.BodyHandlers.ofString());
    }

    // ── tills ────────────────────────────────────────────────────────────

    class Till {
        final UUID id = UUID.randomUUID();
        final KeyPair keys = ecKeys();
        String certPem;
        int deviceNo;

        Channel connect() throws Exception {
            Channel ch = new Channel();
            ch.ws = http.newWebSocketBuilder()
                    .header("X-Client-Verify", "SUCCESS")
                    .header("X-Client-Cert", URLEncoder.encode(certPem, StandardCharsets.US_ASCII).replace("+", "%20"))
                    .buildAsync(URI.create("ws://localhost:" + port + "/edge/v1/ws"), ch).get(5, TimeUnit.SECONDS);
            ch.send("{\"t\":\"HELLO\",\"p\":1,\"appVersion\":\"test\",\"feedCursor\":0}");
            return ch;
        }

        /** Connected and kept: not refused at the door, nor sent away right after. */
        boolean tryConnect() {
            try {
                Channel ch = connect();
                try {
                    ch.closed.get(1, TimeUnit.SECONDS);
                    return false;
                } catch (java.util.concurrent.TimeoutException stillOpen) {
                    ch.ws.sendClose(1000, "");
                    return true;
                }
            } catch (Exception e) {
                return false;
            }
        }
    }

    Till enroll(String label) throws Exception {
        Till t = new Till();
        HttpResponse<String> res = enrollRequest(t.id, createCode(label), t.keys);
        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
        JsonNode body = JSON.readTree(res.body());
        t.certPem = body.get("certificatePem").asString();
        t.deviceNo = body.get("deviceNo").asInt();
        return t;
    }

    static class Channel implements WebSocket.Listener {
        WebSocket ws;
        final LinkedBlockingQueue<JsonNode> frames = new LinkedBlockingQueue<>();
        final CompletableFuture<Integer> closed = new CompletableFuture<>();
        private final StringBuilder partial = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                frames.add(JSON.readTree(partial.toString()));
                partial.setLength(0);
            }
            w.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket w, int status, String reason) {
            closed.complete(status);
            return null;
        }

        void send(String text) {
            ws.sendText(text, true).join();
        }

        /** The next frame of this type (others are skipped). */
        JsonNode next(String type) throws InterruptedException {
            long until = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (System.nanoTime() < until) {
                JsonNode f = frames.poll(200, TimeUnit.MILLISECONDS);
                if (f != null && f.get("t").asString().equals(type)) return f;
            }
            throw new AssertionError("No " + type + " frame received");
        }
    }

    String push(Till till, long seq, String type, String payload) throws Exception {
        return push(till, seq, type, payload, String.format("%013d-0000", System.currentTimeMillis()));
    }

    String push(Till till, long seq, String type, String payload, String hlc) throws Exception {
        String signed = String.join("\u001f", till.id.toString(), Long.toString(seq), type, hlc, cashier.toString(), payload);
        return JSON.writeValueAsString(Map.of("t", "PUSH", "batchId", "b" + seq, "records", List.of(Map.of(
                "origin", till.id.toString(), "seq", seq, "type", type, "hlc", hlc, "actorUserId", cashier.toString(),
                "payload", payload, "sig", sign(till.keys, signed)))));
    }

    String saleEntry(UUID sale, UUID ticket) {
        return """
                {"idempotencyKey":"%s","paymentMethod":"CASH","createdAtClient":"%s",
                 "lines":[{"ticketTypeId":"%s","quantity":1,"unitPrice":2000}],
                 "tickets":[{"id":"%s","ticketTypeId":"%s","ticketNumber":"GATE-T-%s-0-0","qrSignature":"q"}]}"""
                .formatted(sale, Instant.now(), ticketType, ticket, ticketType, sale.toString().substring(0, 8)).replace("\n", "");
    }

    String createCode(String label) throws Exception {
        return createCode(label, gate);
    }

    String createCode(String label, UUID forGate) throws Exception {
        HttpResponse<String> res = http.send(HttpRequest.newBuilder(URI.create(base() + "/sales/admin/devices/enrollment-codes"))
                .header("Authorization", "Bearer " + adminToken()).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"gateId\":\"" + forGate + "\",\"label\":\"" + label + "\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
        return JSON.readTree(res.body()).get("code").asString();
    }

    HttpResponse<String> enrollRequest(UUID deviceId, String code, KeyPair keys) throws Exception {
        var csr = new JcaPKCS10CertificationRequestBuilder(new X500Name("CN=" + deviceId), keys.getPublic())
                .build(new JcaContentSignerBuilder("SHA256withECDSA").build(keys.getPrivate()));
        String body = JSON.writeValueAsString(Map.of("deviceId", deviceId.toString(), "code", code,
                "csrPem", pem("CERTIFICATE REQUEST", csr.getEncoded()), "os", "test", "appVersion", "0.0.1"));
        // Each test till from its own address: the per-address enrollment limit is not what these tests are about.
        return http.send(HttpRequest.newBuilder(URI.create(base() + "/sales/enroll/v1")).header("Content-Type", "application/json")
                .header("X-Real-IP", "10.9." + (deviceId.hashCode() & 0xff) + "." + ((deviceId.hashCode() >> 8) & 0xff))
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    String adminToken() {
        return Jwts.builder().subject("admin").claim("userId", UUID.randomUUID().toString()).claim("role", "SUPER_ADMIN")
                .claim("fullName", "Admin").claim("establishmentId", establishment.toString())
                .expiration(new Date(System.currentTimeMillis() + 600_000))
                .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8))).compact();
    }

    String base() {
        return "http://localhost:" + port;
    }

    // ── crypto helpers ───────────────────────────────────────────────────

    static KeyPair ecKeys() {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec("secp256r1"));
            return g.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static String sign(KeyPair keys, String text) throws Exception {
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(keys.getPrivate());
        s.update(text.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(s.sign());
    }

    static X509Certificate caCert(String subject, KeyPair subjectKeys, String issuer, KeyPair issuerKeys) throws Exception {
        var b = new JcaX509v3CertificateBuilder(new X500Name(issuer), BigInteger.valueOf(System.nanoTime()),
                new Date(System.currentTimeMillis() - 60_000), new Date(System.currentTimeMillis() + 86_400_000L),
                new X500Name(subject), subjectKeys.getPublic());
        b.addExtension(Extension.basicConstraints, true, new BasicConstraints(true));
        b.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.keyCertSign | KeyUsage.cRLSign));
        return new JcaX509CertificateConverter().getCertificate(b.build(new JcaContentSignerBuilder("SHA256withECDSA").build(issuerKeys.getPrivate())));
    }

    static String pem(String type, byte[] der) {
        return "-----BEGIN " + type + "-----\n" + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(der) + "\n-----END " + type + "-----\n";
    }
}
