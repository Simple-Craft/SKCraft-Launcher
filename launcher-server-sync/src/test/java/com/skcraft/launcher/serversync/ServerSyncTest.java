/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.serversync;

import com.skcraft.launcher.builder.PackageBuilder;
import com.skcraft.launcher.testutil.RangeHttpServer;
import com.skcraft.launcher.testutil.TestFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Syncs a server folder from server manifests built by the real package builder
 * and served over HTTP.
 */
class ServerSyncTest {

    @TempDir File temp;

    private File project;
    private File src;
    private File cdn;
    private File serverDir;
    private RangeHttpServer http;

    @BeforeEach
    void setUp() throws IOException {
        project = new File(temp, "project");
        src = new File(project, "src");
        cdn = new File(temp, "cdn");
        serverDir = new File(temp, "server");
        cdn.mkdirs();

        TestFiles.write(new File(project, "modpack.json"),
                "{\"name\":\"scenario\",\"title\":\"Scenario Pack\",\"gameVersion\":\"1.20.1\"}".getBytes("UTF-8"));

        http = new RangeHttpServer(cdn);
    }

    @AfterEach
    void tearDown() {
        http.close();
    }

    private void put(String path, byte[] data) throws IOException {
        TestFiles.write(new File(src, path), data);
    }

    private void put(String path, String text) throws IOException {
        put(path, text.getBytes("UTF-8"));
    }

    private void writeVersion1() throws IOException {
        Random r = new Random(11);
        for (int i = 0; i < 8; i++) {
            put("mods/mod-" + i + ".jar", TestFiles.randomBytes(r, 4000 + r.nextInt(8000)));
            put("config/mod-" + i + ".cfg", "setting=" + i + "\n");
        }
        put("mods/_CLIENT/minimap.jar", TestFiles.randomBytes(r, 9000));
        put("mods/_SERVER/perf.jar", TestFiles.randomBytes(r, 7000));
        put("_CLIENT/options.txt", "fov:90\n");
        put("_SERVER/server.properties", "motd=A new server\n");
    }

    private void publish(String version) throws Exception {
        PackageBuilder.build(new String[]{
                "--version", version,
                "--side", "server",
                "--manifest-dest", new File(cdn, "scenario-server.json").getAbsolutePath(),
                "-i", project.getAbsolutePath(),
                "-o", cdn.getAbsolutePath()});
    }

    private ServerSync newSync() throws IOException {
        ServerSync sync = new ServerSync(http.url("scenario-server.json"), serverDir);
        sync.setRetryDelay(10);
        return sync;
    }

    private File onServer(String path) {
        return new File(serverDir, path);
    }

    private String text(String path) throws IOException {
        return new String(TestFiles.read(onServer(path)), "UTF-8");
    }

    /** The files in the server folder, without the sync tool's own folder. */
    private Map<String, String> serverTree() throws IOException {
        Map<String, String> hashes = new TreeMap<String, String>();
        collect(serverDir, "", hashes);
        return hashes;
    }

    private static void collect(File dir, String prefix, Map<String, String> hashes) throws IOException {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.isDirectory()) {
                if (prefix.isEmpty() && file.getName().equals(ServerSync.STATE_DIRNAME)) continue;
                collect(file, prefix + file.getName() + "/", hashes);
            } else {
                hashes.put(prefix + file.getName(), TestFiles.sha1(file));
            }
        }
    }

    private Map<String, String> expectedServerTree() throws IOException {
        Map<String, String> expected = new TreeMap<String, String>();
        File[] mods = new File(src, "mods").listFiles(File::isFile);
        for (File mod : mods) {
            expected.put("mods/" + mod.getName(), TestFiles.sha1(mod));
        }
        for (File config : new File(src, "config").listFiles(File::isFile)) {
            expected.put("config/" + config.getName(), TestFiles.sha1(config));
        }
        expected.put("mods/perf.jar", TestFiles.sha1(new File(src, "mods/_SERVER/perf.jar")));
        expected.put("server.properties", TestFiles.sha1(new File(src, "_SERVER/server.properties")));
        return expected;
    }

    @Test
    void firstSyncInstallsTheServerFiles() throws Exception {
        writeVersion1();
        publish("1");

        assertFalse(newSync().hasPreviousSync());
        ServerSync.Result result = newSync().sync();

        assertEquals(expectedServerTree(), serverTree());
        assertFalse(onServer("mods/minimap.jar").exists(), "client-only mods stay off the server");
        assertEquals("scenario", result.getName());
        assertEquals("1", result.getVersion());
        assertEquals(18, result.getInstalled().size());
        assertEquals(18, result.getFileCount());
        assertTrue(newSync().hasPreviousSync());
        assertFalse(new File(serverDir, ".packsync/temp").exists(), "downloads are cleaned up");
    }

    @Test
    void secondSyncWithNothingNewOnlyReadsTheManifest() throws Exception {
        writeVersion1();
        publish("1");
        newSync().sync();
        http.clearRequests();

        ServerSync.Result result = newSync().sync();

        assertTrue(result.getInstalled().isEmpty());
        assertTrue(result.getRemoved().isEmpty());
        assertEquals(1, http.getRequests().size(), http.getRequests().toString());
        assertEquals(expectedServerTree(), serverTree());
    }

    @Test
    void updateInstallsChangesAndDeletesWhatThePackDropped() throws Exception {
        writeVersion1();
        publish("1");
        newSync().sync();

        put("mods/mod-2.jar", TestFiles.randomBytes(new Random(99), 5000));   // updated
        put("mods/new-mod.jar", TestFiles.randomBytes(new Random(98), 5000)); // added
        assertTrue(new File(src, "mods/mod-5.jar").delete());                 // removed
        assertTrue(new File(src, "config/mod-5.cfg").delete());
        publish("2");

        ServerSync.Result result = newSync().sync();

        assertEquals("2", result.getVersion());
        assertEquals(new java.util.TreeSet<String>(Arrays.asList("mods/mod-2.jar", "mods/new-mod.jar")),
                result.getInstalled());
        assertEquals(new java.util.TreeSet<String>(Arrays.asList("mods/mod-5.jar", "config/mod-5.cfg")),
                result.getRemoved());
        assertEquals(expectedServerTree(), serverTree());
    }

    @Test
    void whatTheOwnerChangedIsKept() throws Exception {
        writeVersion1();
        publish("1");
        newSync().sync();

        // The owner sets the server up
        TestFiles.write(onServer("server.properties"), "motd=Our server\n".getBytes("UTF-8"));
        TestFiles.write(onServer("config/mod-1.cfg"), "tuned by the owner\n".getBytes("UTF-8"));
        TestFiles.write(onServer("world/level.dat"), "world".getBytes("UTF-8"));
        TestFiles.write(onServer("mods/owner-added.jar"), "mine".getBytes("UTF-8"));
        TestFiles.write(onServer("eula.txt"), "eula=true\n".getBytes("UTF-8"));

        // A restart with no new version must not undo any of it
        newSync().sync();
        assertEquals("tuned by the owner\n", text("config/mod-1.cfg"));
        assertEquals("motd=Our server\n", text("server.properties"));

        // Nor a new version that doesn't touch those files
        put("_SERVER/server.properties", "motd=A newer default\n");
        put("config/mod-2.cfg", "changed by the pack\n");
        publish("2");
        newSync().sync();

        assertEquals("tuned by the owner\n", text("config/mod-1.cfg"));
        assertEquals("motd=Our server\n", text("server.properties"), "server.properties is the owner's");
        assertEquals("changed by the pack\n", text("config/mod-2.cfg"));
        assertEquals("world", text("world/level.dat"));
        assertEquals("mine", text("mods/owner-added.jar"));
        assertEquals("eula=true\n", text("eula.txt"));

        // When the pack changes a config, the pack's version wins
        put("config/mod-1.cfg", "changed by the pack too\n");
        publish("3");
        newSync().sync();
        assertEquals("changed by the pack too\n", text("config/mod-1.cfg"));
    }

    @Test
    void deletedFileComesBack() throws Exception {
        writeVersion1();
        publish("1");
        newSync().sync();

        assertTrue(onServer("mods/mod-3.jar").delete());
        ServerSync.Result result = newSync().sync();

        assertEquals(Collections.singleton("mods/mod-3.jar"), result.getInstalled());
        assertEquals(expectedServerTree(), serverTree());
    }

    @Test
    void failedDownloadChangesNothingAndTheServerCanStillStart() throws Exception {
        writeVersion1();
        publish("1");
        assertEquals(0, ServerSync.run(newSync(), false));
        Map<String, String> before = serverTree();

        put("mods/mod-2.jar", TestFiles.randomBytes(new Random(99), 5000));
        assertTrue(new File(src, "mods/mod-5.jar").delete());
        publish("2");
        // The new pack file never made it to the CDN
        File[] packs = new File(cdn, "packs").listFiles((dir, name) -> name.startsWith("scenario-server-2"));
        assertEquals(1, packs.length);
        File hidden = new File(temp, "hidden.pack");
        assertTrue(packs[0].renameTo(hidden));

        ServerSync failing = newSync();
        assertEquals(0, ServerSync.run(failing, false), "the server starts with the files of the last update");
        assertFalse(failing.isApplying());
        assertEquals(before, serverTree(), "a failed download must not change the server");
        assertEquals(1, ServerSync.run(newSync(), true), "--strict fails instead");

        // Once the pack file is there, the update goes through
        assertTrue(hidden.renameTo(packs[0]));
        assertEquals(0, ServerSync.run(newSync(), false));
        assertEquals(expectedServerTree(), serverTree());
    }

    @Test
    void firstSyncThatFailsStopsTheServerFromStarting() throws Exception {
        // Nothing is published yet, so the manifest is a 404
        assertEquals(1, ServerSync.run(newSync(), false));
        assertFalse(onServer("mods").exists());
    }

    @Test
    void pruneMovesFilesThatAreNotFromThePackToABackup() throws Exception {
        writeVersion1();
        publish("1");

        // A server that was set up by hand, with an old version of a mod and a client mod
        TestFiles.write(onServer("mods/mod-1-old.jar"), "old".getBytes("UTF-8"));
        TestFiles.write(onServer("mods/minimap.jar"), "client".getBytes("UTF-8"));
        TestFiles.write(onServer("mods/disabled/keep.jar"), "folder".getBytes("UTF-8"));
        TestFiles.write(onServer("config/owner.cfg"), "owner".getBytes("UTF-8"));
        TestFiles.write(onServer("world/level.dat"), "world".getBytes("UTF-8"));

        ServerSync sync = newSync();
        sync.setPruneDirs(Collections.singletonList("mods"));
        ServerSync.Result result = sync.sync();

        assertEquals(new java.util.TreeSet<String>(Arrays.asList("mods/mod-1-old.jar", "mods/minimap.jar")),
                result.getPruned());
        assertFalse(onServer("mods/mod-1-old.jar").exists());
        assertFalse(onServer("mods/minimap.jar").exists());
        assertEquals("old", new String(TestFiles.read(new File(result.getBackupDir(), "mods/mod-1-old.jar")), "UTF-8"));
        assertEquals("client", new String(TestFiles.read(new File(result.getBackupDir(), "mods/minimap.jar")), "UTF-8"));

        // Only files directly in the pruned folder are moved
        assertEquals("folder", text("mods/disabled/keep.jar"));
        assertEquals("owner", text("config/owner.cfg"));
        assertEquals("world", text("world/level.dat"));
        assertTrue(onServer("mods/mod-1.jar").isFile());
        assertTrue(onServer("mods/perf.jar").isFile());
    }

    @Test
    void theServerFolderItselfCannotBePruned() throws Exception {
        writeVersion1();
        publish("1");
        TestFiles.write(onServer("server.jar"), "server".getBytes("UTF-8"));

        for (String name : Arrays.asList(".", "", "/", "../other", "mods/../..")) {
            ServerSync sync = newSync();
            sync.setPruneDirs(Collections.singletonList(name));
            sync.setDryRun(true);
            assertThrows(IOException.class, sync::sync, "pruning '" + name + "'");
        }
        assertEquals("server", text("server.jar"));
    }

    @Test
    void dryRunChangesNothing() throws Exception {
        writeVersion1();
        publish("1");
        newSync().sync();
        TestFiles.write(onServer("mods/stray.jar"), "stray".getBytes("UTF-8"));
        Map<String, String> before = serverTree();
        long stateBefore = new File(serverDir, ".packsync/install_log.json").lastModified();

        put("mods/mod-2.jar", TestFiles.randomBytes(new Random(99), 5000));
        assertTrue(new File(src, "mods/mod-5.jar").delete());
        publish("2");

        ServerSync sync = newSync();
        sync.setDryRun(true);
        sync.setPruneDirs(Collections.singletonList("mods"));
        ServerSync.Result result = sync.sync();

        assertTrue(result.isDryRun());
        assertEquals(Collections.singleton("mods/mod-2.jar"), result.getInstalled());
        assertEquals(Collections.singleton("mods/mod-5.jar"), result.getRemoved());
        assertEquals(Collections.singleton("mods/stray.jar"), result.getPruned());
        assertEquals(before, serverTree());
        assertEquals(stateBefore, new File(serverDir, ".packsync/install_log.json").lastModified());

        // The real run then does what the dry run said
        ServerSync real = newSync();
        real.setPruneDirs(Collections.singletonList("mods"));
        ServerSync.Result applied = real.sync();
        assertEquals(result.getInstalled(), applied.getInstalled());
        assertEquals(result.getRemoved(), applied.getRemoved());
        assertEquals(result.getPruned(), applied.getPruned());
    }

    @Test
    void manifestCannotWriteOutsideTheServerFolder() throws Exception {
        TestFiles.write(new File(cdn, "scenario-server.json"), ("{\"minimumVersion\":4,\"name\":\"evil\"," +
                "\"version\":\"1\",\"objectsLocation\":\"objects\",\"tasks\":[{\"type\":\"file\"," +
                "\"hash\":\"da39a3ee5e6b4b0d3255bfef95601890afd80709\",\"location\":\"da/39/x\"," +
                "\"to\":\"../outside.txt\",\"size\":0}]}").getBytes("UTF-8"));
        TestFiles.write(new File(cdn, "objects/da/39/x"), new byte[0]);

        IOException e = assertThrows(IOException.class, () -> newSync().sync());
        assertTrue(e.getMessage().contains("../outside.txt"), e.getMessage());
        assertFalse(new File(temp, "outside.txt").exists());
        assertEquals(1, ServerSync.run(newSync(), false));
    }

    @Test
    void manifestForPlayersIsRefused() throws Exception {
        writeVersion1();
        TestFiles.write(new File(project, "version.json"), "{\"id\":\"1.20.1\",\"libraries\":[]}".getBytes("UTF-8"));
        PackageBuilder.build(new String[]{
                "--version", "1",
                "--manifest-dest", new File(cdn, "scenario.json").getAbsolutePath(),
                "-i", project.getAbsolutePath(),
                "-o", cdn.getAbsolutePath()});

        ServerSync sync = new ServerSync(http.url("scenario.json"), serverDir);
        IOException e = assertThrows(IOException.class, sync::sync);
        assertTrue(e.getMessage().contains("players"), e.getMessage());
        assertFalse(onServer("mods").exists(), "no client mod reaches the server");
    }

    @Test
    void manifestOfANewerProtocolIsRefused() throws Exception {
        TestFiles.write(new File(cdn, "scenario-server.json"),
                "{\"minimumVersion\":99,\"name\":\"future\",\"version\":\"1\",\"tasks\":[]}".getBytes("UTF-8"));

        IOException e = assertThrows(IOException.class, () -> newSync().sync());
        assertTrue(e.getMessage().contains("newer version"), e.getMessage());
    }
}
