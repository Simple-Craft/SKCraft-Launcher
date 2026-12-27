/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.install;

import com.skcraft.launcher.install.packed.PackSliceWriter;
import com.skcraft.launcher.install.packed.PackedObjectHandle;
import com.skcraft.launcher.install.packed.RangePlanner;
import com.skcraft.launcher.model.modpack.PackedObject;
import com.skcraft.launcher.testutil.RangeHttpServer;
import com.skcraft.launcher.testutil.TestFiles;
import com.skcraft.launcher.testutil.TestPackWriter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Downloads packed objects from a real (local) HTTP server.
 */
class HttpDownloaderPackedTest {

    @TempDir File temp;

    private File webRoot;
    private File downloadDir;
    private RangeHttpServer server;
    private URL packsUrl;

    @BeforeEach
    void setUp() throws IOException {
        webRoot = new File(temp, "www");
        downloadDir = new File(temp, "download");
        webRoot.mkdirs();
        server = new RangeHttpServer(webRoot);
        packsUrl = server.url("packs/");
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    private HttpDownloader newDownloader() {
        HttpDownloader downloader = new HttpDownloader(downloadDir);
        downloader.setRetryDelay(10);
        return downloader;
    }

    /** A pack of objects with known content. */
    private static class Fixture {
        final TestPackWriter writer;
        final Map<String, byte[]> contents = new LinkedHashMap<String, byte[]>();

        Fixture(String name) {
            writer = new TestPackWriter(name);
        }

        String add(byte[] data, boolean deflate) throws IOException {
            String hash = TestFiles.sha1(data);
            if (!contents.containsKey(hash)) {
                writer.add(data, deflate);
                contents.put(hash, data);
            }
            return hash;
        }

        PackedObject object(String hash) {
            return writer.getObjects().get(hash);
        }
    }

    private Fixture buildPack(String name, long seed, int count) throws IOException {
        Random random = new Random(seed);
        Fixture fixture = new Fixture(name);
        for (int i = 0; i < count; i++) {
            if (random.nextInt(4) == 0) {
                fixture.add(TestFiles.text(random, 100 + random.nextInt(5000)), true);
            } else {
                fixture.add(TestFiles.randomBytes(random, 1 + random.nextInt(20000)), false);
            }
            if (random.nextInt(5) == 0) {
                fixture.writer.filler(random.nextInt(3000));
            }
        }
        fixture.writer.writeTo(new File(webRoot, "packs"));
        return fixture;
    }

    @ParameterizedTest
    @ValueSource(longs = {1, 2, 3, 4, 5})
    void downloadsRandomSubsetsCorrectly(long seed) throws Exception {
        Fixture pack = buildPack("a.pack", seed, 80);
        Random random = new Random(seed * 31);

        HttpDownloader downloader = newDownloader();
        downloader.setRangePlanner(new RangePlanner(2000, 100_000));
        Map<String, PackedObjectHandle> handles = new HashMap<String, PackedObjectHandle>();
        for (String hash : pack.contents.keySet()) {
            if (random.nextBoolean()) {
                handles.put(hash, downloader.downloadPacked(packsUrl, hash, pack.object(hash), hash));
            }
        }

        downloader.execute();

        for (Map.Entry<String, PackedObjectHandle> entry : handles.entrySet()) {
            assertArrayEquals(pack.contents.get(entry.getKey()), TestFiles.read(entry.getValue().getFile()));
        }

        // Every request is a range request against the pack, one per planned range
        for (RangeHttpServer.Request request : server.getRequests()) {
            assertEquals("/packs/a.pack", request.path);
            assertNotNull(request.range);
            assertEquals(206, request.status);
        }
        assertTrue(server.getRequests().size() <= handles.size());
    }

    @Test
    void neighbouringObjectsAreFetchedInOneRequest() throws Exception {
        Fixture pack = buildPack("a.pack", 99, 0);
        Random random = new Random(5);
        List<String> hashes = new ArrayList<String>();
        for (int i = 0; i < 200; i++) {
            hashes.add(pack.add(TestFiles.randomBytes(random, 1000), false));
        }
        pack.writer.writeTo(new File(webRoot, "packs"));

        HttpDownloader downloader = newDownloader();
        for (String hash : hashes) {
            downloader.downloadPacked(packsUrl, hash, pack.object(hash), hash);
        }
        downloader.execute();

        assertEquals(1, server.getRequests().size(), "200 neighbouring objects should take one request");
        assertEquals("bytes=0-199999", server.getRequests().get(0).range);
    }

    @Test
    void objectsFromSeveralPacks() throws Exception {
        Fixture a = buildPack("a.pack", 10, 20);
        Fixture b = buildPack("b.pack", 11, 20);

        HttpDownloader downloader = newDownloader();
        Map<String, PackedObjectHandle> handles = new HashMap<String, PackedObjectHandle>();
        for (Fixture fixture : Arrays.asList(a, b)) {
            for (String hash : fixture.contents.keySet()) {
                handles.put(hash, downloader.downloadPacked(packsUrl, hash, fixture.object(hash), hash));
            }
        }
        downloader.execute();

        for (Fixture fixture : Arrays.asList(a, b)) {
            for (String hash : fixture.contents.keySet()) {
                assertArrayEquals(fixture.contents.get(hash), TestFiles.read(handles.get(hash).getFile()));
            }
        }
        assertFalse(server.getRequests("/a.pack").isEmpty());
        assertFalse(server.getRequests("/b.pack").isEmpty());
    }

    @Test
    void sameHashRequestedTwiceIsDownloadedOnceAndShared() throws Exception {
        Fixture pack = buildPack("a.pack", 20, 3);
        String hash = pack.contents.keySet().iterator().next();

        HttpDownloader downloader = newDownloader();
        PackedObjectHandle first = downloader.downloadPacked(packsUrl, hash, pack.object(hash), "one");
        PackedObjectHandle second = downloader.downloadPacked(packsUrl, hash.toUpperCase(), pack.object(hash), "two");

        assertSame(first, second);
        assertEquals(2, first.getReferenceCount());

        downloader.execute();
        assertEquals(1, server.getRequests().size());
        assertArrayEquals(pack.contents.get(hash), TestFiles.read(first.getFile()));
    }

    @Test
    void alreadyDownloadedObjectsAreNotFetchedAgain() throws Exception {
        Fixture pack = buildPack("a.pack", 30, 10);

        HttpDownloader first = newDownloader();
        for (String hash : pack.contents.keySet()) {
            first.downloadPacked(packsUrl, hash, pack.object(hash), hash);
        }
        first.execute();
        server.clearRequests();

        HttpDownloader second = newDownloader();
        for (String hash : pack.contents.keySet()) {
            second.downloadPacked(packsUrl, hash, pack.object(hash), hash);
        }
        second.execute();

        assertTrue(server.getRequests().isEmpty(), "unexpected requests: " + server.getRequests());
    }

    @Test
    void emptyObjectsNeedNoRequest() throws Exception {
        PackedObject empty = new PackedObject("a.pack", 0, 0, 0, PackedObject.COMPRESSION_NONE);

        HttpDownloader downloader = newDownloader();
        PackedObjectHandle handle = downloader.downloadPacked(packsUrl, PackSliceWriter.EMPTY_SHA1, empty, "empty");
        downloader.execute();

        assertTrue(handle.getFile().isFile());
        assertEquals(0, handle.getFile().length());
        assertTrue(server.getRequests().isEmpty());
    }

    @Test
    void serverThatIgnoresRangesStillWorks() throws Exception {
        Fixture pack = buildPack("a.pack", 40, 30);
        server.setIgnoreRanges(true);

        HttpDownloader downloader = newDownloader();
        downloader.setRangePlanner(new RangePlanner(0, 10_000));
        List<String> wanted = new ArrayList<String>(pack.contents.keySet()).subList(10, 20);
        Map<String, PackedObjectHandle> handles = new HashMap<String, PackedObjectHandle>();
        for (String hash : wanted) {
            handles.put(hash, downloader.downloadPacked(packsUrl, hash, pack.object(hash), hash));
        }
        downloader.execute();

        for (String hash : wanted) {
            assertArrayEquals(pack.contents.get(hash), TestFiles.read(handles.get(hash).getFile()));
        }
        assertEquals(200, server.getRequests().get(0).status);
    }

    @Test
    void retriesAfterServerErrors() throws Exception {
        Fixture pack = buildPack("a.pack", 50, 10);
        server.failNext(2);

        HttpDownloader downloader = newDownloader();
        Map<String, PackedObjectHandle> handles = new HashMap<String, PackedObjectHandle>();
        for (String hash : pack.contents.keySet()) {
            handles.put(hash, downloader.downloadPacked(packsUrl, hash, pack.object(hash), hash));
        }
        downloader.execute();

        for (String hash : pack.contents.keySet()) {
            assertArrayEquals(pack.contents.get(hash), TestFiles.read(handles.get(hash).getFile()));
        }
        assertEquals(3, server.getRequests().size());
    }

    @Test
    void truncatedResponseIsResumedFromTheFirstMissingObject() throws Exception {
        Fixture pack = buildPack("a.pack", 99, 0);
        Random random = new Random(60);
        List<String> hashes = new ArrayList<String>();
        for (int i = 0; i < 10; i++) {
            hashes.add(pack.add(TestFiles.randomBytes(random, 1000), false));
        }
        pack.writer.writeTo(new File(webRoot, "packs"));
        server.truncateNext(1, 3500);

        HttpDownloader downloader = newDownloader();
        Map<String, PackedObjectHandle> handles = new HashMap<String, PackedObjectHandle>();
        for (String hash : hashes) {
            handles.put(hash, downloader.downloadPacked(packsUrl, hash, pack.object(hash), hash));
        }
        downloader.execute();

        for (String hash : hashes) {
            assertArrayEquals(pack.contents.get(hash), TestFiles.read(handles.get(hash).getFile()));
        }

        List<RangeHttpServer.Request> requests = server.getRequests();
        assertEquals(2, requests.size(), requests.toString());
        assertEquals("bytes=0-9999", requests.get(0).range);
        // Objects 0-2 were complete, so the retry starts at object 3
        assertEquals("bytes=3000-9999", requests.get(1).range);
    }

    @Test
    void failsWhenRetriesRunOut() throws Exception {
        Fixture pack = buildPack("a.pack", 70, 5);
        server.failNext(100);

        HttpDownloader downloader = newDownloader();
        downloader.setTryCount(2);
        for (String hash : pack.contents.keySet()) {
            downloader.downloadPacked(packsUrl, hash, pack.object(hash), hash);
        }

        IOException e = assertThrows(IOException.class, downloader::execute);
        assertTrue(e.getMessage().contains("could not be completed"), e.getMessage());
        assertEquals(2, server.getRequests().size());
    }

    @Test
    void corruptPackFails() throws Exception {
        Fixture pack = buildPack("a.pack", 80, 5);
        // Damage the pack on the server
        File packFile = new File(webRoot, "packs/a.pack");
        byte[] bytes = TestFiles.read(packFile);
        bytes[0] ^= 0xFF; // the first object always starts at offset 0
        TestFiles.write(packFile, bytes);

        HttpDownloader downloader = newDownloader();
        for (String hash : pack.contents.keySet()) {
            downloader.downloadPacked(packsUrl, hash, pack.object(hash), hash);
        }

        assertThrows(IOException.class, downloader::execute);
    }

    @Test
    void truncatedPackOnTheServerFailsAtOnceAndSaysSo() throws Exception {
        Fixture pack = buildPack("a.pack", 85, 5);
        // An upload that stopped partway: the pack on the server ends before its last object
        File packFile = new File(webRoot, "packs/a.pack");
        byte[] bytes = TestFiles.read(packFile);
        String last = null;
        for (String hash : pack.contents.keySet()) {
            if (last == null || pack.object(hash).getOffset() > pack.object(last).getOffset()) {
                last = hash;
            }
        }
        long cut = pack.object(last).getOffset();
        TestFiles.write(packFile, Arrays.copyOf(bytes, (int) cut));

        HttpDownloader downloader = newDownloader();
        downloader.setRangePlanner(new RangePlanner(0, 100_000));
        downloader.downloadPacked(packsUrl, last, pack.object(last), last);

        IOException e = assertThrows(IOException.class, downloader::execute);
        assertTrue(e.getMessage().contains("is only " + cut + " bytes"), e.getMessage());
        assertTrue(e.getMessage().contains("upload it again"), e.getMessage());
        // Asking again would get the same answer
        assertEquals(1, server.getRequests().size(), server.getRequests().toString());
        assertEquals(416, server.getRequests().get(0).status);
    }

    @Test
    void missingPackFails() throws Exception {
        PackedObject object = new PackedObject("missing.pack", 0, 10, 10, PackedObject.COMPRESSION_NONE);

        HttpDownloader downloader = newDownloader();
        downloader.setTryCount(1);
        downloader.downloadPacked(packsUrl, "dddddddddddddddddddddddddddddddddddddddd", object, "x");

        assertThrows(IOException.class, downloader::execute);
        assertEquals(404, server.getRequests().get(0).status);
    }

    @Test
    void looseAndPackedDownloadsWorkTogether() throws Exception {
        Fixture pack = buildPack("a.pack", 90, 5);
        byte[] loose = TestFiles.randomBytes(new Random(1), 5000);
        TestFiles.write(new File(webRoot, "objects/loose.bin"), loose);

        HttpDownloader downloader = newDownloader();
        File looseFile = downloader.download(server.url("objects/loose.bin"), "k", loose.length, "loose");
        Map<String, PackedObjectHandle> handles = new HashMap<String, PackedObjectHandle>();
        for (String hash : pack.contents.keySet()) {
            handles.put(hash, downloader.downloadPacked(packsUrl, hash, pack.object(hash), hash));
        }
        downloader.execute();

        assertArrayEquals(loose, TestFiles.read(looseFile));
        for (String hash : pack.contents.keySet()) {
            assertArrayEquals(pack.contents.get(hash), TestFiles.read(handles.get(hash).getFile()));
        }
        assertEquals(1.0, downloader.getProgress(), 0.0001);
    }

    @Test
    void parsesContentRange() throws Exception {
        assertEquals(100, HttpDownloader.parseContentRangeStart("bytes 100-199/1000"));
        assertEquals(0, HttpDownloader.parseContentRangeStart("bytes 0-0/*"));
        assertThrows(IOException.class, () -> HttpDownloader.parseContentRangeStart(null));
        assertThrows(IOException.class, () -> HttpDownloader.parseContentRangeStart("items 1-2/3"));
    }
}
