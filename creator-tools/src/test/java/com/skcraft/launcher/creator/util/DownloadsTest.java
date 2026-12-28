/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.creator.util;

import com.google.common.hash.Hashing;
import com.google.common.io.ByteStreams;
import com.skcraft.launcher.builder.packwiz.ModFetcher;
import com.skcraft.launcher.builder.packwiz.ModFetcher.MissingFileException;
import com.skcraft.launcher.builder.packwiz.PackwizMod;
import com.skcraft.launcher.testutil.TestFiles;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Finding the mods that a person downloads, and uploading them.
 */
class DownloadsTest {

    @TempDir File temp;
    private final Random random = new Random(7);

    private MissingFileException missing(String name, byte[] data, String format) throws Exception {
        PackwizMod mod = new PackwizMod();
        mod.setFilename(name);
        mod.getDownload().setHashFormat(format);
        mod.getDownload().setHash(ModFetcher.hashFunction(format).hashBytes(data).toString());
        ModFetcher fetcher = new ModFetcher(new File(temp, "cache"));
        return assertThrows(MissingFileException.class, () -> fetcher.fetch(mod, "mods/" + name + ".pw.toml"));
    }

    @Test
    void findsDownloadsByTheirContents() throws Exception {
        byte[] first = TestFiles.randomBytes(random, 3000);
        byte[] second = TestFiles.randomBytes(random, 3000);
        MissingFileException a = missing("a.jar", first, "sha1");
        MissingFileException b = missing("b.jar", second, "sha512");
        DownloadWatcher watcher = new DownloadWatcher(Arrays.asList(a, b));
        File dir = new File(temp, "downloads");
        assertTrue(watcher.scan(dir).isEmpty(), "the folder doesn't exist");

        // It was there before, under the name of a second download
        File early = TestFiles.write(new File(dir, "a (1).jar"), first);
        TestFiles.write(new File(dir, "b.jar"), new byte[]{1, 2, 3});
        TestFiles.write(new File(dir, "b.jar.crdownload"), second);
        assertEquals(Collections.singletonMap(a, early), watcher.scan(dir));
        assertTrue(watcher.scan(dir).isEmpty(), "only given once, and unfinished downloads are not used");

        // The browser writes the rest of the file
        File late = TestFiles.write(new File(dir, "b.jar"), second);
        assertEquals(Collections.singletonMap(b, late), watcher.scan(dir));

        watcher.lookAgain(b, late);
        assertEquals(Collections.singletonMap(b, late), watcher.scan(dir));
    }

    @Test
    void uploadsWithTheToken() throws Exception {
        byte[] data = TestFiles.randomBytes(random, 300000);
        File file = TestFiles.write(new File(temp, "mod.jar"), data);
        Map<String, byte[]> stored = new HashMap<String, byte[]>();
        List<String> problems = new ArrayList<String>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = ByteStreams.toByteArray(exchange.getRequestBody());
            String path = exchange.getRequestURI().getRawPath();
            int code = 200;
            String answer = "{\"name\":\"alice\",\"maxBytes\":1000000,\"stored\":" + stored.containsKey(path) + "}";
            if (!"Bearer alice.secret".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                code = 401;
                answer = "{\"error\":\"This upload token is not valid\"}";
            } else if (exchange.getRequestMethod().equals("PUT")) {
                String sha256 = exchange.getRequestHeaders().getFirst("X-SHA256");
                if (!Hashing.sha256().hashBytes(body).toString().equals(sha256)) problems.add("X-SHA256");
                if (path.contains("refused")) {
                    code = 422;
                    answer = "{\"error\":\"This is not the right file\"}";
                } else {
                    code = 201;
                    stored.put(path, body);
                }
            } else if (path.equals("/moved/whoami")) {
                code = 302;
                exchange.getResponseHeaders().set("Location", "/whoami");
            }
            exchange.sendResponseHeaders(code, answer.length());
            exchange.getResponseBody().write(answer.getBytes("UTF-8"));
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            UploadClient client = new UploadClient(url + "/", " alice.secret ");
            assertEquals("alice", client.whoAmI());

            List<Double> progress = new ArrayList<Double>();
            assertTrue(client.upload(file, "aa", "my mod+1.jar", progress::add));
            assertArrayEquals(data, stored.get("/vendor/aa/my%20mod%2B1.jar"));
            assertEquals(1.0, progress.get(progress.size() - 1));
            assertFalse(client.upload(file, "aa", "my mod+1.jar", progress::add), "it was there already");
            assertTrue(problems.isEmpty());

            assertEquals("This is not the right file", assertThrows(IOException.class,
                    () -> client.upload(file, "refused", "mod.jar", p -> {})).getMessage());
            File large = TestFiles.write(new File(temp, "large.jar"), new byte[1000001]);
            assertTrue(assertThrows(IOException.class, () -> client.upload(large, "bb", "large.jar", p -> {}))
                    .getMessage().contains("larger than the 1 MB"));
            assertEquals("This upload token is not valid", assertThrows(IOException.class,
                    () -> new UploadClient(url, "alice.wrong").whoAmI()).getMessage());
            assertThrows(IOException.class, () -> new UploadClient(url + "/moved", "alice.secret").whoAmI(),
                    "the token is not sent on to another address");
        } finally {
            server.stop(0);
        }
        for (String address : new String[]{"", "example.com", "http://example.com", "ftp://127.0.0.1", "https://"}) {
            assertThrows(IOException.class, () -> new UploadClient(address, "alice.secret"), address);
        }
        assertThrows(IOException.class, () -> new UploadClient("https://example.com", " "));
    }

}
