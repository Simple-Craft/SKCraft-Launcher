/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.toml.TomlMapper;
import com.google.common.collect.ImmutableMap;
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
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Imports modpacks that are folders of jars, with a local HTTP server standing in
 * for Modrinth.
 */
class PackImporterTest {

    @TempDir File temp;

    private final ObjectMapper mapper = new ObjectMapper();
    private final TomlMapper toml = new TomlMapper();
    private final Random random = new Random(21);
    private File input;
    private File output;
    private File web;
    private RangeHttpServer server;
    /** What the stand-in for Modrinth knows. */
    private final ObjectNode versions = mapper.createObjectNode();
    private final ArrayNode projects = mapper.createArrayNode();

    @BeforeEach
    void setUp() throws IOException {
        input = new File(temp, "input");
        output = new File(temp, "pack");
        web = new File(temp, "web");
        web.mkdirs();
        server = new RangeHttpServer(web);
        publishModrinth();
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    private File put(File dir, String path, int size) throws IOException {
        return TestFiles.write(new File(dir, path), TestFiles.randomBytes(random, size));
    }

    private File put(File dir, String path, String text) throws IOException {
        return TestFiles.write(new File(dir, path), text.getBytes("UTF-8"));
    }

    /** Make a file known to the stand-in for Modrinth, which also serves it. */
    private void onModrinth(File file, String slug, String title, String clientSide, String serverSide)
            throws IOException {
        String sha1 = TestFiles.sha1(file);
        String cdnPath = "cdn/" + slug + "/" + file.getName();
        TestFiles.write(new File(web, cdnPath), TestFiles.read(file));

        ObjectNode version = versions.putObject(sha1);
        version.put("id", "ver-" + slug);
        version.put("project_id", "proj-" + slug);
        // The file that is asked for is not always the first file of a version
        version.putArray("files").addObject().put("url", "https://example.invalid/other.jar")
                .putObject("hashes").put("sha1", "0000");
        ObjectNode fileNode = ((ArrayNode) version.get("files")).addObject();
        // Modrinth encodes the file names in its URLs
        fileNode.put("url", server.getBaseUrl() + "cdn/" + slug + "/" + ModFetcher.encodePath(file.getName()));
        fileNode.put("filename", file.getName());
        fileNode.putObject("hashes").put("sha1", sha1);

        ObjectNode project = projects.addObject();
        project.put("id", "proj-" + slug);
        project.put("slug", slug);
        project.put("title", title);
        project.put("client_side", clientSide);
        project.put("server_side", serverSide);
        publishModrinth();
    }

    private void onModrinth(File file, String slug, String title) throws IOException {
        onModrinth(file, slug, title, "required", "required");
    }

    private void publishModrinth() throws IOException {
        TestFiles.write(new File(web, "v2/version_files"), mapper.writeValueAsBytes(versions));
        TestFiles.write(new File(web, "v2/projects"), mapper.writeValueAsBytes(projects));
    }

    private PackImporter importer() {
        PackImporter importer = new PackImporter(input, output);
        importer.setModrinthApiUrl(server.getBaseUrl().toString());
        return importer;
    }

    private PackwizMod mod(String path) throws IOException {
        return toml.readValue(new File(output, path), PackwizMod.class);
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

    /** A modpack folder of this launcher, with mods for both sides and each side. */
    private void writeLauncherPack() throws IOException {
        put(input, "modpack.json", "{\"name\":\"mypack\",\"title\":\"My Pack\",\"gameVersion\":\"1.20.1\"," +
                "\"launch\":{\"flags\":[\"-Xmx4G\"]},\"userFiles\":{\"include\":[\"options.txt\"],\"exclude\":[]}}");
        put(input, "loaders/forge-1.20.1-47.2.0-installer.jar", 6000);

        onModrinth(put(input, "src/mods/alpha-1.0.jar", 4000), "alpha", "Alpha (Forge)");
        onModrinth(put(input, "src/mods/_CLIENT/minimap-2.0+mc1.20.1.jar", 4000), "minimap", "Mini \"Map\"");
        onModrinth(put(input, "src/mods/_SERVER/perf-3.0.jar", 4000), "perf", "Perf");
        onModrinth(put(input, "src/resourcepacks/faithful.zip", 3000), "faithful", "Faithful");
        put(input, "src/mods/custom.jar", 3000);
        put(input, "src/mods/_CLIENT/private-client.jar", 3000);
        put(input, "src/resourcepacks/own.zip", 2000);
        put(input, "src/config/alpha.cfg", "setting=1\n");
        put(input, "src/config/_SERVER/chunks.cfg", "radius=8\n");
        put(input, "src/_CLIENT/options.txt", "fov:90\n");
        put(input, "src/_SERVER/server.properties", "motd=Hello\n");
        put(input, "src/.git/config", "not part of the pack\n");
    }

    @Test
    void launcherPackBecomesAPackwizPack() throws Exception {
        writeLauncherPack();

        PackImporter.Result result = importer().run();

        assertEquals("My Pack", result.getName());
        assertEquals("1.20.1", result.getGameVersion());
        assertEquals(LoaderType.FORGE, result.getLoaderType());
        assertEquals("47.2.0", result.getLoaderVersion());

        PackwizPack pack = toml.readValue(new File(output, "pack.toml"), PackwizPack.class);
        assertEquals("My Pack", pack.getName());
        assertEquals("1.0.0", pack.getVersion());
        assertEquals("1.20.1", pack.getMinecraftVersion());
        assertEquals(LoaderType.FORGE, pack.getLoaderType());
        assertEquals("47.2.0", pack.getLoaderVersion());
        assertTrue(toml.readTree(new File(output, "pack.toml")).path("options").path("no-internal-hashes").asBoolean());
        assertTrue(new File(output, "index.toml").isFile());

        assertEquals(ImmutableMap.of("mods/alpha.pw.toml", "both", "mods/minimap.pw.toml", "client",
                "mods/perf.pw.toml", "server", "resourcepacks/faithful.pw.toml", "both"), result.getResolved());
        assertEquals(ImmutableMap.of("mods/custom.jar", "both", "mods/_CLIENT/private-client.jar", "client",
                "resourcepacks/own.zip", "both"), result.getUnresolved());

        PackwizMod minimap = mod("mods/minimap.pw.toml");
        assertEquals("Mini \"Map\"", minimap.getName());
        assertEquals("minimap-2.0+mc1.20.1.jar", minimap.getFilename());
        assertEquals("client", minimap.getSide());
        assertEquals(server.getBaseUrl() + "cdn/minimap/minimap-2.0%2Bmc1.20.1.jar", minimap.getDownload().getUrl());
        assertEquals("sha512", minimap.getDownload().getHashFormat());
        assertEquals("proj-minimap", minimap.getUpdate().getModrinth().getModId());
        assertEquals("ver-minimap", minimap.getUpdate().getModrinth().getVersion());
        assertEquals("server", mod("mods/perf.pw.toml").getSide());

        // The jars that have a .pw.toml are not in the pack, and what is not part of the modpack isn't either
        assertFalse(new File(output, "mods/alpha-1.0.jar").exists());
        assertFalse(new File(output, "mods/_CLIENT/minimap-2.0+mc1.20.1.jar").exists());
        assertFalse(new File(output, ".git").exists());
        assertFalse(new File(output, "loaders").exists());
        assertEquals("radius=8\n", new String(TestFiles.read(new File(output, "config/_SERVER/chunks.cfg")), "UTF-8"));
        assertEquals(new TreeSet<String>(Arrays.asList("minimap-2.0+mc1.20.1.jar", "private-client.jar")),
                result.getClientOnly());
        assertEquals(Collections.singleton("perf-3.0.jar"), result.getServerOnly());

        // pack.toml is the one place that says which version of the game the pack is for
        JsonNode config = mapper.readTree(new File(output, "modpack.json"));
        assertFalse(config.has("gameVersion"));
        assertEquals("mypack", config.get("name").asText());
        assertEquals("-Xmx4G", config.get("launch").get("flags").get(0).asText());

        // The jars that still need a .pw.toml are listed. The zip is not: git stores it as it is.
        JsonNode pending = mapper.readTree(new File(output, PackImporter.PENDING_FILENAME)).get("files");
        assertEquals(2, pending.size());
        assertEquals("mods/_CLIENT/private-client.jar", pending.get(0).get("path").asText());
        assertEquals("client", pending.get(0).get("side").asText());
        assertEquals("mods/custom.jar", pending.get(1).get("path").asText());
        assertEquals("both", pending.get(1).get("side").asText());
    }

    @Test
    void importedPackBuildsTheSameFilesAgain() throws Exception {
        writeLauncherPack();
        importer().run();

        File loader = new File(input, "loaders/forge-1.20.1-47.2.0-installer.jar");
        String mavenPath = "maven/net/minecraftforge/forge/1.20.1-47.2.0/forge-1.20.1-47.2.0-installer.jar";
        TestFiles.write(new File(web, mavenPath), TestFiles.read(loader));
        TestFiles.write(new File(web, mavenPath + ".sha1"), TestFiles.sha1(loader).getBytes("UTF-8"));

        File build = new File(temp, "build");
        PackwizMaterializer materializer = new PackwizMaterializer(output, build, new File(temp, "cache"));
        materializer.getLoaderFetcher().setForgeMaven(server.url("maven/").toString());
        materializer.materialize();

        Map<String, String> expected = hashTree(new File(input, "src"));
        expected.remove(".git/config");
        assertEquals(expected, hashTree(new File(build, "src")));
        assertEquals(hashTree(new File(input, "loaders")), hashTree(new File(build, "loaders")));
        assertEquals("1.20.1", mapper.readTree(new File(build, "modpack.json")).get("gameVersion").asText());
    }

    @Test
    void serverPackSaysWhichModsAreClientOnly() throws Exception {
        File serverPack = new File(temp, "server-pack");
        onModrinth(put(input, "mods/alpha-1.0.jar", 4000), "alpha", "Alpha");
        onModrinth(put(input, "mods/minimap-2.0.jar", 4000), "minimap", "Minimap");
        put(input, "mods/shaders.jar", 3000);
        put(input, "config/alpha.cfg", "setting=1\n");
        put(input, "options.txt", "fov:90\n");
        put(input, "saves/world/level.dat", 100);
        put(input, "logs/latest.log", "log\n");
        put(input, "manifest.json", "{\"minecraft\":{\"version\":\"9.9.9\"}}");
        put(input, ".curseclient", "x");

        TestFiles.write(new File(serverPack, "mods/alpha-1.0.jar"), TestFiles.read(new File(input, "mods/alpha-1.0.jar")));
        put(serverPack, "mods/server-tweaks.jar", 3000);
        put(serverPack, "variables.txt", "MINECRAFT_VERSION=1.20.1\nMODLOADER=NeoForge\n" +
                "MODLOADER_VERSION=\"47.1.106\"\nJAVA_ARGS=\"-Xmx6G\"\n");
        put(serverPack, "start.sh", "#!/usr/bin/env bash\n");
        put(serverPack, "start.ps1", "# start\n");
        put(serverPack, "server.properties", "motd=Hi\nenable-rcon=true\nrcon.password=hunter2\n");
        put(serverPack, "libraries/net/x.jar", 500);

        PackImporter importer = importer();
        importer.setServerPackDir(serverPack);
        importer.setName("Instance Pack");
        PackImporter.Result result = importer.run();

        // The server pack's own word comes before what the launcher wrote into the instance
        assertEquals("1.20.1", result.getGameVersion());
        assertEquals(LoaderType.NEOFORGE, result.getLoaderType());
        assertEquals("47.1.106", result.getLoaderVersion());

        assertEquals(ImmutableMap.of("mods/alpha.pw.toml", "both", "mods/minimap.pw.toml", "client"),
                result.getResolved());
        assertEquals(ImmutableMap.of("mods/_CLIENT/shaders.jar", "client", "mods/_SERVER/server-tweaks.jar", "server"),
                result.getUnresolved());

        assertTrue(new File(output, "_SERVER/start.sh").isFile());
        assertTrue(new File(output, "_SERVER/start.ps1").isFile());
        assertTrue(new File(output, "_SERVER/variables.txt").isFile());
        assertFalse(new File(output, "_SERVER/server.properties").exists(), "a file with a password is not imported");
        assertEquals(1, result.getWarnings().size());
        assertFalse(new File(output, "libraries").exists());
        assertFalse(new File(output, "_SERVER/libraries").exists());

        assertTrue(new File(output, "options.txt").isFile());
        assertTrue(new File(output, "config/alpha.cfg").isFile());
        assertFalse(new File(output, "saves").exists());
        assertFalse(new File(output, "logs").exists());
        assertEquals(new TreeSet<String>(Arrays.asList(".curseclient", "logs/", "manifest.json", "saves/")),
                result.getSkipped());

        JsonNode config = mapper.readTree(new File(output, "modpack.json"));
        assertEquals("instance-pack", config.get("name").asText());
        assertEquals("Instance Pack", config.get("title").asText());
    }

    @Test
    void serverPropertiesWithoutAPasswordIsImported() throws Exception {
        File serverPack = new File(temp, "server-pack");
        put(input, "mods/alpha.jar", 2000);
        TestFiles.write(new File(serverPack, "mods/alpha.jar"), TestFiles.read(new File(input, "mods/alpha.jar")));
        put(serverPack, "variables.txt", "MINECRAFT_VERSION=1.20.1\nMODLOADER=Forge\nMODLOADER_VERSION=47.2.0\n");
        put(serverPack, "server.properties", "motd=Hi\nrcon.password=\n");

        PackImporter importer = importer();
        importer.setServerPackDir(serverPack);
        PackImporter.Result result = importer.run();

        assertTrue(new File(output, "_SERVER/server.properties").isFile());
        assertTrue(result.getWarnings().isEmpty());
        assertEquals(ImmutableMap.of("mods/alpha.jar", "both"), result.getUnresolved());
        JsonNode pending = mapper.readTree(new File(output, PackImporter.PENDING_FILENAME)).get("files");
        assertEquals(1, pending.size());
        assertEquals("both", pending.get(0).get("side").asText());
    }

    @Test
    void serverPackCreatorConfigSaysWhichModsAreClientOnly() throws Exception {
        put(input, "mods/minimap-2.0.jar", 2000);
        put(input, "mods/SoundPhysics[forge].jar", 2000);
        put(input, "mods/keep-on-server-1.jar", 2000);
        put(input, "mods/keep-off.jar", 2000);
        put(input, "mods/other.jar", 2000);
        File conf = put(temp, "serverpackcreator.conf", "modpackDir = \"C:/packs/mine\"\n" +
                "minecraftVersion = \"1.20.1\"\nmodLoader = \"Fabric\"\nmodLoaderVersion = \"0.15.11\"\n" +
                "clientMods = [\"minimap-\",\n  \"^Sound.*\\\\[forge\\\\]\\\\.jar$\", 'keep-']\n" +
                "whitelist = [\"keep-on-server\"]\n");

        PackImporter importer = importer();
        importer.setSpcConfig(conf);
        PackImporter.Result result = importer.run();

        assertEquals(LoaderType.FABRIC, result.getLoaderType());
        assertEquals("0.15.11", result.getLoaderVersion());
        assertEquals(new TreeSet<String>(Arrays.asList("minimap-2.0.jar", "SoundPhysics[forge].jar", "keep-off.jar")),
                result.getClientOnly());
        assertTrue(new File(output, "mods/_CLIENT/minimap-2.0.jar").isFile());
        assertTrue(new File(output, "mods/keep-on-server-1.jar").isFile());
        assertTrue(new File(output, "mods/other.jar").isFile());
    }

    @Test
    void sidesComeBackAfterPackwizMadeTheModFiles() throws Exception {
        writeLauncherPack();
        File srv = put(input, "src/mods/_SERVER/srv.jar", 3000);
        importer().run();

        // What 'packwiz curseforge detect' does: it writes a .pw.toml for both sides and deletes the jar
        File jar = new File(output, "mods/_CLIENT/private-client.jar");
        String sha1 = TestFiles.sha1(jar);
        assertTrue(jar.delete());
        put(output, "mods/private-client-mod.pw.toml", "name = \"Private Client\"\n" +
                "filename = \"Private-Client-CF.jar\"\nside = \"both\"\n\n[download]\nhash-format = \"sha1\"\n" +
                "hash = \"" + sha1 + "\"\nmode = \"metadata:curseforge\"\n\n[update]\n[update.curseforge]\n" +
                "file-id = 123\nproject-id = 456\n");

        PackImporter.SidesResult first = PackImporter.applySides(output);

        assertEquals(ImmutableMap.of("mods/private-client-mod.pw.toml", "client"), first.getChanged());
        assertEquals(ImmutableMap.of("mods/_SERVER/srv.jar", "server", "mods/custom.jar", "both"),
                first.getRemaining());
        PackwizMod detected = mod("mods/private-client-mod.pw.toml");
        assertEquals("client", detected.getSide());
        assertEquals(PackwizMod.MODE_CURSEFORGE, detected.getDownload().getMode());
        assertEquals(456, detected.getCurseforge().getProjectId());
        assertTrue(new File(output, PackImporter.PENDING_FILENAME).isFile(), "two jars are still to do");

        // The other jars are uploaded to the vendored files, and get a .pw.toml written by hand
        assertTrue(new File(output, "mods/custom.jar").delete());
        put(output, "mods/custom.pw.toml", "name = \"custom\"\nfilename = \"custom.jar\"\n\n[download]\n" +
                "url = \"https://example.invalid/vendor/custom.jar\"\nhash-format = \"sha1\"\nhash = \"00\"\n");
        assertTrue(new File(output, "mods/_SERVER/srv.jar").delete());
        put(output, "mods/srv.pw.toml", "name = \"srv\"\nfilename = \"srv.jar\"\n\n[download]\n" +
                "url = \"https://example.invalid/vendor/srv.jar\"\nhash-format = \"sha1\"\n" +
                "hash = \"" + TestFiles.sha1(srv) + "\"\n");

        PackImporter.SidesResult second = PackImporter.applySides(output);

        assertEquals(ImmutableMap.of("mods/srv.pw.toml", "server"), second.getChanged());
        assertTrue(second.getRemaining().isEmpty());
        assertEquals("server", mod("mods/srv.pw.toml").getSide());
        assertEquals("https://example.invalid/vendor/srv.jar", mod("mods/srv.pw.toml").getDownload().getUrl());
        assertFalse(new File(output, PackImporter.PENDING_FILENAME).exists());
        assertThrows(IOException.class, () -> PackImporter.applySides(output));
    }

    @Test
    void packThatLostAJarIsNotBuilt() throws Exception {
        writeLauncherPack();
        importer().run();
        PackwizMaterializer materializer = new PackwizMaterializer(output, new File(temp, "build"),
                new File(temp, "cache"));

        // With the jars still in the pack folder, as on the computer that imported it, all is well
        PackImporter.checkPending(output);

        // On any other computer the jars are missing, because git doesn't store them
        assertTrue(new File(output, "mods/custom.jar").delete());
        IOException lost = assertThrows(IOException.class, materializer::materialize);
        assertTrue(lost.getMessage().contains("mods/custom.jar is not here"), lost.getMessage());
        assertFalse(lost.getMessage().contains("private-client"), lost.getMessage());
        assertFalse(new File(temp, "build/src").exists(), "nothing is built");

        // A .pw.toml that packwiz made for both sides, of a mod that was for players only, is not let through
        put(output, "mods/custom.pw.toml", "name = \"custom\"\nfilename = \"custom.jar\"\n\n[download]\n" +
                "url = \"https://example.invalid/vendor/custom.jar\"\nhash-format = \"sha1\"\nhash = \"00\"\n");
        assertTrue(new File(output, "mods/_CLIENT/private-client.jar").delete());
        put(output, "mods/private-client.pw.toml", "name = \"Private\"\nfilename = \"private-client.jar\"\n" +
                "side = \"both\"\n\n[download]\nhash-format = \"sha1\"\nhash = \"11\"\n" +
                "mode = \"metadata:curseforge\"\n");
        IOException wrongSide = assertThrows(IOException.class, () -> PackImporter.checkPending(output));
        assertTrue(wrongSide.getMessage().contains("private-client.jar was imported for players only"),
                wrongSide.getMessage());
        assertFalse(wrongSide.getMessage().contains("custom.jar"), wrongSide.getMessage());

        PackImporter.applySides(output);
        PackImporter.checkPending(output);
        assertFalse(new File(output, PackImporter.PENDING_FILENAME).exists());
    }

    @Test
    void modrinthCanSayWhichModsAreClientOnly() throws Exception {
        onModrinth(put(input, "mods/shaders.jar", 2000), "shaders", "Shaders", "required", "unsupported");
        onModrinth(put(input, "mods/chunky.jar", 2000), "chunky", "Chunky", "unsupported", "required");
        onModrinth(put(input, "mods/alpha.jar", 2000), "alpha", "Alpha", "required", "optional");

        PackImporter importer = importer();
        importer.setGameVersion("1.21.1");
        importer.setLoaderType(LoaderType.NEOFORGE);
        importer.setLoaderVersion("21.1.77");
        PackImporter.Result hinted = importer.run();

        // Without being told to, it only reports what Modrinth says
        assertEquals("both", hinted.getResolved().get("mods/shaders.pw.toml"));
        assertEquals(Collections.singleton("shaders.jar"), hinted.getModrinthClientOnly());
        assertEquals(Collections.singleton("chunky.jar"), hinted.getModrinthServerOnly());

        output = new File(temp, "pack-2");
        importer = importer();
        importer.setGameVersion("1.21.1");
        importer.setLoaderType(LoaderType.NEOFORGE);
        importer.setLoaderVersion("21.1.77");
        importer.setModrinthSides(true);
        PackImporter.Result applied = importer.run();

        assertEquals(ImmutableMap.of("mods/alpha.pw.toml", "both", "mods/chunky.pw.toml", "server",
                "mods/shaders.pw.toml", "client"), applied.getResolved());
        assertEquals("client", mod("mods/shaders.pw.toml").getSide());
    }

    @Test
    void versionsAreReadFromWhatLaunchersLeaveInAnInstance() throws Exception {
        String[][] cases = {
                {"manifest.json", "{\"minecraft\":{\"version\":\"1.20.1\",\"modLoaders\":[{\"id\":\"forge-47.2.0\"}]}}",
                        "FORGE", "1.20.1", "47.2.0"},
                {"minecraftinstance.json", "{\"gameVersion\":\"1.21.1\",\"baseModLoader\":{\"name\":" +
                        "\"neoforge-21.1.77\",\"minecraftVersion\":\"1.21.1\"}}", "NEOFORGE", "1.21.1", "21.1.77"},
                {"modrinth.index.json", "{\"dependencies\":{\"minecraft\":\"1.20.4\",\"fabric-loader\":\"0.15.11\"}}",
                        "FABRIC", "1.20.4", "0.15.11"},
                {"../mmc-pack.json", "{\"components\":[{\"uid\":\"net.minecraft\",\"version\":\"1.20.1\"}," +
                        "{\"uid\":\"org.quiltmc.quilt-loader\",\"version\":\"0.26.0\"}]}", "QUILT", "1.20.1", "0.26.0"},
        };

        for (int i = 0; i < cases.length; i++) {
            input = new File(temp, "instance-" + i + "/minecraft");
            output = new File(temp, "pack-" + i);
            put(input, "mods/alpha.jar", 500);
            put(input, cases[i][0], cases[i][1]);

            PackImporter.Result result = importer().run();

            assertEquals(cases[i][2], result.getLoaderType().name(), cases[i][0]);
            assertEquals(cases[i][3], result.getGameVersion(), cases[i][0]);
            assertEquals(cases[i][4], result.getLoaderVersion(), cases[i][0]);
        }
    }

    @Test
    void refusesWhatItCannotImport() throws Exception {
        // An export lists its mods instead of holding them
        put(input, "manifest.json", "{}");
        put(input, "overrides/config/a.cfg", "a\n");
        IOException export = assertThrows(IOException.class, () -> importer().run());
        assertTrue(export.getMessage().contains("packwiz curseforge import"), export.getMessage());

        // An instance that doesn't say what it is for
        put(input, "mods/alpha.jar", 500);
        IOException unknown = assertThrows(IOException.class, () -> importer().run());
        assertTrue(unknown.getMessage().contains("--mc-version"), unknown.getMessage());
        assertTrue(unknown.getMessage().contains("--loader-version"), unknown.getMessage());

        PackImporter importer = importer();
        importer.setGameVersion("1.20.1");
        importer.setLoaderType(LoaderType.FORGE);
        importer.setLoaderVersion("47.2.0");

        // Never over a folder that has something in it
        put(output, "pack.toml", "name = \"Mine\"\n");
        IOException notEmpty = assertThrows(IOException.class, importer::run);
        assertTrue(notEmpty.getMessage().contains("not an empty folder"), notEmpty.getMessage());
        assertEquals("name = \"Mine\"\n", new String(TestFiles.read(new File(output, "pack.toml")), "UTF-8"));

        // Nor into the folder that is being imported
        output = new File(input, "packwiz");
        PackImporter inside = importer();
        inside.setGameVersion("1.20.1");
        inside.setLoaderType(LoaderType.FORGE);
        inside.setLoaderVersion("47.2.0");
        assertThrows(IOException.class, inside::run);
        assertFalse(output.exists());
    }

    @Test
    void modrinthBeingDownStopsTheImport() throws Exception {
        put(input, "mods/alpha.jar", 500);
        PackImporter importer = importer();
        importer.setGameVersion("1.20.1");
        importer.setLoaderType(LoaderType.FORGE);
        importer.setLoaderVersion("47.2.0");
        importer.setModrinthApiUrl(server.url("nowhere/").toString());

        IOException e = assertThrows(IOException.class, importer::run);
        assertTrue(e.getMessage().contains("Modrinth"), e.getMessage());
    }

    @Test
    void textHelpers() {
        assertEquals("name = \"A\"\nfilename = \"a.jar\"\nside = \"client\"\n\n[download]\nside = \"x\"\n",
                PackImporter.setSide("name = \"A\"\nfilename = \"a.jar\"\nside = \"both\"\n\n[download]\nside = \"x\"\n",
                        "client"));
        assertEquals("name = \"A\"\r\nfilename = \"a.jar\"\nside = \"server\"\r\n\r\n[download]\r\n",
                PackImporter.setSide("name = \"A\"\r\nfilename = \"a.jar\"\r\n\r\n[download]\r\n", "server"));
        assertEquals("side = \"client\"\n[download]\nhash = \"1\"\n",
                PackImporter.setSide("[download]\nhash = \"1\"\n", "client"));

        assertEquals("\"a \\\"b\\\" c:\\\\d\"", PackImporter.quote("a \"b\" c:\\d"));
        assertEquals("just-enough-items", PackImporter.slugify("Just Enough Items (JEI)"));
        assertEquals("sodium", PackImporter.slugify("Sodium - Fast Rendering"));

        assertEquals("1.20.1", PackImporter.variable("A=1\nMINECRAFT_VERSION=\"1.20.1\"\r\nB=2\n", "MINECRAFT_VERSION"));
        assertEquals("Forge", PackImporter.variable("MODLOADER=Forge", "MODLOADER"));
        assertNull(PackImporter.variable("MODLOADER=Forge", "MODLOADER_VERSION"));

        PackImporter.SpcConfig spc = new PackImporter.SpcConfig("# clientMods = [\"commented-\"]\n" +
                "[configuration]\n  clientMods = [ \"^[Aa]bc.*$\" , \"plain-\" ]\nmodLoader = 'Quilt'\n");
        assertTrue(spc.isClientMod("abc-1.jar"));
        assertTrue(spc.isClientMod("Abc.jar"));
        assertTrue(spc.isClientMod("plain-1.jar"));
        assertFalse(spc.isClientMod("not-plain-1.jar"));
        assertFalse(spc.isClientMod("commented-1.jar"));
        assertEquals("Quilt", spc.get("modLoader"));
        assertNull(spc.get("modLoaderVersion"));
    }
}
