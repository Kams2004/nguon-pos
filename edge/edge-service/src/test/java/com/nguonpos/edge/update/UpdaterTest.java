package com.nguonpos.edge.update;

import com.nguonpos.edge.EdgeProperties;
import com.nguonpos.edge.core.Activity;
import com.nguonpos.edge.core.LiveEvents;
import com.nguonpos.edge.core.Meta;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpdaterTest {

    @TempDir
    Path dir;

    private HttpServer server;
    private byte[] served = "the 0.2.0 installer".getBytes(StandardCharsets.UTF_8);
    private volatile int stallAfter = -1;
    private volatile int rangeRequests;
    private PrivateKey releaseKey;
    private Path publicKeyFile;
    private final List<String> installs = new ArrayList<>();
    private final JsonMapper json = JsonMapper.builder().build();
    private Meta meta;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/releases/", ex -> {
            // Like nginx: honours "Range: bytes=N-"; can stall after some bytes, like a dropped venue network.
            String range = ex.getRequestHeaders().getFirst("Range");
            int from = range != null && range.startsWith("bytes=") ? Integer.parseInt(range.substring(6, range.indexOf('-'))) : 0;
            if (from > 0) rangeRequests++;
            ex.sendResponseHeaders(from > 0 ? 206 : 200, served.length - from);
            int stall = stallAfter;
            if (stall > from && stall < served.length) {
                ex.getResponseBody().write(served, from, stall - from);
                ex.getResponseBody().flush();
                try {
                    Thread.sleep(3_000); // the client's read times out long before
                } catch (InterruptedException ignored) {
                    // stopping
                }
                ex.close();
                return;
            }
            ex.getResponseBody().write(served, from, served.length - from);
            ex.close();
        });
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool()); // a stalled response must not block the next one
        server.start();
        KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        releaseKey = kp.getPrivate();
        publicKeyFile = dir.resolve("release.pub");
        Files.writeString(publicKeyFile, "-----BEGIN PUBLIC KEY-----\n" + Base64.getEncoder().encodeToString(kp.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----\n");
        var ds = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE meta (k TEXT PRIMARY KEY, v TEXT NOT NULL)");
        meta = new Meta(jdbc);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    /** How long the till has been unused, in these tests. */
    private java.time.Duration idle = java.time.Duration.ZERO;

    private Updater updater(String installed, long quietMinutes) throws Exception {
        var props = new EdgeProperties(dir.resolve("data"), "http://127.0.0.1:" + server.getAddress().getPort(), "file", List.of(), 0, null, null, 0, 0, List.of());
        Installer fake = new Installer() {
            @Override
            public String fileName(String version) {
                return "nguon-pos_" + version + "_amd64.deb";
            }

            @Override
            public void install(Path file, String version, String sha256, String signature) throws IOException {
                byte[] content = Files.readAllBytes(file);
                installs.add(version + "|" + sha256 + "|" + (content.length < 100 ? new String(content, StandardCharsets.UTF_8) : content.length + " bytes"));
            }
        };
        Activity activity = new Activity() {
            @Override
            public java.time.Duration idleFor() {
                return idle;
            }
        };
        Updater u = new Updater(props, meta, json, new ReleaseSignature(publicKeyFile.toString()), fake, activity, new LiveEvents(json),
                null, quietMinutes, installed, AppVersion.LINUX_DEB);
        u.executor = Runnable::run; // inline in tests: each check is done when receive()/tick() returns
        return u;
    }

    private String sign(String version, String platform, String sha) throws Exception {
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(releaseKey);
        s.update(ReleaseSignature.message(version, platform, sha));
        return Base64.getEncoder().encodeToString(s.sign());
    }

    private static String sha(byte[] b) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    }

    private Map<String, Object> releaseFrame(String version, String sha, String signature) {
        return Map.of("t", "RELEASE", "release", Map.of("version", version, "notes", "",
                "files", List.of(Map.of("platform", AppVersion.LINUX_DEB, "url", "/releases/" + version + "/nguon-pos_" + version + "_amd64.deb",
                        "sha256", sha, "signature", signature, "size", served.length))));
    }

    private void receive(Updater u, Map<String, Object> frame) {
        u.onRelease(json.readTree(json.writeValueAsString(frame)));
    }

    @Test
    void aSignedNewerReleaseIsDownloadedCheckedAndInstalled() throws Exception {
        Updater u = updater("0.1.0", 0);
        String sha = sha(served);
        receive(u, releaseFrame("0.2.0", sha, sign("0.2.0", AppVersion.LINUX_DEB, sha)));
        assertEquals(List.of("0.2.0|" + sha + "|the 0.2.0 installer"), installs);
        assertEquals("INSTALLING", u.status().get("state"));
        u.tick(); // asked once; not again until the retry delay
        assertEquals(1, installs.size());
    }

    @Test
    void aStalledDownloadFailsFastThenResumesWhereItStopped() throws Exception {
        served = new byte[200_000];
        new java.util.Random(7).nextBytes(served);
        stallAfter = 120_000; // the connection stops sending after 120 kB
        Updater u = updater("0.1.0", 0);
        u.readTimeoutMs = 300;
        String sha = sha(served);
        Map<String, Object> frame = releaseFrame("0.2.0", sha, sign("0.2.0", AppVersion.LINUX_DEB, sha));

        long t0 = System.nanoTime();
        receive(u, frame);
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 2_500, "a stalled download must fail fast, not hang the updater");
        assertEquals("FAILED", u.status().get("state"));
        assertTrue(installs.isEmpty());
        long kept = Files.size(dir.resolve("data/updates/nguon-pos_0.2.0_amd64.deb.part"));
        assertTrue(kept >= 120_000 && kept < 200_000, "the partial download is kept: " + kept);

        stallAfter = -1; // the network is back
        receive(u, frame);
        assertEquals(1, rangeRequests, "resumed from the partial file, not downloaded again");
        assertEquals(1, installs.size());
        assertEquals("INSTALLING", u.status().get("state"));
    }

    @Test
    void aFileThatDoesNotMatchItsSignedHashIsRefused() throws Exception {
        Updater u = updater("0.1.0", 0);
        String sha = sha(served);
        String sig = sign("0.2.0", AppVersion.LINUX_DEB, sha);
        served = "a tampered installer".getBytes(StandardCharsets.UTF_8);
        receive(u, releaseFrame("0.2.0", sha, sig));
        assertTrue(installs.isEmpty());
        assertEquals("FAILED", u.status().get("state"));
        assertFalse(Files.exists(dir.resolve("data/updates/nguon-pos_0.2.0_amd64.deb")));
    }

    @Test
    void aSignatureForAnotherPlatformOrVersionIsRefused() throws Exception {
        Updater u = updater("0.1.0", 0);
        String sha = sha(served);
        receive(u, releaseFrame("0.2.0", sha, sign("0.2.0", AppVersion.WINDOWS_NSIS, sha)));
        receive(u, releaseFrame("0.2.0", sha, sign("0.3.0", AppVersion.LINUX_DEB, sha)));
        assertTrue(installs.isEmpty());
        assertEquals("Release signature invalid", u.status().get("error"));
    }

    @Test
    void anOlderOrSameVersionIsNeverInstalled() throws Exception {
        Updater u = updater("0.2.0", 0);
        String sha = sha(served);
        receive(u, releaseFrame("0.2.0", sha, sign("0.2.0", AppVersion.LINUX_DEB, sha)));
        receive(u, releaseFrame("0.1.9", sha, sign("0.1.9", AppVersion.LINUX_DEB, sha)));
        assertTrue(installs.isEmpty());
        assertEquals("UP_TO_DATE", u.status().get("state"));
    }

    @Test
    void aVersionThatWasRolledBackIsNotInstalledAgain() throws Exception {
        Updater u = updater("0.1.0", 0);
        Files.createDirectories(dir.resolve("data/updates"));
        Files.writeString(dir.resolve("data/updates/last-result"), "2026-11-11T10:00:00Z ROLLED_BACK 0.2.0 did not start; back to 0.1.0\n");
        String sha = sha(served);
        receive(u, releaseFrame("0.2.0", sha, sign("0.2.0", AppVersion.LINUX_DEB, sha)));
        assertTrue(installs.isEmpty());
        assertEquals("FAILED", u.status().get("state"));
    }

    @Test
    void itWaitsUntilTheTillIsQuietAndNothingHappensWhenFrozen() throws Exception {
        Updater u = updater("0.1.0", 15);
        String sha = sha(served);
        receive(u, releaseFrame("0.2.0", sha, sign("0.2.0", AppVersion.LINUX_DEB, sha)));
        assertEquals("READY", u.status().get("state")); // downloaded, the till was just used
        assertTrue(installs.isEmpty());
        receive(u, Map.of("t", "RELEASE", "frozen", true));
        assertEquals("UP_TO_DATE", u.status().get("state"));
        assertTrue(installs.isEmpty());
    }

    @Test
    void aReleaseIsDownloadedOffTheCallersThreadSoTheLiveChannelKeepsGoing() throws Exception {
        Updater u = updater("0.1.0", 15);
        java.util.List<Runnable> handedOff = new java.util.ArrayList<>();
        u.executor = handedOff::add; // the updater's own thread, held back here
        String sha = sha(served);
        long before = System.nanoTime();
        receive(u, releaseFrame("0.2.0", sha, sign("0.2.0", AppVersion.LINUX_DEB, sha)));
        receive(u, releaseFrame("0.2.0", sha, sign("0.2.0", AppVersion.LINUX_DEB, sha)));
        // The channel's call returned at once, nothing downloaded on its thread, one check queued.
        assertTrue(System.nanoTime() - before < 1_000_000_000L);
        assertEquals(1, handedOff.size());
        assertEquals("UP_TO_DATE", u.status().get("state"));
        handedOff.getFirst().run();
        assertEquals("READY", u.status().get("state")); // downloaded on the updater's thread
    }

    @Test
    void itInstallsSoonOnceNobodyIsSignedInButNeverUnderSomeonesHands() throws Exception {
        Updater u = updater("0.1.0", 15);
        int[] signedIn = {1};
        u.signedIn = () -> signedIn[0];
        String sha = sha(served);
        idle = java.time.Duration.ofMinutes(3);
        receive(u, releaseFrame("0.2.0", sha, sign("0.2.0", AppVersion.LINUX_DEB, sha)));
        assertEquals("READY", u.status().get("state")); // a cashier is signed in: wait
        assertTrue(installs.isEmpty());

        signedIn[0] = 0;
        idle = java.time.Duration.ofSeconds(30);
        u.tick();
        assertTrue(installs.isEmpty()); // just signed out: a moment more

        idle = java.time.Duration.ofMinutes(2).plusSeconds(1);
        u.tick();
        assertEquals(1, installs.size()); // nobody for two minutes: installed
    }
}
