/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.creator;

import com.google.common.io.Files;
import com.skcraft.launcher.builder.BuilderConfig;
import com.skcraft.launcher.creator.controller.task.PackBuilder;
import com.skcraft.launcher.creator.controller.task.PackPreparer;
import com.skcraft.launcher.creator.controller.task.ProblemChecker;
import com.skcraft.launcher.creator.model.creator.Pack;
import com.skcraft.launcher.creator.model.creator.Workspace;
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
 * Opens a packwiz pack of a modpack repository in a workspace.
 */
class PackwizPackTest {

    @TempDir File temp;

    private final Random random = new Random(5);
    private File web;
    private File repository;
    private File packDir;
    private RangeHttpServer server;

    @BeforeEach
    void setUp() throws IOException {
        web = new File(temp, "web");
        web.mkdirs();
        server = new RangeHttpServer(web);
        repository = new File(temp, "repository");
        packDir = new File(repository, "packs/my-pack");
        write("config.json", "{\"cdnHost\": \"" + server.getBaseUrl() + "\", \"prefix\": \"live\"}");
        write("packs/my-pack/pack.toml", "name = \"From packwiz\"\n[versions]\nminecraft = \"1.20.1\"\n");
        write("packs/my-pack/config/a.cfg", "a=1\n");
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    private void write(String path, String content) throws IOException {
        TestFiles.write(new File(repository, path), content.getBytes("UTF-8"));
    }

    private byte[] mod(String name, String source) throws IOException {
        byte[] data = TestFiles.randomBytes(random, 4000);
        write("packs/my-pack/mods/" + name + ".pw.toml", "name = \"" + name + "\"\nfilename = \"" + name +
                ".jar\"\nside = \"both\"\n[download]\nhash-format = \"sha1\"\nhash = \"" + TestFiles.sha1(data) + "\"\n" +
                source);
        return data;
    }

    private byte[] downloadable(String name) throws IOException {
        byte[] data = mod(name, "url = \"" + server.getBaseUrl() + name + ".jar\"\n");
        TestFiles.write(new File(web, name + ".jar"), data);
        return data;
    }

    private byte[] curseforge(String name) throws IOException {
        return mod(name, "mode = \"metadata:curseforge\"\n[update.curseforge]\nfile-id = 2\nproject-id = 1\n");
    }

    private Pack open() {
        Workspace workspace = new Workspace();
        workspace.setDirectory(repository);
        Pack pack = new Pack();
        pack.setLocation("packs/my-pack");
        pack.setWorkspace(workspace);
        workspace.getPacks().add(pack);
        pack.load();
        return pack;
    }

    private PackPreparer prepare(Pack pack, String cache) throws Exception {
        PackPreparer preparer = new PackPreparer(pack, new File(temp, cache));
        preparer.call();
        return preparer;
    }

    private static Map<String, String> tree(File dir) throws IOException {
        Map<String, String> found = new TreeMap<String, String>();
        for (File file : Files.fileTreeTraverser().preOrderTraversal(dir)) {
            found.put(file.getPath(), file.isFile() ? TestFiles.sha1(file) : "folder");
        }
        return found;
    }

    @Test
    void opensAndBuildsWithoutTouchingThePackFolder() throws Exception {
        byte[] alpha = downloadable("alpha");
        Map<String, String> before = tree(packDir);

        Pack pack = open();
        assertTrue(pack.isPackwiz());
        assertTrue(pack.exists());
        assertTrue(pack.isLoaded());
        assertEquals("From packwiz", pack.getCachedConfig().getName());
        assertEquals("1.20.1", pack.getCachedConfig().getGameVersion());

        PackPreparer preparer = prepare(pack, "cache");
        assertEquals(1, preparer.getProgress());
        assertArrayEquals(alpha, TestFiles.read(new File(pack.getModsDir(), "alpha.jar")));
        assertTrue(new File(pack.getSourceDir(), "config/a.cfg").isFile());
        assertEquals(1, new ProblemChecker(pack).call().size(), "only that there is no mod loader");

        TestFiles.write(new File(pack.getProjectDir(), "version.json"),
                "{\"id\":\"1.20.1\",\"libraries\":[]}".getBytes("UTF-8"));
        PackBuilder builder = new PackBuilder(pack, new File(temp, "out"), "1", "my-pack.json", false, true);
        builder.call();
        String manifest = new String(TestFiles.read(builder.getManifestFile()), "UTF-8");
        assertTrue(manifest.contains("mods/alpha.jar"), manifest);
        assertTrue(builder.getUploadSummary().contains("Don't upload"));

        assertEquals(before, tree(packDir));
    }

    @Test
    void getsPublishedModsWithoutACurseforgeKey() throws Exception {
        byte[] alpha = downloadable("alpha");
        byte[] beta = curseforge("beta");

        // Not published yet, so the only copy is a vendored one
        File vendored = TestFiles.write(new File(web, "live/vendor/" + TestFiles.sha1(beta) + "/beta.jar"), beta);
        Pack pack = open();
        prepare(pack, "cache-1");
        TestFiles.write(new File(pack.getProjectDir(), "version.json"),
                "{\"id\":\"1.20.1\",\"libraries\":[]}".getBytes("UTF-8"));
        new PackBuilder(pack, new File(web, "live"), "1", "my-pack.json", false, true).call();
        assertTrue(vendored.delete());

        prepare(pack, "cache-2");
        assertArrayEquals(alpha, TestFiles.read(new File(pack.getModsDir(), "alpha.jar")));
        assertArrayEquals(beta, TestFiles.read(new File(pack.getModsDir(), "beta.jar")));

        // A mod that nobody has published yet is named in the error
        curseforge("gamma");
        IOException e = assertThrows(IOException.class, () -> prepare(pack, "cache-2"));
        assertTrue(e.getMessage().contains("gamma.jar"), e.getMessage());
        assertFalse(e.getMessage().contains("beta.jar"), e.getMessage());
    }

    @Test
    void changedSettingsKeepTheGameVersionOfPackToml() throws Exception {
        write("packs/my-pack/modpack.json", "{\"name\": \"own-name\", \"gameVersion\": \"1.7.10\"}");
        BuilderConfig config = open().readConfig();
        assertEquals("own-name", config.getName());
        assertEquals("From packwiz", config.getTitle());
        assertEquals("1.20.1", config.getGameVersion());
    }

    @Test
    void brokenPackIsNotLoaded() throws Exception {
        write("packs/my-pack/pack.toml", "name = ");
        assertFalse(open().isLoaded());
    }

    @Test
    void otherPacksKeepTheirOwnFolder() throws Exception {
        assertTrue(new File(packDir, "pack.toml").delete());
        write("packs/my-pack/modpack.json", "{\"name\": \"plain\", \"gameVersion\": \"1.7.10\"}");
        Pack pack = open();
        assertFalse(pack.isPackwiz());
        assertEquals(pack.getDirectory(), pack.getProjectDir());
        assertTrue(new File(packDir, "src").isDirectory());
        new PackPreparer(pack, new File(temp, "cache")).call();
        assertEquals("plain", pack.getCachedConfig().getName());
    }

}
