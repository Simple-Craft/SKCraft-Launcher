/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder;

import com.skcraft.launcher.testutil.RangeHttpServer;
import com.skcraft.launcher.testutil.TestFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The loader's libraries are downloaded once and then come from the cache.
 */
class LibraryCacheTest {

    private static final String PATH = "com/example/lib/1.0/lib-1.0.jar";

    @TempDir File temp;

    private void build(String name, File cache) throws Exception {
        File out = new File(temp, name);
        PackageBuilder.build(new String[]{"--version", "1", "--manifest-dest",
                new File(out, "test.json").getAbsolutePath(), "-i", new File(temp, "project").getAbsolutePath(),
                "-o", out.getAbsolutePath(), "--libraries-cache", cache.getAbsolutePath()});
    }

    @Test
    void cachedLibraryIsCheckedAndReused() throws Exception {
        File web = new File(temp, "web");
        File cache = new File(temp, "cache");
        byte[] library = TestFiles.randomBytes(new Random(3), 4000);
        TestFiles.write(new File(web, PATH), library);

        try (RangeHttpServer server = new RangeHttpServer(web)) {
            TestFiles.write(new File(temp, "project/modpack.json"),
                    "{\"name\":\"test\",\"gameVersion\":\"1.20.1\"}".getBytes("UTF-8"));
            TestFiles.write(new File(temp, "project/version.json"),
                    "{\"id\":\"1.20.1\",\"libraries\":[],\"arguments\":{\"game\":[],\"jvm\":[]}}".getBytes("UTF-8"));
            TestFiles.write(new File(temp, "project/src/a.txt"), "a".getBytes("UTF-8"));
            File loader = TestFiles.write(new File(temp, "project/loaders/loader.jar"), new byte[0]);
            try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(loader))) {
                zip.putNextEntry(new ZipEntry("install_profile.json"));
                zip.write("{\"spec\":0,\"minecraft\":\"1.20.1\",\"data\":{},\"processors\":[],\"libraries\":[]}"
                        .getBytes("UTF-8"));
                zip.putNextEntry(new ZipEntry("version.json"));
                zip.write(("{\"id\":\"loader\",\"arguments\":{\"game\":[]},\"libraries\":[{\"name\":" +
                        "\"com.example:lib:1.0\",\"downloads\":{\"artifact\":{\"path\":\"" + PATH + "\",\"url\":\"" +
                        server.getBaseUrl() + PATH + "\",\"sha1\":\"" + TestFiles.sha1(library) +
                        "\",\"size\":4000}}}]}").getBytes("UTF-8"));
            }

            build("first", cache);
            assertEquals(1, server.getRequests().size());
            assertArrayEquals(library, TestFiles.read(new File(cache, PATH)));

            build("second", cache);
            assertEquals(1, server.getRequests().size(), "the second build takes it from the cache");
            assertArrayEquals(library, TestFiles.read(new File(temp, "second/libraries/" + PATH)));

            // A damaged copy is not used, and gets replaced
            TestFiles.write(new File(cache, PATH), "damaged".getBytes("UTF-8"));
            build("third", cache);
            assertEquals(2, server.getRequests().size());
            assertArrayEquals(library, TestFiles.read(new File(temp, "third/libraries/" + PATH)));
            assertArrayEquals(library, TestFiles.read(new File(cache, PATH)));
        }
    }

}
