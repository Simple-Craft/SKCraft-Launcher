/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.skcraft.launcher.builder.packing.ObjectPacker;
import com.skcraft.launcher.builder.packing.PackResult;
import com.skcraft.launcher.model.modpack.Manifest;
import com.skcraft.launcher.testutil.RangeHttpServer;
import com.skcraft.launcher.testutil.TestFiles;
import com.skcraft.launcher.testutil.TestInstallRunner;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Builds real packages with {@link PackageBuilder}, serves them over HTTP and
 * installs and updates them the way the launcher does. Nothing here needs the
 * internet: there are no loaders and the version manifest is local.
 */
class PackedUpdateScenarioTest {

    @TempDir File temp;

    private final ObjectMapper mapper = new ObjectMapper();
    private File project;
    private File src;
    private File upload;
    private RangeHttpServer server;

    @BeforeEach
    void setUp() throws IOException {
        project = new File(temp, "project");
        src = new File(project, "src");
        upload = new File(temp, "_upload");
        upload.mkdirs();

        TestFiles.write(new File(project, "modpack.json"),
                "{\"name\":\"scenario\",\"title\":\"Scenario Pack\",\"gameVersion\":\"1.20.1\"}".getBytes("UTF-8"));
        TestFiles.write(new File(project, "version.json"),
                "{\"id\":\"1.20.1\",\"libraries\":[]}".getBytes("UTF-8"));

        server = new RangeHttpServer(upload);
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    private void put(String path, byte[] data) throws IOException {
        TestFiles.write(new File(src, path), data);
    }

    private void remove(String path) {
        assertTrue(new File(src, path).delete(), "could not delete " + path);
    }

    private PackResult build(String version, String... extraArgs) throws Exception {
        List<String> args = new ArrayList<String>(Arrays.asList(
                "--version", version,
                "--manifest-dest", new File(upload, "scenario.json").getAbsolutePath(),
                "-i", project.getAbsolutePath(),
                "-o", upload.getAbsolutePath()));
        args.addAll(Arrays.asList(extraArgs));
        return PackageBuilder.build(args.toArray(new String[0]));
    }

    private TestInstallRunner newInstance(String name) {
        return new TestInstallRunner(new File(temp, "instances/" + name + "/minecraft"),
                new File(temp, "launcher-" + name + "/temp/install"));
    }

    private void install(TestInstallRunner instance) throws Exception {
        Manifest manifest = instance.readManifest(new File(upload, "scenario.json"), server.url("scenario.json"));
        instance.install(manifest);
    }

    /** Check the instance holds exactly the files in src/. */
    private void assertInstanceMatchesSource(TestInstallRunner instance) throws IOException {
        Map<String, String> expected = hashTree(src);
        Map<String, String> actual = hashTree(instance.getContentDir());
        assertEquals(expected, actual);
    }

    private static Map<String, String> hashTree(File dir) throws IOException {
        Map<String, String> hashes = new TreeMap<String, String>();
        collect(dir, "", hashes);
        return hashes;
    }

    private static void collect(File dir, String prefix, Map<String, String> hashes) throws IOException {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.isDirectory()) {
                collect(file, prefix + file.getName() + "/", hashes);
            } else {
                hashes.put(prefix + file.getName(), TestFiles.sha1(file));
            }
        }
    }

    private void writeVersion1() throws IOException {
        Random r = new Random(100);
        for (int i = 0; i < 40; i++) {
            put("mods/mod-" + i + ".jar", TestFiles.randomBytes(r, 2000 + r.nextInt(40000)));
        }
        for (int i = 0; i < 40; i++) {
            put("config/mod-" + i + ".cfg", TestFiles.text(r, 100 + r.nextInt(3000)));
        }
        put("config/empty.cfg", new byte[0]);
        put("config/dup-a.cfg", "same\n".getBytes("UTF-8"));
        put("config/dup-b.cfg", "same\n".getBytes("UTF-8"));
        // A big mod (bigger than the planner's gap limit) that later versions replace
        put("mods/mod-3.jar", TestFiles.randomBytes(r, 600_000));
    }

    private void writeVersion2() throws IOException {
        Random r = new Random(200);
        put("mods/mod-3.jar", TestFiles.randomBytes(r, 30000));      // updated mod
        put("mods/mod-new.jar", TestFiles.randomBytes(r, 12000));    // new mod
        remove("mods/mod-7.jar");                                    // removed mod
        put("config/mod-3.cfg", TestFiles.text(r, 900));             // changed config
    }

    private void writeVersion3() throws IOException {
        Random r = new Random(300);
        put("mods/mod-3.jar", TestFiles.randomBytes(r, 31000));      // updated again
        put("mods/mod-v3.jar", TestFiles.randomBytes(r, 8000));
        remove("config/mod-10.cfg");
    }

    @Test
    void builderWritesAPackedManifest() throws Exception {
        writeVersion1();
        PackResult result = build("1");

        assertNotNull(result.getPackFile());
        assertFalse(new File(upload, "objects").exists(), "loose objects must not be written by default");
        assertTrue(new File(upload, "packs/" + ObjectPacker.INDEX_FILENAME).isFile());

        JsonNode manifest = mapper.readTree(new File(upload, "scenario.json"));
        assertEquals(Manifest.MIN_PROTOCOL_VERSION, manifest.get("minimumVersion").asInt());
        assertEquals(4, manifest.get("minimumVersion").asInt());
        assertEquals("packs", manifest.get("packsLocation").asText());
        assertEquals(result.getObjectCount(), manifest.get("objectIndex").size());
        // Every file task's object is in the index
        for (JsonNode task : manifest.get("tasks")) {
            assertTrue(manifest.get("objectIndex").has(task.get("hash").asText()), task.toString());
        }
        // The staging directory used for loose objects is cleaned up
        assertEquals(1, upload.list((dir, name) -> name.endsWith(".json")).length);
    }

    @Test
    void freshInstallOfFirstVersion() throws Exception {
        writeVersion1();
        build("1");

        TestInstallRunner instance = newInstance("fresh");
        install(instance);

        assertInstanceMatchesSource(instance);
        // A fresh install takes a single range request against a single pack
        assertEquals(1, server.getRequests().size(), server.getRequests().toString());
        assertNotNull(server.getRequests().get(0).range);
    }

    @Test
    void updatesFetchOnlyWhatChanged() throws Exception {
        writeVersion1();
        build("1");
        TestInstallRunner instance = newInstance("player");
        install(instance);

        // The player changes a user-editable file the pack doesn't touch in v2
        File edited = new File(instance.getContentDir(), "config/mod-20.cfg");

        writeVersion2();
        PackResult v2 = build("2");
        assertEquals(3, v2.getNewObjectCount(), "only the changed and new files should be packed");
        server.clearRequests();

        install(instance);

        assertInstanceMatchesSource(instance);
        assertFalse(new File(instance.getContentDir(), "mods/mod-7.jar").exists(), "removed mod must be deleted");
        List<RangeHttpServer.Request> requests = server.getRequests();
        assertFalse(requests.isEmpty());
        for (RangeHttpServer.Request request : requests) {
            assertTrue(request.path.endsWith(v2.getPackFile().getName()),
                    "an update should only read the new pack, got " + request);
        }
        assertTrue(edited.exists());
    }

    @Test
    void skippingAVersionWorks() throws Exception {
        writeVersion1();
        build("1");
        TestInstallRunner instance = newInstance("skipper");
        install(instance);

        writeVersion2();
        PackResult v2 = build("2");
        writeVersion3();
        PackResult v3 = build("3");
        server.clearRequests();

        install(instance); // straight from 1 to 3

        assertInstanceMatchesSource(instance);
        Set<String> packsRead = new HashSet<String>();
        for (RangeHttpServer.Request request : server.getRequests()) {
            packsRead.add(request.path.substring(request.path.lastIndexOf('/') + 1));
        }
        // mod-new.jar comes from the v2 pack, mod-v3.jar from the v3 pack; nothing from v1
        assertEquals(new HashSet<String>(Arrays.asList(v2.getPackFile().getName(), v3.getPackFile().getName())),
                packsRead);
    }

    @Test
    void freshInstallOfLaterVersionReadsAcrossPacks() throws Exception {
        writeVersion1();
        PackResult v1 = build("1");
        writeVersion2();
        build("2");
        writeVersion3();
        PackResult v3 = build("3");

        assertEquals(3, v3.getPacksUsed().size());
        TestInstallRunner instance = newInstance("late");
        install(instance);

        assertInstanceMatchesSource(instance);
        // Bytes of mod-3.jar's v1 and v2 versions are never downloaded
        long downloaded = 0;
        for (RangeHttpServer.Request request : server.getRequests()) {
            String[] range = request.range.substring("bytes=".length()).split("-");
            downloaded += Long.parseLong(range[1]) - Long.parseLong(range[0]) + 1;
        }
        long allPacks = 0;
        for (File pack : new File(upload, "packs").listFiles((d, n) -> n.endsWith(".pack"))) {
            allPacks += pack.length();
        }
        // The 600 KB v1 copy of mod-3.jar is a gap too big to download and throw away
        assertTrue(downloaded <= allPacks - 600_000,
                "a fresh install should skip superseded objects: downloaded " + downloaded + " of " + allPacks);
        assertTrue(v1.getPackFile().isFile());
    }

    @Test
    void secondRunWithNothingNewMakesNoRequests() throws Exception {
        writeVersion1();
        build("1");
        TestInstallRunner instance = newInstance("idle");
        install(instance);
        server.clearRequests();

        install(instance);

        assertTrue(server.getRequests().isEmpty(), server.getRequests().toString());
        assertInstanceMatchesSource(instance);
    }

    @Test
    void rebuildWithoutChangesNeedsNoNewPack() throws Exception {
        writeVersion1();
        build("1");
        PackResult again = build("1.0.1");

        assertNull(again.getPackFile());
        assertEquals(1, new File(upload, "packs").list((d, n) -> n.endsWith(".pack")).length);
    }

    @Test
    void repackGivesFreshInstallsASinglePack() throws Exception {
        writeVersion1();
        build("1");
        writeVersion2();
        build("2");
        writeVersion3();
        PackResult repacked = build("3", "--repack");

        assertEquals(Collections.singleton(repacked.getPackFile().getName()), repacked.getPacksUsed());

        TestInstallRunner instance = newInstance("repacked");
        install(instance);
        assertInstanceMatchesSource(instance);
        for (RangeHttpServer.Request request : server.getRequests()) {
            assertTrue(request.path.endsWith(repacked.getPackFile().getName()), request.toString());
        }
    }

    @Test
    void playersOnOlderVersionsCanUpdateAfterARepack() throws Exception {
        writeVersion1();
        build("1");
        TestInstallRunner instance = newInstance("old");
        install(instance);

        writeVersion2();
        build("2", "--repack");
        server.clearRequests();
        install(instance);

        assertInstanceMatchesSource(instance);
    }

    @Test
    void urlOverrideFilesStayExternal() throws Exception {
        writeVersion1();
        put("mods/external.jar", TestFiles.randomBytes(new Random(9), 500));
        // A .url.txt with no hash line is left alone by the scanner (no download)
        put("mods/external.jar.url.txt", "https://example.com/external.jar\n".getBytes("UTF-8"));

        build("1");

        JsonNode manifest = mapper.readTree(new File(upload, "scenario.json"));
        JsonNode externalTask = null;
        for (JsonNode task : manifest.get("tasks")) {
            if ("mods/external.jar".equals(task.get("to").asText())) {
                externalTask = task;
            }
        }
        assertNotNull(externalTask);
        assertEquals("https://example.com/external.jar", externalTask.get("location").asText());
        assertFalse(manifest.get("objectIndex").has(externalTask.get("hash").asText()));
    }

    @Test
    void looseObjectsModeStillWorks() throws Exception {
        writeVersion1();
        PackResult result = build("1", "--loose-objects");

        assertNull(result);
        assertTrue(new File(upload, "objects").isDirectory());
        assertFalse(new File(upload, "packs").exists());

        TestInstallRunner instance = newInstance("loose");
        install(instance);
        assertInstanceMatchesSource(instance);
        for (RangeHttpServer.Request request : server.getRequests()) {
            assertTrue(request.path.startsWith("/objects/"), request.toString());
            assertNull(request.range);
        }
    }

    // ---- Deletions on the player's side ----

    private File installed(TestInstallRunner instance, String path) {
        return new File(instance.getContentDir(), path);
    }

    @Test
    void removedFilesAreDeletedFromThePlayersInstance() throws Exception {
        writeVersion1();
        build("1");
        TestInstallRunner instance = newInstance("removal");
        install(instance);
        assertTrue(installed(instance, "mods/mod-7.jar").isFile());
        assertTrue(installed(instance, "config/mod-0.cfg").isFile());

        remove("mods/mod-7.jar");
        for (int i = 0; i < 40; i++) {
            remove("config/mod-" + i + ".cfg"); // a whole folder's worth of files
        }
        build("2");
        server.clearRequests();
        install(instance);

        assertFalse(installed(instance, "mods/mod-7.jar").exists());
        for (int i = 0; i < 40; i++) {
            assertFalse(installed(instance, "config/mod-" + i + ".cfg").exists(), "config/mod-" + i + ".cfg");
        }
        assertInstanceMatchesSource(instance);
        assertTrue(server.getRequests().isEmpty(), "deleting files needs no downloads: " + server.getRequests());
    }

    @Test
    void filesThePlayerCreatedAreNeverDeleted() throws Exception {
        writeVersion1();
        build("1");
        TestInstallRunner instance = newInstance("player-files");
        install(instance);

        TestFiles.write(installed(instance, "saves/world/level.dat"), "world".getBytes("UTF-8"));
        TestFiles.write(installed(instance, "screenshots/shot.png"), "png".getBytes("UTF-8"));
        TestFiles.write(installed(instance, "mods/player-added.jar"), "mine".getBytes("UTF-8"));

        writeVersion2();
        remove("config/mod-1.cfg");
        build("2");
        install(instance);

        assertTrue(installed(instance, "saves/world/level.dat").isFile());
        assertTrue(installed(instance, "screenshots/shot.png").isFile());
        assertTrue(installed(instance, "mods/player-added.jar").isFile());
        assertFalse(installed(instance, "config/mod-1.cfg").exists());
    }

    @Test
    void renamedFileLeavesNoCopyBehind() throws Exception {
        writeVersion1();
        build("1");
        TestInstallRunner instance = newInstance("rename");
        install(instance);
        byte[] content = TestFiles.read(new File(src, "mods/mod-5.jar"));

        assertTrue(new File(src, "mods/mod-5.jar").renameTo(new File(src, "mods/mod-5-renamed.jar")));
        PackResult v2 = build("2");
        install(instance);

        assertNull(v2.getPackFile(), "a rename needs no new pack data");
        assertFalse(installed(instance, "mods/mod-5.jar").exists());
        assertArrayEquals(content, TestFiles.read(installed(instance, "mods/mod-5-renamed.jar")));
        assertInstanceMatchesSource(instance);
    }

    @Test
    void removingOneOfTwoIdenticalFilesKeepsTheOther() throws Exception {
        writeVersion1();
        build("1");
        TestInstallRunner instance = newInstance("dups");
        install(instance);

        remove("config/dup-a.cfg");
        build("2");
        install(instance);

        assertFalse(installed(instance, "config/dup-a.cfg").exists());
        assertEquals("same\n", new String(TestFiles.read(installed(instance, "config/dup-b.cfg")), "UTF-8"));
        assertInstanceMatchesSource(instance);
    }

    @Test
    void deletionsFromSkippedVersionsAreApplied() throws Exception {
        writeVersion1();
        build("1");
        TestInstallRunner instance = newInstance("skip-deletes");
        install(instance);

        writeVersion2(); // removes mods/mod-7.jar
        build("2");
        writeVersion3(); // removes config/mod-10.cfg
        build("3");
        install(instance);

        assertFalse(installed(instance, "mods/mod-7.jar").exists());
        assertFalse(installed(instance, "config/mod-10.cfg").exists());
        assertInstanceMatchesSource(instance);
    }

    @Test
    void fileDeletedThenRestoredComesBack() throws Exception {
        writeVersion1();
        build("1");
        TestInstallRunner instance = newInstance("restore");
        install(instance);
        byte[] content = TestFiles.read(new File(src, "mods/mod-2.jar"));

        remove("mods/mod-2.jar");
        build("2");
        install(instance);
        assertFalse(installed(instance, "mods/mod-2.jar").exists());

        put("mods/mod-2.jar", content);
        PackResult v3 = build("3");
        install(instance);

        assertEquals(1, v3.getNewObjectCount(), "the restored file is no longer in the index, so it is packed again");
        assertArrayEquals(content, TestFiles.read(installed(instance, "mods/mod-2.jar")));
        assertInstanceMatchesSource(instance);
    }

    // ---- Deletions on the builder's side ----

    private Map<String, Object> readIndexHashes() throws IOException {
        JsonNode objects = mapper.readTree(new File(upload, "packs/" + ObjectPacker.INDEX_FILENAME)).get("objects");
        Map<String, Object> hashes = new TreeMap<String, Object>();
        Iterator<String> names = objects.fieldNames();
        while (names.hasNext()) {
            hashes.put(names.next(), Boolean.TRUE);
        }
        return hashes;
    }

    private Set<String> manifestHashes() throws IOException {
        JsonNode manifest = mapper.readTree(new File(upload, "scenario.json"));
        Set<String> hashes = new TreeSet<String>();
        for (JsonNode task : manifest.get("tasks")) {
            hashes.add(task.get("hash").asText());
        }
        Iterator<String> names = manifest.get("objectIndex").fieldNames();
        Set<String> indexed = new TreeSet<String>();
        while (names.hasNext()) {
            indexed.add(names.next());
        }
        assertEquals(hashes, indexed, "the manifest's object index must match its files");
        return hashes;
    }

    @Test
    void deletedAndReplacedFilesLeaveTheManifestAndIndex() throws Exception {
        writeVersion1();
        build("1");
        String removedHash = TestFiles.sha1(new File(src, "mods/mod-7.jar"));
        String replacedHash = TestFiles.sha1(new File(src, "mods/mod-3.jar"));

        writeVersion2(); // removes mod-7.jar, replaces mod-3.jar and config/mod-3.cfg
        PackResult v2 = build("2");

        Set<String> hashes = manifestHashes();
        assertFalse(hashes.contains(removedHash));
        assertFalse(hashes.contains(replacedHash));
        assertEquals(hashes, readIndexHashes().keySet(), "the pack index must only hold objects still in use");
        assertEquals(3, v2.getRemovedObjectCount());
    }

    @Test
    void indexAlwaysMatchesTheCurrentVersion() throws Exception {
        writeVersion1();
        build("1");
        assertEquals(manifestHashes(), readIndexHashes().keySet());
        writeVersion2();
        build("2");
        assertEquals(manifestHashes(), readIndexHashes().keySet());
        writeVersion3();
        build("3");
        assertEquals(manifestHashes(), readIndexHashes().keySet());
        build("3", "--repack");
        assertEquals(manifestHashes(), readIndexHashes().keySet());
    }

    @Test
    void fullyReplacedPackIsReportedForDeletion() throws Exception {
        put("mods/only.jar", TestFiles.randomBytes(new Random(1), 5000));
        PackResult v1 = build("1");
        put("mods/only.jar", TestFiles.randomBytes(new Random(2), 5000));
        PackResult v2 = build("2");

        assertEquals(Collections.singleton(v1.getPackFile().getName()), v2.getUnusedPacks());

        // Deleting it as told doesn't break new or existing players
        assertTrue(v1.getPackFile().delete());
        TestInstallRunner instance = newInstance("after-cleanup");
        install(instance);
        assertInstanceMatchesSource(instance);
    }

    @Test
    void anotherModpackInTheSameFolderKeepsItsObjects() throws Exception {
        // A second modpack built into the same _upload folder, as creator-tools does
        File otherProject = new File(temp, "other-project");
        TestFiles.write(new File(otherProject, "modpack.json"),
                "{\"name\":\"other\",\"gameVersion\":\"1.20.1\"}".getBytes("UTF-8"));
        TestFiles.write(new File(otherProject, "version.json"), "{\"id\":\"1.20.1\",\"libraries\":[]}".getBytes("UTF-8"));
        TestFiles.write(new File(otherProject, "src/mods/other.jar"), TestFiles.randomBytes(new Random(5), 9000));
        PackResult otherBuild = PackageBuilder.build(new String[]{
                "--version", "1",
                "--manifest-dest", new File(upload, "other.json").getAbsolutePath(),
                "-i", otherProject.getAbsolutePath(), "-o", upload.getAbsolutePath()});
        TestFiles.write(new File(upload, "packages.json"), "{\"minimumVersion\":4,\"packages\":[]}".getBytes("UTF-8"));

        writeVersion1();
        build("1");
        writeVersion2();
        PackResult v2 = build("2");

        String otherHash = TestFiles.sha1(new File(otherProject, "src/mods/other.jar"));
        assertTrue(readIndexHashes().containsKey(otherHash), "the other modpack's objects must stay in the index");
        assertFalse(v2.getUnusedPacks().contains(otherBuild.getPackFile().getName()));

        // Rebuilding the other modpack unchanged needs no new pack
        PackResult otherAgain = PackageBuilder.build(new String[]{
                "--version", "2",
                "--manifest-dest", new File(upload, "other.json").getAbsolutePath(),
                "-i", otherProject.getAbsolutePath(), "-o", upload.getAbsolutePath()});
        assertNull(otherAgain.getPackFile());

        // And its players can still install it
        TestInstallRunner otherPlayer = new TestInstallRunner(new File(temp, "instances/other/minecraft"),
                new File(temp, "launcher-other/temp/install"));
        otherPlayer.install(otherPlayer.readManifest(new File(upload, "other.json"), server.url("other.json")));
        assertEquals(hashTree(new File(otherProject, "src")), hashTree(otherPlayer.getContentDir()));
    }

    @Test
    void customPacksLocation() throws Exception {
        writeVersion1();
        build("1", "--packs-url", "files/packs");

        assertTrue(new File(upload, "files/packs/" + ObjectPacker.INDEX_FILENAME).isFile());
        TestInstallRunner instance = newInstance("custom");
        install(instance);
        assertInstanceMatchesSource(instance);
        assertTrue(server.getRequests().get(0).path.startsWith("/files/packs/"));
    }
}
