/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.hash.Hashing;
import com.skcraft.launcher.builder.PackageBuilder;
import com.skcraft.launcher.testutil.RangeHttpServer;
import com.skcraft.launcher.testutil.TestFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Materializes packwiz packs whose files are served by a local HTTP server.
 */
class PackwizMaterializerTest {

    @TempDir File temp;

    private final ObjectMapper mapper = new ObjectMapper();
    private final Random random = new Random(7);
    private File pack;
    private File web;
    private File output;
    private File cache;
    private RangeHttpServer server;

    @BeforeEach
    void setUp() throws IOException {
        pack = new File(temp, "pack");
        web = new File(temp, "web");
        output = new File(temp, "build");
        cache = new File(temp, "cache");
        web.mkdirs();
        server = new RangeHttpServer(web);

        write("pack.toml", "name = \"Test Pack\"\nversion = \"1.2.0\"\npack-format = \"packwiz:1.1.0\"\n\n" +
                "[index]\nfile = \"index.toml\"\nhash-format = \"sha256\"\nhash = \"\"\n\n" +
                "[versions]\nminecraft = \"1.20.1\"\n\n[options]\nno-internal-hashes = true\n");
        write("index.toml", "hash-format = \"sha256\"\n");
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    private void write(String path, String content) throws IOException {
        TestFiles.write(new File(pack, path), content.getBytes("UTF-8"));
    }

    /** Publish a file on the web server and return its content. */
    private byte[] publish(String webPath, int size) throws IOException {
        byte[] data = TestFiles.randomBytes(random, size);
        TestFiles.write(new File(web, webPath), data);
        return data;
    }

    /** Add a .pw.toml for a file with a download URL. */
    private byte[] addMod(String tomlPath, String filename, String side, String extra) throws IOException {
        // Each mod has its own folder on the mod site, and URLs are encoded as mod sites give them
        String webPath = "files/" + tomlPath.replace('/', '-') + "/";
        byte[] data = publish(webPath + filename, 3000 + random.nextInt(2000));
        write(tomlPath, "name = \"" + filename + "\"\nfilename = \"" + filename + "\"\nside = \"" + side + "\"\n\n" +
                "[download]\nurl = \"" + server.getBaseUrl() + webPath + ModFetcher.encodePath(filename) + "\"\n" +
                "hash-format = \"sha512\"\nhash = \"" + Hashing.sha512().hashBytes(data) + "\"\n" + extra);
        return data;
    }

    private PackwizMaterializer materializer() {
        return new PackwizMaterializer(pack, output, cache);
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

    @Test
    void putsEachSideInItsFolder() throws Exception {
        byte[] both = addMod("mods/both.pw.toml", "both-1.0.jar", "both", "");
        byte[] client = addMod("mods/minimap.pw.toml", "minimap-2.0.jar", "client", "");
        byte[] serverOnly = addMod("mods/perf.pw.toml", "perf-3.0.jar", "server", "");
        byte[] resourcePack = addMod("resourcepacks/pack.pw.toml", "Faithful.zip", "client", "");
        write("config/mod.cfg", "enabled=true\n");
        write("config/_SERVER/chunks.cfg", "radius=8\n");
        write("_CLIENT/options.txt", "fov:90\n");
        write("_SERVER/server.properties", "motd=hi\n");
        write("README.md", "# Test Pack\n");
        write(".gitattributes", "* -text\n");
        write(".github/workflows/ci.yml", "on: push\n");
        write("notes/todo.txt", "later\n");
        write(".packwizignore", "# not part of the pack\nnotes/\n*.bak\n");
        write("config/old.bak", "old\n");

        PackwizMaterializer.Result result = materializer().materialize();

        Map<String, String> expected = new TreeMap<String, String>();
        expected.put("mods/both-1.0.jar", TestFiles.sha1(both));
        expected.put("mods/_CLIENT/minimap-2.0.jar", TestFiles.sha1(client));
        expected.put("mods/_SERVER/perf-3.0.jar", TestFiles.sha1(serverOnly));
        expected.put("resourcepacks/_CLIENT/Faithful.zip", TestFiles.sha1(resourcePack));
        expected.put("config/mod.cfg", TestFiles.sha1("enabled=true\n".getBytes("UTF-8")));
        expected.put("config/_SERVER/chunks.cfg", TestFiles.sha1("radius=8\n".getBytes("UTF-8")));
        expected.put("_CLIENT/options.txt", TestFiles.sha1("fov:90\n".getBytes("UTF-8")));
        expected.put("_SERVER/server.properties", TestFiles.sha1("motd=hi\n".getBytes("UTF-8")));
        assertEquals(expected, hashTree(new File(output, "src")));

        assertEquals(1, result.getBothCount());
        assertEquals(2, result.getClientCount());
        assertEquals(1, result.getServerCount());
        assertEquals(4, result.getPlainFileCount());

        JsonNode config = mapper.readTree(new File(output, "modpack.json"));
        assertEquals("Test Pack", config.get("name").asText());
        assertEquals("Test Pack", config.get("title").asText());
        assertEquals("1.20.1", config.get("gameVersion").asText());
        assertTrue(new File(output, "loaders").isDirectory());
    }

    @Test
    void packSettingsComeFromModpackJson() throws Exception {
        addMod("mods/both.pw.toml", "both-1.0.jar", "both", "");
        write("modpack.json", "{\"name\":\"testpack\",\"title\":\"The Test Pack\",\"gameVersion\":\"1.19\"," +
                "\"launch\":{\"flags\":[\"-Xmx4G\"]},\"userFiles\":{\"include\":[\"options.txt\"]}," +
                "\"serverUserFiles\":{\"include\":[\"server.properties\",\"config/server-only.toml\"]}}");

        materializer().materialize();

        JsonNode config = mapper.readTree(new File(output, "modpack.json"));
        assertEquals("testpack", config.get("name").asText());
        assertEquals("The Test Pack", config.get("title").asText());
        assertEquals("1.20.1", config.get("gameVersion").asText(), "pack.toml decides the game version");
        assertEquals("-Xmx4G", config.get("launch").get("flags").get(0).asText());
        assertEquals(2, config.get("serverUserFiles").get("include").size());
        assertFalse(new File(output, "src/modpack.json").exists());
    }

    @Test
    void wrongHashFails() throws Exception {
        addMod("mods/both.pw.toml", "both-1.0.jar", "both", "");
        // Someone replaces the file on the mod site
        publish("files/mods-both.pw.toml/both-1.0.jar", 4000);

        IOException e = assertThrows(IOException.class, () -> materializer().materialize());
        assertTrue(e.getMessage().contains("both-1.0.jar"), e.getMessage());
        assertTrue(e.getMessage().contains("hash"), e.getMessage());
        assertFalse(new File(output, "src/mods/both-1.0.jar").exists());
    }

    @Test
    void everyModThatCantBeDownloadedIsListedInOneRun() throws Exception {
        addMod("mods/both.pw.toml", "both-1.0.jar", "both", "");
        // Two vendored mods that nobody uploaded yet
        write("mods/first.pw.toml", "name = \"First\"\nfilename = \"first-1.0.jar\"\n\n[download]\nurl = \"" +
                server.url("vendor/aaaa/first-1.0.jar") + "\"\nhash-format = \"sha1\"\nhash = \"aaaa\"\n");
        write("mods/second.pw.toml", "name = \"Second\"\nfilename = \"second-1.0.jar\"\n\n[download]\nurl = \"" +
                server.url("vendor/bbbb/second-1.0.jar") + "\"\nhash-format = \"sha1\"\nhash = \"bbbb\"\n");

        PackwizMaterializer materializer = materializer();
        IOException e = assertThrows(IOException.class, materializer::materialize);
        assertTrue(e.getMessage().startsWith("2 mod(s) could not be downloaded"), e.getMessage());
        assertTrue(e.getMessage().contains("1. first-1.0.jar   (mods/first.pw.toml)"), e.getMessage());
        assertTrue(e.getMessage().contains("Upload as:     aaaa/first-1.0.jar"), e.getMessage());
        assertTrue(e.getMessage().contains("2. second-1.0.jar   (mods/second.pw.toml)"), e.getMessage());
        assertTrue(e.getMessage().contains("Upload as:     bbbb/second-1.0.jar"), e.getMessage());
        // The mod that could be downloaded was, so the next run only needs the missing ones
        assertEquals(1, materializer.getModFetcher().getDownloadCount());
    }

    @Test
    void secondRunDownloadsNothing() throws Exception {
        addMod("mods/both.pw.toml", "both-1.0.jar", "both", "");
        addMod("mods/minimap.pw.toml", "minimap-2.0.jar", "client", "");
        materializer().materialize();
        Map<String, String> first = hashTree(new File(output, "src"));
        server.clearRequests();

        PackwizMaterializer second = materializer();
        second.materialize();

        assertTrue(server.getRequests().isEmpty(), server.getRequests().toString());
        assertEquals(0, second.getModFetcher().getDownloadCount());
        assertEquals(first, hashTree(new File(output, "src")));
    }

    @Test
    void removedModLeavesTheOutput() throws Exception {
        addMod("mods/both.pw.toml", "both-1.0.jar", "both", "");
        addMod("mods/minimap.pw.toml", "minimap-2.0.jar", "client", "");
        materializer().materialize();
        assertTrue(new File(output, "src/mods/_CLIENT/minimap-2.0.jar").isFile());

        assertTrue(new File(pack, "mods/minimap.pw.toml").delete());
        materializer().materialize();

        assertFalse(new File(output, "src/mods/_CLIENT/minimap-2.0.jar").exists());
        assertTrue(new File(output, "src/mods/both-1.0.jar").isFile());
    }

    @Test
    void twoModsWithOneFileNameFail() throws Exception {
        addMod("mods/a.pw.toml", "same.jar", "both", "");
        addMod("mods/b.pw.toml", "same.jar", "client", "");

        IOException e = assertThrows(IOException.class, () -> materializer().materialize());
        assertTrue(e.getMessage().contains("mods/a.pw.toml") && e.getMessage().contains("mods/b.pw.toml"),
                e.getMessage());
    }

    @Test
    void clientAndServerMayHaveDifferentFilesOfOneName() throws Exception {
        addMod("config/client.pw.toml", "settings.dat", "client", "");
        addMod("config/server.pw.toml", "settings.dat", "server", "");

        materializer().materialize();

        assertTrue(new File(output, "src/config/_CLIENT/settings.dat").isFile());
        assertTrue(new File(output, "src/config/_SERVER/settings.dat").isFile());
    }

    @Test
    void optionalModBecomesAFeature() throws Exception {
        addMod("mods/shaders.pw.toml", "shaders[fabric]-1.0.jar", "client",
                "\n[option]\noptional = true\ndefault = true\ndescription = \"Pretty lighting\"\n");
        addMod("mods/both.pw.toml", "both-1.0.jar", "both", "");
        write("modpack.json", "{\"name\":\"testpack\"}");

        PackwizMaterializer.Result result = materializer().materialize();
        assertEquals(1, result.getOptionalCount());

        // The builder turns it into a feature that only covers that one file
        TestFiles.write(new File(output, "version.json"), "{\"id\":\"1.20.1\",\"libraries\":[]}".getBytes("UTF-8"));
        File upload = new File(temp, "upload");
        PackageBuilder.build(new String[]{"--version", "1", "--manifest-dest",
                new File(upload, "testpack.json").getAbsolutePath(),
                "-i", output.getAbsolutePath(), "-o", upload.getAbsolutePath()});

        JsonNode manifest = mapper.readTree(new File(upload, "testpack.json"));
        assertEquals(1, manifest.get("features").size());
        JsonNode feature = manifest.get("features").get(0);
        assertEquals("shaders[fabric]-1.0.jar", feature.get("name").asText());
        assertEquals("Pretty lighting", feature.get("description").asText());
        assertTrue(feature.get("selected").asBoolean());

        for (JsonNode task : manifest.get("tasks")) {
            boolean optional = task.get("to").asText().equals("mods/shaders[fabric]-1.0.jar");
            assertEquals(optional, task.has("when"), task.toString());
        }
    }

    @Test
    void curseforgeFileIsFoundThroughTheApi() throws Exception {
        byte[] data = publish("cdn/jei-1.0.jar", 5000);
        TestFiles.write(new File(web, "v1/mods/238222/files/4712868"),
                ("{\"data\":{\"id\":4712868,\"downloadUrl\":\"" + server.url("cdn/jei-1.0.jar") + "\"}}")
                        .getBytes("UTF-8"));
        write("mods/jei.pw.toml", "name = \"JEI\"\nfilename = \"jei-1.0.jar\"\nside = \"both\"\n\n" +
                "[download]\nhash-format = \"sha1\"\nhash = \"" + TestFiles.sha1(data) + "\"\n" +
                "mode = \"metadata:curseforge\"\n\n[update]\n[update.curseforge]\nfile-id = 4712868\n" +
                "project-id = 238222\n");

        PackwizMaterializer materializer = materializer();
        materializer.getModFetcher().setCurseforgeApiKey("test-key");
        materializer.getModFetcher().setCurseforgeApiUrl(server.getBaseUrl().toString());
        materializer.materialize();

        assertArrayEquals(data, TestFiles.read(new File(output, "src/mods/jei-1.0.jar")));
    }

    @Test
    void blockedCurseforgeFileComesFromTheVendoredFiles() throws Exception {
        byte[] data = TestFiles.randomBytes(random, 5000);
        String hash = TestFiles.sha1(data);
        // CurseForge gives no URL for mods whose authors turned third-party downloads off
        TestFiles.write(new File(web, "v1/mods/1/files/2"), "{\"data\":{\"id\":2,\"downloadUrl\":null}}".getBytes("UTF-8"));
        write("mods/blocked.pw.toml", "name = \"Blocked\"\nfilename = \"blocked mod-1.0.jar\"\n\n" +
                "[download]\nhash-format = \"sha1\"\nhash = \"" + hash + "\"\nmode = \"metadata:curseforge\"\n\n" +
                "[update]\n[update.curseforge]\nfile-id = 2\nproject-id = 1\n");

        PackwizMaterializer materializer = materializer();
        materializer.getModFetcher().setCurseforgeApiKey("test-key");
        materializer.getModFetcher().setCurseforgeApiUrl(server.getBaseUrl().toString());
        materializer.getModFetcher().setVendorUrl(server.url("vendor/").toString());

        MissingFilesException e = assertThrows(MissingFilesException.class, materializer::materialize);
        assertTrue(e.getMessage().contains("doesn't allow"), e.getMessage());
        assertTrue(e.getMessage().contains(hash + "/blocked mod-1.0.jar"), e.getMessage());
        assertEquals(1, e.getFiles().size());
        ModFetcher.MissingFileException missing = e.getFiles().get(0);
        assertTrue(missing.isBlocked());
        assertTrue(missing.isUploadNeeded());
        assertFalse(CurseforgeCheck.canCheck(missing), "CurseForge answered already");
        assertEquals("Blocked", missing.getModName());
        assertEquals("https://www.curseforge.com/projects/1", missing.getProjectPage());
        assertEquals("https://www.curseforge.com/minecraft/mc-mods/blocked/download/2", missing.getDownloadPage());

        // Once someone uploads it by hand, the build works
        TestFiles.write(new File(web, "vendor/" + hash + "/blocked mod-1.0.jar"), data);
        materializer.materialize();
        assertArrayEquals(data, TestFiles.read(new File(output, "src/mods/blocked mod-1.0.jar")));
    }

    @Test
    void failedDownloadNeedsNoUpload() throws Exception {
        TestFiles.write(new File(web, "v1/mods/1/files/2"),
                ("{\"data\":{\"id\":2,\"downloadUrl\":\"" + server.url("gone.jar") + "\"}}").getBytes("UTF-8"));
        write("mods/gone.pw.toml", "filename = \"gone.jar\"\n\n[download]\nhash-format = \"sha1\"\n" +
                "hash = \"" + TestFiles.sha1(new byte[]{1}) + "\"\nmode = \"metadata:curseforge\"\n\n" +
                "[update]\n[update.curseforge]\nfile-id = 2\nproject-id = 1\n");
        PackwizMaterializer materializer = materializer();
        materializer.getModFetcher().setCurseforgeApiKey("test-key");
        materializer.getModFetcher().setCurseforgeApiUrl(server.getBaseUrl().toString());

        MissingFilesException e = assertThrows(MissingFilesException.class, materializer::materialize);
        assertFalse(e.getFiles().get(0).isUploadNeeded(), "CurseForge lets programs download it");
    }

    @Test
    void downloadOfAPersonIsUsed() throws Exception {
        byte[] data = TestFiles.randomBytes(random, 5000);
        write("resourcepacks/pretty.pw.toml", "filename = \"pretty.zip\"\n\n[download]\nhash-format = \"sha1\"\n" +
                "hash = \"" + TestFiles.sha1(data) + "\"\nmode = \"metadata:curseforge\"\n\n" +
                "[update]\n[update.curseforge]\nfile-id = 2\nproject-id = 1\n");
        PackwizMaterializer materializer = materializer();
        materializer.getModFetcher().setCurseforgeApiKey(null);
        MissingFilesException e = assertThrows(MissingFilesException.class, materializer::materialize);
        ModFetcher.MissingFileException missing = e.getFiles().get(0);
        assertFalse(missing.isBlocked(), "CurseForge was not asked");
        assertTrue(missing.isUploadNeeded());
        assertTrue(CurseforgeCheck.canCheck(missing));
        assertEquals("https://www.curseforge.com/minecraft/texture-packs/pretty/download/2", missing.getDownloadPage());

        File other = TestFiles.write(new File(temp, "downloads/other.zip"), new byte[]{1});
        assertThrows(IOException.class, () -> materializer.getModFetcher().store(missing, other));
        assertThrows(MissingFilesException.class, materializer::materialize);

        File download = TestFiles.write(new File(temp, "downloads/pretty (1).zip"), data);
        materializer.getModFetcher().store(missing, download);
        materializer.materialize();
        assertArrayEquals(data, TestFiles.read(new File(output, "src/resourcepacks/pretty.zip")));
        assertArrayEquals(data, TestFiles.read(download), "the download stays where it is");
    }

    @Test
    void loaderIsDownloadedAndChecked() throws Exception {
        write("pack.toml", "name = \"Test Pack\"\n\n[versions]\nminecraft = \"1.20.1\"\nfabric = \"0.15.11\"\n");
        byte[] loader = publish("maven/net/fabricmc/fabric-loader/0.15.11/fabric-loader-0.15.11.jar", 9000);
        File sha1 = new File(web, "maven/net/fabricmc/fabric-loader/0.15.11/fabric-loader-0.15.11.jar.sha1");
        TestFiles.write(sha1, "0000000000000000000000000000000000000000".getBytes("UTF-8"));

        PackwizMaterializer materializer = materializer();
        materializer.getLoaderFetcher().setFabricMaven(server.url("maven/").toString());

        IOException e = assertThrows(IOException.class, materializer::materialize);
        assertTrue(e.getMessage().contains("SHA-1"), e.getMessage());

        TestFiles.write(sha1, (TestFiles.sha1(loader) + "\n").getBytes("UTF-8"));
        PackwizMaterializer.Result result = materializer.materialize();

        assertEquals(LoaderType.FABRIC, result.getLoaderType());
        assertEquals("0.15.11", result.getLoaderVersion());
        assertArrayEquals(loader, TestFiles.read(new File(output, "loaders/fabric-loader-0.15.11.jar")));
    }

    @Test
    void loaderUrls() {
        LoaderFetcher fetcher = new LoaderFetcher(cache);
        assertEquals("https://maven.minecraftforge.net/net/minecraftforge/forge/1.20.1-47.2.0/" +
                "forge-1.20.1-47.2.0-installer.jar", fetcher.getUrls(LoaderType.FORGE, "1.20.1", "47.2.0").get(0));
        assertEquals("https://maven.neoforged.net/releases/net/neoforged/neoforge/21.1.77/" +
                "neoforge-21.1.77-installer.jar", fetcher.getUrls(LoaderType.NEOFORGE, "1.21.1", "21.1.77").get(0));
        assertEquals("https://maven.neoforged.net/releases/net/neoforged/forge/1.20.1-47.1.106/" +
                "forge-1.20.1-47.1.106-installer.jar", fetcher.getUrls(LoaderType.NEOFORGE, "1.20.1", "47.1.106").get(0));
        assertEquals("https://maven.quiltmc.org/repository/release/org/quiltmc/quilt-loader/0.26.0/" +
                "quilt-loader-0.26.0.jar", fetcher.getUrls(LoaderType.QUILT, "1.20.1", "0.26.0").get(0));
    }

    @Test
    void serverVariablesGetThePackVersions() throws Exception {
        write("pack.toml", "name = \"Test Pack\"\n\n[versions]\nminecraft = \"1.20.1\"\nforge = \"47.3.0\"\n");
        byte[] installer = publish("maven/net/minecraftforge/forge/1.20.1-47.3.0/forge-1.20.1-47.3.0-installer.jar", 100);
        TestFiles.write(new File(web, "maven/net/minecraftforge/forge/1.20.1-47.3.0/forge-1.20.1-47.3.0-installer.jar.sha1"),
                TestFiles.sha1(installer).getBytes("UTF-8"));
        write("_SERVER/variables.txt", "MINECRAFT_VERSION=1.19.2\nMODLOADER=Fabric\nMODLOADER_VERSION=\"0.14\"\n" +
                "JAVA_ARGS=\"-Xmx4G -Xms4G\"\n");

        PackwizMaterializer materializer = materializer();
        materializer.getLoaderFetcher().setForgeMaven(server.url("maven/").toString());
        materializer.materialize();

        assertEquals("MINECRAFT_VERSION=1.20.1\nMODLOADER=Forge\nMODLOADER_VERSION=\"47.3.0\"\n" +
                        "JAVA_ARGS=\"-Xmx4G -Xms4G\"\n",
                new String(TestFiles.read(new File(output, "src/_SERVER/variables.txt")), "UTF-8"));
        // The pack's own copy is not touched
        assertTrue(new String(TestFiles.read(new File(pack, "_SERVER/variables.txt")), "UTF-8").contains("1.19.2"));
    }

    @Test
    void refusesToWriteOverThePack() {
        PackwizMaterializer materializer = new PackwizMaterializer(pack, temp, cache);
        IOException e = assertThrows(IOException.class, materializer::materialize);
        assertTrue(e.getMessage().contains("holds the pack folder"), e.getMessage());
    }

    @Test
    void outputInsideThePackIsNotCopiedIntoItself() throws Exception {
        addMod("mods/both.pw.toml", "both-1.0.jar", "both", "");
        File inside = new File(pack, "build");

        new PackwizMaterializer(pack, inside, cache).materialize();
        new PackwizMaterializer(pack, inside, cache).materialize();

        assertEquals(1, hashTree(new File(inside, "src")).size());
    }
}
