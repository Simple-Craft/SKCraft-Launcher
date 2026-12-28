/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import com.google.common.hash.Hashing;
import com.google.common.io.Files;
import com.skcraft.launcher.builder.PackageBuilder;
import com.skcraft.launcher.builder.PublishedFiles;
import com.skcraft.launcher.testutil.RangeHttpServer;
import com.skcraft.launcher.testutil.TestFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Builds that don't download the mods that are published already. They have to give
 * the same manifests and pack files as builds that download everything.
 */
class PublishedModsTest {

    @TempDir File temp;

    private final Random random = new Random(11);
    private File pack;
    private File web;
    private File live;
    private File hashes;
    private RangeHttpServer server;
    private int runs;

    @BeforeEach
    void setUp() throws IOException {
        pack = new File(temp, "pack");
        web = new File(temp, "web");
        live = new File(temp, "live");
        hashes = new File(temp, "hashes.json");
        web.mkdirs();
        live.mkdirs();
        server = new RangeHttpServer(web);
        write("pack.toml", "name = \"Test\"\nversion = \"1\"\n\n[versions]\nminecraft = \"1.20.1\"\n");
        write("config/a.cfg", "a=1\n");
        mod("both", "both", "sha512");
        mod("old-hash", "both", "sha1");
        mod("minimap", "client", "sha512");
        mod("perf", "server", "sha256");
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    private void write(String path, String content) throws IOException {
        TestFiles.write(new File(pack, path), content.getBytes("UTF-8"));
    }

    private void mod(String name, String side, String format) throws IOException {
        byte[] data = TestFiles.randomBytes(random, 3000 + random.nextInt(3000));
        TestFiles.write(new File(web, name + ".jar"), data);
        write("mods/" + name + ".pw.toml", "name = \"" + name + "\"\nfilename = \"" + name + ".jar\"\nside = \"" +
                side + "\"\n[download]\nurl = \"" + server.getBaseUrl() + name + ".jar\"\nhash-format = \"" + format +
                "\"\nhash = \"" + ModFetcher.hashFunction(format).hashBytes(data) + "\"\n");
    }

    private void setSide(String name, String side) throws IOException {
        File file = new File(pack, "mods/" + name + ".pw.toml");
        write("mods/" + name + ".pw.toml",
                PackImporter.setSide(new String(TestFiles.read(file), "UTF-8"), side));
    }

    /** Which mods were downloaded since the last time this was asked. */
    private Set<String> downloads() {
        Set<String> paths = new TreeSet<String>();
        for (RangeHttpServer.Request request : server.getRequests()) {
            paths.add(request.path.substring(request.path.lastIndexOf('/') + 1));
        }
        server.clearRequests();
        return paths;
    }

    private static Set<String> set(String... values) {
        return new TreeSet<String>(Arrays.asList(values));
    }

    /** Build both manifests like a build server: with an empty cache, and only the published manifests. */
    private File build(String version, boolean skipPublished) throws Exception {
        File dir = new File(temp, "run-" + runs++);
        File project = new File(dir, "project");
        File out = new File(dir, "out");
        out.mkdirs();
        for (File file : live.listFiles()) {
            Files.copy(file, new File(out, file.getName()));
        }

        PackwizMaterializer materializer = new PackwizMaterializer(pack, project, new File(dir, "cache"));
        materializer.setHashes(KnownHashes.load(hashes));
        if (skipPublished) {
            materializer.setPublishedObjects(PublishedFiles.readManifests(live));
        }
        materializer.materialize();
        TestFiles.write(new File(project, "version.json"), "{\"id\":\"1.20.1\",\"libraries\":[]}".getBytes("UTF-8"));

        for (String side : new String[]{"client", "server"}) {
            PackageBuilder.build(new String[]{"--version", version, "--side", side, "--name", "test",
                    "--manifest-dest", new File(out, side + ".json").getAbsolutePath(),
                    "-i", project.getAbsolutePath(), "-o", out.getAbsolutePath()});
        }
        return out;
    }

    private void publish(File out) throws IOException {
        for (String name : new String[]{"client.json", "server.json"}) {
            Files.copy(new File(out, name), new File(live, name));
        }
    }

    private static Map<String, String> hashTree(File dir, String prefix) throws IOException {
        Map<String, String> found = new TreeMap<String, String>();
        for (File file : dir.listFiles()) {
            if (file.isDirectory()) {
                found.putAll(hashTree(file, prefix + file.getName() + "/"));
            } else {
                found.put(prefix + file.getName(), TestFiles.sha1(file));
            }
        }
        return found;
    }

    @Test
    void givesTheSameBuildWithoutDownloadingPublishedMods() throws Exception {
        publish(build("1", false));
        assertEquals(set("both.jar", "old-hash.jar", "minimap.jar", "perf.jar"), downloads());

        // Nothing changed: nothing is downloaded, and nothing is packed
        File same = build("2", true);
        assertEquals(set(), downloads());
        assertEquals(set("index.json"), new TreeSet<String>(Arrays.asList(new File(same, "packs").list())));

        // One mod is new, one changed, one is gone, and a config changed
        mod("added", "both", "sha512");
        mod("both", "both", "sha512");
        assertTrue(new File(pack, "mods/perf.pw.toml").delete());
        write("config/a.cfg", "a=2\n");
        File partial = build("3", true);
        assertEquals(set("added.jar", "both.jar"), downloads());
        File full = build("3", false);

        Map<String, String> files = hashTree(partial, "");
        assertEquals(hashTree(full, ""), files);
        assertEquals(4, files.size(), "two manifests, one new pack and the index: " + files);
    }

    @Test
    void modThatMovesFromPlayersToTheServerIsFound() throws Exception {
        publish(build("1", false));
        String published = Files.toString(new File(live, "client.json"), com.google.common.base.Charsets.UTF_8);
        downloads();

        setSide("minimap", "server");
        File out = build("2", true);

        assertEquals(set(), downloads());
        String manifest = Files.toString(new File(out, "server.json"), com.google.common.base.Charsets.UTF_8);
        assertTrue(manifest.contains("mods/minimap.jar"));
        String hash = Files.hash(new File(web, "minimap.jar"), Hashing.sha1()).toString();
        assertTrue(manifest.contains(hash) && published.contains(hash));
        assertEquals(set("index.json"), new TreeSet<String>(Arrays.asList(new File(out, "packs").list())));
    }

    @Test
    void withoutKnownHashesModsAreDownloaded() throws Exception {
        publish(build("1", false));
        downloads();
        assertTrue(hashes.delete());

        File out = build("2", true);

        // Only the mod with a SHA-1 in its .pw.toml can be looked up
        assertEquals(set("both.jar", "minimap.jar", "perf.jar"), downloads());
        assertEquals(set("index.json"), new TreeSet<String>(Arrays.asList(new File(out, "packs").list())));
        build("3", true);
        assertEquals(set(), downloads());
    }

    @Test
    void placeholdersAreNeverPacked() throws Exception {
        publish(build("1", false));
        build("2", true);
        File project = new File(temp, "run-1/project");
        assertEquals(0, new File(project, "src/mods/both.jar").length());

        for (String option : new String[]{"--repack", "--loose-objects"}) {
            File out = new File(temp, "refused" + option);
            assertThrows(IOException.class, () -> PackageBuilder.build(new String[]{"--version", "3", option,
                    "--manifest-dest", new File(out, "client.json").getAbsolutePath(),
                    "-i", project.getAbsolutePath(), "-o", out.getAbsolutePath()}), option);
            assertFalse(new File(out, "client.json").exists());
        }

        // A full run into the same folder has the real files again
        new PackwizMaterializer(pack, project, new File(temp, "cache")).materialize();
        assertFalse(new File(project, PublishedFiles.FILENAME).exists());
        assertTrue(new File(project, "src/mods/both.jar").length() > 0);
    }

}
