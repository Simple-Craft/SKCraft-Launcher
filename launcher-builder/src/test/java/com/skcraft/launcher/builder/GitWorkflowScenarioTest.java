/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.io.Files;
import com.skcraft.launcher.builder.packing.ObjectPacker;
import com.skcraft.launcher.builder.packing.PackResult;
import com.skcraft.launcher.model.modpack.Manifest;
import com.skcraft.launcher.model.modpack.PackageList;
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
 * What a build server does: build the client and server manifests of a modpack on a
 * machine that has nothing but the modpack's files and the published manifests,
 * then publish the result to the folder that players and servers download from.
 */
class GitWorkflowScenarioTest {

    @TempDir File temp;

    private final ObjectMapper mapper = new ObjectMapper();
    private File project;
    private File src;
    /** What is published: the CDN. */
    private File cdn;
    private RangeHttpServer server;
    private int runner;

    @BeforeEach
    void setUp() throws IOException {
        project = new File(temp, "project");
        src = new File(project, "src");
        cdn = new File(temp, "cdn");
        cdn.mkdirs();

        TestFiles.write(new File(project, "modpack.json"),
                "{\"name\":\"scenario\",\"title\":\"Scenario Pack\",\"gameVersion\":\"1.20.1\"}".getBytes("UTF-8"));
        TestFiles.write(new File(project, "version.json"),
                "{\"id\":\"1.20.1\",\"libraries\":[]}".getBytes("UTF-8"));

        server = new RangeHttpServer(cdn);
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    private void put(String path, byte[] data) throws IOException {
        TestFiles.write(new File(src, path), data);
    }

    private void put(String path, String text) throws IOException {
        put(path, text.getBytes("UTF-8"));
    }

    private void writeVersion1() throws IOException {
        Random r = new Random(1);
        for (int i = 0; i < 10; i++) {
            put("mods/mod-" + i + ".jar", TestFiles.randomBytes(r, 5000 + r.nextInt(20000)));
            put("config/mod-" + i + ".cfg", TestFiles.text(r, 500));
        }
        put("mods/_CLIENT/minimap.jar", TestFiles.randomBytes(r, 9000));
        put("mods/_SERVER/perf.jar", TestFiles.randomBytes(r, 7000));
        put("_CLIENT/options.txt", "fov:90\n");
        put("_SERVER/server.properties", "motd=A new server\n");
        put("config/_SERVER/chunks.cfg", "radius=8\n");
    }

    private PackResult build(File output, String manifestName, String version, String... extraArgs) throws Exception {
        List<String> args = new ArrayList<String>(Arrays.asList(
                "--version", version,
                "--manifest-dest", new File(output, manifestName).getAbsolutePath(),
                "-i", project.getAbsolutePath(),
                "-o", output.getAbsolutePath()));
        args.addAll(Arrays.asList(extraArgs));
        return PackageBuilder.build(args.toArray(new String[0]));
    }

    /**
     * Build both manifests on a clean machine and publish what it made.
     *
     * @return the new pack files
     */
    private List<File> buildAndPublish(String version) throws Exception {
        // A clean machine only has the published manifests, not the pack files or the pack index
        File output = new File(temp, "runner-" + (runner++));
        output.mkdirs();
        File[] published = cdn.listFiles((dir, name) -> name.endsWith(".json"));
        for (File file : published) {
            Files.copy(file, new File(output, file.getName()));
        }

        build(output, "scenario.json", version);
        build(output, "scenario-server.json", version, "--side", "server");

        List<File> newPacks = new ArrayList<File>();
        File[] packs = new File(output, "packs").listFiles((dir, name) -> name.endsWith(ObjectPacker.PACK_EXTENSION));
        if (packs != null) {
            for (File pack : packs) {
                File dest = new File(cdn, "packs/" + pack.getName());
                assertFalse(dest.exists(), "a new pack must not replace a published one");
                dest.getParentFile().mkdirs();
                Files.copy(pack, dest);
                newPacks.add(dest);
            }
        }
        Files.copy(new File(output, "scenario.json"), new File(cdn, "scenario.json"));
        Files.copy(new File(output, "scenario-server.json"), new File(cdn, "scenario-server.json"));
        return newPacks;
    }

    private TestInstallRunner newInstall(String name) {
        return new TestInstallRunner(new File(temp, "installs/" + name), new File(temp, "installs/" + name + "-temp"));
    }

    private void install(TestInstallRunner runner, String manifestName) throws Exception {
        Manifest manifest = runner.readManifest(new File(cdn, manifestName), server.url(manifestName));
        runner.install(manifest);
    }

    private static Set<String> listTree(File dir) {
        Set<String> paths = new TreeSet<String>();
        collect(dir, "", paths);
        return paths;
    }

    private static void collect(File dir, String prefix, Set<String> paths) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.isDirectory()) {
                collect(file, prefix + file.getName() + "/", paths);
            } else {
                paths.add(prefix + file.getName());
            }
        }
    }

    @Test
    void serverManifestHasServerFilesAndNoClientFiles() throws Exception {
        writeVersion1();
        buildAndPublish("1");

        TestInstallRunner serverInstall = newInstall("server");
        install(serverInstall, "scenario-server.json");
        TestInstallRunner player = newInstall("player");
        install(player, "scenario.json");

        Set<String> expectedServer = new TreeSet<String>();
        Set<String> expectedPlayer = new TreeSet<String>();
        for (int i = 0; i < 10; i++) {
            expectedServer.add("mods/mod-" + i + ".jar");
            expectedServer.add("config/mod-" + i + ".cfg");
        }
        expectedPlayer.addAll(expectedServer);
        expectedServer.addAll(Arrays.asList("mods/perf.jar", "server.properties", "config/chunks.cfg"));
        expectedPlayer.addAll(Arrays.asList("mods/minimap.jar", "options.txt"));

        assertEquals(expectedServer, listTree(serverInstall.getContentDir()));
        assertEquals(expectedPlayer, listTree(player.getContentDir()));

        // The server manifest is only a list of files
        JsonNode manifest = mapper.readTree(new File(cdn, "scenario-server.json"));
        assertFalse(manifest.has("versionManifest"));
        assertFalse(manifest.has("launch"));
        assertFalse(manifest.has("librariesLocation"));
        assertEquals("scenario", manifest.get("name").asText());
        assertEquals("1.20.1", manifest.get("gameVersion").asText());
    }

    @Test
    void serverKeepsItsOwnSettings() throws Exception {
        writeVersion1();
        buildAndPublish("1");
        TestInstallRunner serverInstall = newInstall("server");
        install(serverInstall, "scenario-server.json");

        // The owner sets the server up
        File properties = new File(serverInstall.getContentDir(), "server.properties");
        TestFiles.write(properties, "motd=Our server\n".getBytes("UTF-8"));
        TestFiles.write(new File(serverInstall.getContentDir(), "world/level.dat"), "world".getBytes("UTF-8"));
        TestFiles.write(new File(serverInstall.getContentDir(), "mods/owner-added.jar"), "mine".getBytes("UTF-8"));

        // The pack changes its default server.properties, one config and removes a mod
        put("_SERVER/server.properties", "motd=A newer server\n");
        put("config/mod-2.cfg", "changed by the pack\n");
        assertTrue(new File(src, "mods/mod-3.jar").delete());
        buildAndPublish("2");
        install(serverInstall, "scenario-server.json");

        assertEquals("motd=Our server\n", new String(TestFiles.read(properties), "UTF-8"));
        assertEquals("changed by the pack\n",
                new String(TestFiles.read(new File(serverInstall.getContentDir(), "config/mod-2.cfg")), "UTF-8"));
        assertFalse(new File(serverInstall.getContentDir(), "mods/mod-3.jar").exists());
        assertTrue(new File(serverInstall.getContentDir(), "world/level.dat").isFile());
        assertTrue(new File(serverInstall.getContentDir(), "mods/owner-added.jar").isFile());
    }

    @Test
    void cleanMachineOnlyPacksWhatChanged() throws Exception {
        writeVersion1();
        List<File> first = buildAndPublish("1");
        // One pack of everything the players get, and one of the few files only servers get
        assertEquals(2, first.size());

        TestInstallRunner player = newInstall("player");
        install(player, "scenario.json");
        TestInstallRunner serverInstall = newInstall("server");
        install(serverInstall, "scenario-server.json");

        byte[] updated = TestFiles.randomBytes(new Random(50), 6000);
        put("mods/mod-4.jar", updated);
        List<File> second = buildAndPublish("2");

        assertEquals(1, second.size(), "one new pack with the changed mod");
        assertTrue(second.get(0).length() < 7000, "the new pack only holds the changed mod: " + second.get(0).length());

        // Both manifests point at the published packs for everything else
        JsonNode manifest = mapper.readTree(new File(cdn, "scenario.json"));
        Set<String> packs = new TreeSet<String>();
        for (JsonNode object : manifest.get("objectIndex")) {
            packs.add(object.get("pack").asText());
        }
        assertEquals(2, packs.size());
        for (String pack : packs) {
            assertTrue(new File(cdn, "packs/" + pack).isFile(), pack);
        }

        server.clearRequests();
        install(player, "scenario.json");
        install(serverInstall, "scenario-server.json");

        assertArrayEquals(updated, TestFiles.read(new File(player.getContentDir(), "mods/mod-4.jar")));
        assertArrayEquals(updated, TestFiles.read(new File(serverInstall.getContentDir(), "mods/mod-4.jar")));
        for (RangeHttpServer.Request request : server.getRequests()) {
            assertTrue(request.path.endsWith(second.get(0).getName()), "only the new pack is read: " + request);
        }
    }

    @Test
    void rebuildWithNoChangesMakesNoPack() throws Exception {
        writeVersion1();
        buildAndPublish("1");

        assertTrue(buildAndPublish("2").isEmpty());

        TestInstallRunner player = newInstall("late-player");
        install(player, "scenario.json");
        assertTrue(new File(player.getContentDir(), "mods/minimap.jar").isFile());
    }

    @Test
    void twoBuildsOfTheSameFilesGiveTheSameManifest() throws Exception {
        writeVersion1();
        File a = new File(temp, "a");
        File b = new File(temp, "b");
        build(a, "scenario.json", "1");
        build(b, "scenario.json", "1");

        assertEquals(mapper.readTree(new File(a, "scenario.json")), mapper.readTree(new File(b, "scenario.json")));
        List<String> order = new ArrayList<String>();
        for (JsonNode task : mapper.readTree(new File(a, "scenario.json")).get("tasks")) {
            order.add(task.get("to").asText());
        }
        // Files are listed by name in each folder, whatever order the file system gives them in
        assertTrue(order.indexOf("config/mod-0.cfg") < order.indexOf("config/mod-1.cfg"), order.toString());
        assertTrue(order.indexOf("mods/mod-2.jar") < order.indexOf("mods/mod-3.jar"), order.toString());
    }

    @Test
    void listingIsBuiltFromTheManifests() throws Exception {
        writeVersion1();
        buildAndPublish("3.1-abc123");
        TestFiles.write(new File(cdn, "other.json"),
                "{\"name\":\"other\",\"title\":\"Other Pack\",\"version\":\"7\",\"tasks\":[]}".getBytes("UTF-8"));
        File listing = TestFiles.write(new File(temp, "listing.json"),
                ("{\"packages\":[{\"location\":\"scenario.json\",\"priority\":1}," +
                        "{\"location\":\"other.json\",\"priority\":5,\"title\":\"The Other Pack\"}]}").getBytes("UTF-8"));

        PackageList list = PackageListingBuilder.build(listing, cdn);
        File out = new File(cdn, "packages.json");
        PackageListingBuilder.write(list, out);

        JsonNode json = mapper.readTree(out);
        assertEquals(PackageList.MIN_VERSION, json.get("minimumVersion").asInt());
        assertEquals(2, json.get("packages").size());
        JsonNode first = json.get("packages").get(0);
        assertEquals("other", first.get("name").asText());
        assertEquals("The Other Pack", first.get("title").asText());
        assertEquals("7", first.get("version").asText());
        assertEquals("other.json", first.get("location").asText());
        JsonNode second = json.get("packages").get(1);
        assertEquals("scenario", second.get("name").asText());
        assertEquals("Scenario Pack", second.get("title").asText());
        assertEquals("3.1-abc123", second.get("version").asText());

        // The launcher can read it
        assertEquals(2, mapper.readValue(out, PackageList.class).getPackages().size());

        // The server manifest is never listed by accident, and a missing manifest is an error
        TestFiles.write(listing, "{\"packages\":[{\"location\":\"missing.json\",\"priority\":1}]}".getBytes("UTF-8"));
        assertThrows(IOException.class, () -> PackageListingBuilder.build(listing, cdn));
    }
}
