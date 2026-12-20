/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.model.modpack;

import com.skcraft.launcher.testutil.RangeHttpServer;
import com.skcraft.launcher.testutil.TestFiles;
import com.skcraft.launcher.testutil.TestInstallRunner;
import com.skcraft.launcher.testutil.TestPackWriter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link FileInstall} with packed and loose objects, through a real install.
 */
class FileInstallPackedTest {

    @TempDir File temp;

    private File webRoot;
    private RangeHttpServer server;
    private TestInstallRunner runner;
    private final Random random = new Random(77);

    @BeforeEach
    void setUp() throws IOException {
        webRoot = new File(temp, "www");
        webRoot.mkdirs();
        server = new RangeHttpServer(webRoot);
        runner = new TestInstallRunner(new File(temp, "instance/minecraft"), new File(temp, "launcher/temp/install"));
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    private Manifest newManifest() {
        Manifest manifest = new Manifest();
        manifest.setBaseUrl(server.url("pack.json"));
        manifest.setObjectsLocation("objects");
        manifest.setPacksLocation("packs");
        return manifest;
    }

    private FileInstall addFile(Manifest manifest, String to, byte[] data) {
        String hash = TestFiles.sha1(data);
        FileInstall file = new FileInstall();
        file.setHash(hash);
        file.setLocation(hash.substring(0, 2) + "/" + hash.substring(2, 4) + "/" + hash);
        file.setTo(to);
        file.setSize(data.length);
        file.setManifest(manifest);
        manifest.getTasks().add(file);
        return file;
    }

    private File installed(String path) {
        return new File(runner.getContentDir(), path);
    }

    @Test
    void packedObjectsComeFromThePackAndOthersFromObjects() throws Exception {
        byte[] packed = TestFiles.randomBytes(random, 3000);
        byte[] loose = TestFiles.randomBytes(random, 2000);

        TestPackWriter pack = new TestPackWriter("v1.pack");
        PackedObject object = pack.add(packed, false);
        pack.writeTo(new File(webRoot, "packs"));

        Manifest manifest = newManifest();
        addFile(manifest, "mods/packed.jar", packed);
        FileInstall looseFile = addFile(manifest, "mods/loose.jar", loose);
        TestFiles.write(new File(webRoot, "objects/" + looseFile.getLocation()), loose);
        manifest.getObjectIndex().put(TestFiles.sha1(packed), object);

        runner.install(manifest);

        assertArrayEquals(packed, TestFiles.read(installed("mods/packed.jar")));
        assertArrayEquals(loose, TestFiles.read(installed("mods/loose.jar")));
        assertEquals(1, server.getRequests("/packs/v1.pack").size());
        assertEquals(1, server.getRequests("/objects/" + looseFile.getLocation()).size());
    }

    @Test
    void sameContentAtSeveralPathsIsDownloadedOnce() throws Exception {
        byte[] data = TestFiles.text(random, 4000);
        TestPackWriter pack = new TestPackWriter("v1.pack");
        PackedObject object = pack.add(data, true);
        pack.writeTo(new File(webRoot, "packs"));

        Manifest manifest = newManifest();
        addFile(manifest, "config/a.cfg", data);
        addFile(manifest, "config/b.cfg", data);
        addFile(manifest, "config/sub/c.cfg", data);
        manifest.getObjectIndex().put(TestFiles.sha1(data), object);

        runner.install(manifest);

        for (String path : new String[]{"config/a.cfg", "config/b.cfg", "config/sub/c.cfg"}) {
            assertArrayEquals(data, TestFiles.read(installed(path)), path);
        }
        assertEquals(1, server.getRequests().size());
    }

    @Test
    void unchangedFilesAreNotDownloaded() throws Exception {
        byte[] data = TestFiles.randomBytes(random, 1000);
        TestPackWriter pack = new TestPackWriter("v1.pack");
        PackedObject object = pack.add(data, false);
        pack.writeTo(new File(webRoot, "packs"));

        Manifest manifest = newManifest();
        addFile(manifest, "mods/a.jar", data);
        manifest.getObjectIndex().put(TestFiles.sha1(data), object);

        runner.install(manifest);
        server.clearRequests();
        runner.install(manifest);

        assertTrue(server.getRequests().isEmpty());
        assertArrayEquals(data, TestFiles.read(installed("mods/a.jar")));
    }

    @Test
    void userFilesAreNotOverwritten() throws Exception {
        byte[] data = TestFiles.text(random, 500);
        TestPackWriter pack = new TestPackWriter("v1.pack");
        PackedObject object = pack.add(data, false);
        pack.writeTo(new File(webRoot, "packs"));

        Manifest manifest = newManifest();
        addFile(manifest, "options.txt", data).setUserFile(true);
        manifest.getObjectIndex().put(TestFiles.sha1(data), object);

        TestFiles.write(installed("options.txt"), "mine".getBytes("UTF-8"));
        runner.install(manifest);

        assertEquals("mine", new String(TestFiles.read(installed("options.txt")), "UTF-8"));
        assertTrue(server.getRequests().isEmpty());
    }

    @Test
    void locallyEditedFileIsKeptUntilThePackChangesIt() throws Exception {
        byte[] v1 = TestFiles.text(random, 500);
        byte[] v2 = TestFiles.text(random, 600);
        TestPackWriter pack = new TestPackWriter("all.pack");
        PackedObject o1 = pack.add(v1, false);
        PackedObject o2 = pack.add(v2, false);
        pack.writeTo(new File(webRoot, "packs"));

        Manifest first = newManifest();
        addFile(first, "config/x.cfg", v1);
        first.getObjectIndex().put(TestFiles.sha1(v1), o1);
        runner.install(first);

        // Existing launcher behaviour (unchanged by packing): the update cache only learns a
        // file's version the first time its hash differs, so the first edit is reset once...
        TestFiles.write(installed("config/x.cfg"), "edited".getBytes("UTF-8"));
        runner.install(first);
        assertArrayEquals(v1, TestFiles.read(installed("config/x.cfg")));

        // ...and from then on edits are kept while the pack's version of the file is unchanged
        TestFiles.write(installed("config/x.cfg"), "edited".getBytes("UTF-8"));
        server.clearRequests();
        runner.install(first);
        assertEquals("edited", new String(TestFiles.read(installed("config/x.cfg")), "UTF-8"));
        assertTrue(server.getRequests().isEmpty());

        // A new version that changes the file does replace it
        Manifest second = newManifest();
        addFile(second, "config/x.cfg", v2);
        second.getObjectIndex().put(TestFiles.sha1(v2), o2);
        runner.install(second);
        assertArrayEquals(v2, TestFiles.read(installed("config/x.cfg")));
    }

    @Test
    void fileOfAFeatureTurnedOffLaterIsDeleted() throws Exception {
        byte[] optional = TestFiles.randomBytes(random, 100);
        TestPackWriter pack = new TestPackWriter("v1.pack");
        PackedObject object = pack.add(optional, false);
        pack.writeTo(new File(webRoot, "packs"));

        Feature feature = new Feature("Shaders", "", true);
        Manifest manifest = newManifest();
        FileInstall file = addFile(manifest, "mods/shaders.jar", optional);
        file.setWhen(new RequireAny(feature));
        manifest.getObjectIndex().put(TestFiles.sha1(optional), object);

        runner.install(manifest);
        assertTrue(installed("mods/shaders.jar").isFile());

        feature.setSelected(false);
        runner.install(manifest);
        assertFalse(installed("mods/shaders.jar").exists());
    }

    @Test
    void fileRemovedFromTheManifestIsDeleted() throws Exception {
        byte[] a = TestFiles.randomBytes(random, 100);
        byte[] b = TestFiles.randomBytes(random, 100);
        TestPackWriter pack = new TestPackWriter("v1.pack");
        PackedObject objectA = pack.add(a, false);
        PackedObject objectB = pack.add(b, false);
        pack.writeTo(new File(webRoot, "packs"));

        Manifest first = newManifest();
        addFile(first, "mods/a.jar", a);
        addFile(first, "mods/b.jar", b);
        first.getObjectIndex().put(TestFiles.sha1(a), objectA);
        first.getObjectIndex().put(TestFiles.sha1(b), objectB);
        runner.install(first);

        Manifest second = newManifest();
        addFile(second, "mods/a.jar", a);
        second.getObjectIndex().put(TestFiles.sha1(a), objectA);
        server.clearRequests();
        runner.install(second);

        assertTrue(installed("mods/a.jar").isFile());
        assertFalse(installed("mods/b.jar").exists());
        assertTrue(server.getRequests().isEmpty());
    }

    @Test
    void featureConditionsStillApply() throws Exception {
        byte[] optional = TestFiles.randomBytes(random, 100);
        TestPackWriter pack = new TestPackWriter("v1.pack");
        PackedObject object = pack.add(optional, false);
        pack.writeTo(new File(webRoot, "packs"));

        Feature feature = new Feature("Shaders", "", false);
        feature.setSelected(false);
        Manifest manifest = newManifest();
        FileInstall file = addFile(manifest, "mods/shaders.jar", optional);
        RequireAny condition = new RequireAny();
        condition.getFeatures().add(feature);
        file.setWhen(condition);
        manifest.getObjectIndex().put(TestFiles.sha1(optional), object);

        runner.install(manifest);

        assertFalse(installed("mods/shaders.jar").exists());
        assertTrue(server.getRequests().isEmpty());
    }
}
