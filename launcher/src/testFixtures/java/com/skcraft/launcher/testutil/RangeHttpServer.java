/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.testutil;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.*;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A small HTTP server for tests that serves files from a directory and supports
 * single byte ranges ({@code Range: bytes=a-b}), like a CDN does.
 *
 * <p>It can be told to misbehave: ignore ranges, cut responses short or fail the
 * first few requests. Every request is recorded so tests can count them.</p>
 */
public class RangeHttpServer implements Closeable {

    private static final Pattern RANGE = Pattern.compile("bytes=(\\d+)-(\\d*)");

    private final File root;
    private final HttpServer server;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final List<Request> requests = Collections.synchronizedList(new ArrayList<Request>());

    private volatile boolean ignoreRanges;
    private volatile long truncateAfter = -1;
    private final AtomicInteger truncateCount = new AtomicInteger();
    private final AtomicInteger failCount = new AtomicInteger();

    public RangeHttpServer(File root) throws IOException {
        this.root = root;
        this.server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        this.server.createContext("/", new Handler());
        this.server.setExecutor(executor);
        this.server.start();
    }

    public URL getBaseUrl() {
        try {
            return new URL("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        } catch (MalformedURLException e) {
            throw new RuntimeException(e);
        }
    }

    public URL url(String path) {
        try {
            return new URL(getBaseUrl(), path);
        } catch (MalformedURLException e) {
            throw new RuntimeException(e);
        }
    }

    /** Answer range requests with the whole file and a 200, like a server without range support. */
    public RangeHttpServer setIgnoreRanges(boolean ignoreRanges) {
        this.ignoreRanges = ignoreRanges;
        return this;
    }

    /** Close the next {@code count} responses after {@code bytes} bytes of body. */
    public RangeHttpServer truncateNext(int count, long bytes) {
        this.truncateAfter = bytes;
        this.truncateCount.set(count);
        return this;
    }

    /** Answer the next {@code count} requests with a 500. */
    public RangeHttpServer failNext(int count) {
        this.failCount.set(count);
        return this;
    }

    public List<Request> getRequests() {
        synchronized (requests) {
            return new ArrayList<Request>(requests);
        }
    }

    public List<Request> getRequests(String pathSuffix) {
        List<Request> matching = new ArrayList<Request>();
        for (Request request : getRequests()) {
            if (request.path.endsWith(pathSuffix)) {
                matching.add(request);
            }
        }
        return matching;
    }

    public void clearRequests() {
        requests.clear();
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }

    /**
     * A request the server received.
     */
    public static class Request {
        public final String method;
        public final String path;
        public final String range;
        public final int status;

        Request(String method, String path, String range, int status) {
            this.method = method;
            this.path = path;
            this.range = range;
            this.status = status;
        }

        @Override
        public String toString() {
            return method + " " + path + (range != null ? " [" + range + "]" : "") + " -> " + status;
        }
    }

    private class Handler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            try {
                serve(exchange);
            } finally {
                exchange.close();
            }
        }

        private void serve(HttpExchange exchange) throws IOException {
            String path = URLDecoder.decode(exchange.getRequestURI().getRawPath(), "UTF-8");
            String range = exchange.getRequestHeaders().getFirst("Range");
            String method = exchange.getRequestMethod();

            if (failCount.getAndDecrement() > 0) {
                record(method, path, range, 500);
                exchange.sendResponseHeaders(500, -1);
                return;
            }

            File file = new File(root, path).getCanonicalFile();
            if (!file.getPath().startsWith(root.getCanonicalPath()) || !file.isFile()) {
                record(method, path, range, 404);
                exchange.sendResponseHeaders(404, -1);
                return;
            }

            long fileLength = file.length();
            long start = 0;
            long end = fileLength - 1;
            int status = 200;

            exchange.getResponseHeaders().set("Accept-Ranges", "bytes");
            exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");

            if (range != null && !ignoreRanges) {
                Matcher m = RANGE.matcher(range.trim());
                if (!m.matches()) {
                    record(method, path, range, 416);
                    exchange.sendResponseHeaders(416, -1);
                    return;
                }
                start = Long.parseLong(m.group(1));
                if (!m.group(2).isEmpty()) {
                    end = Math.min(Long.parseLong(m.group(2)), fileLength - 1);
                }
                if (start > end || start >= fileLength) {
                    exchange.getResponseHeaders().set("Content-Range", "bytes */" + fileLength);
                    record(method, path, range, 416);
                    exchange.sendResponseHeaders(416, -1);
                    return;
                }
                status = 206;
                exchange.getResponseHeaders().set("Content-Range",
                        "bytes " + start + "-" + end + "/" + fileLength);
            }

            long length = end - start + 1;
            record(method, path, range, status);

            if ("HEAD".equals(method)) {
                exchange.sendResponseHeaders(status, -1);
                return;
            }

            long limit = length;
            if (truncateCount.getAndDecrement() > 0) {
                limit = Math.min(length, truncateAfter);
            }

            exchange.sendResponseHeaders(status, length);
            OutputStream out = exchange.getResponseBody();
            RandomAccessFile raf = new RandomAccessFile(file, "r");
            try {
                raf.seek(start);
                byte[] buffer = new byte[16 * 1024];
                long left = limit;
                while (left > 0) {
                    int read = raf.read(buffer, 0, (int) Math.min(buffer.length, left));
                    if (read == -1) break;
                    out.write(buffer, 0, read);
                    left -= read;
                }
                out.flush();
            } finally {
                raf.close();
            }

            if (limit < length) {
                // Drop the connection mid-body
                throw new IOException("Truncated response on purpose");
            }
        }

        private void record(String method, String path, String range, int status) {
            requests.add(new Request(method, path, range, status));
        }
    }
}
