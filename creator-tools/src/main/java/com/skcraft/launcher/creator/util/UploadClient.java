/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.creator.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.base.Strings;
import com.google.common.hash.Hashing;
import com.google.common.io.ByteStreams;
import com.google.common.io.Files;
import com.skcraft.launcher.builder.packwiz.ModFetcher;
import lombok.NonNull;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.function.DoubleConsumer;

/**
 * Sends mods that a program can't download to the upload script (see upload-script/), which stores them.
 */
public class UploadClient {

    private static final int CONNECT_TIMEOUT = 30 * 1000;
    private static final int READ_TIMEOUT = 5 * 60 * 1000;

    private final String url;
    private final String token;

    /**
     * @throws IOException if the address can't be used, with a message for the person who gave it
     */
    public UploadClient(@NonNull String url, @NonNull String token) throws IOException {
        this.url = checkUrl(url);
        this.token = token.trim();
        if (this.token.isEmpty()) throw new IOException("There is no upload token.");
        // Anything else could not be in a header
        if (!this.token.matches("[\\x21-\\x7e]+")) throw new IOException("The upload token has characters that can't be in one.");
    }

    /** The token must not be sent where others can read it, so only a local test can do without https. */
    private static String checkUrl(String address) throws IOException {
        address = address.trim().replaceAll("/+$", "");
        try {
            URL url = new URL(address);
            boolean local = "http".equals(url.getProtocol()) && "127.0.0.1".equals(url.getHost());
            if (("https".equals(url.getProtocol()) || local) && !url.getHost().isEmpty()) return address;
        } catch (MalformedURLException ignored) {
        }
        throw new IOException("The upload address has to start with https://");
    }

    /**
     * @return the name of the person that the token is for
     */
    public String whoAmI() throws IOException {
        return request("GET", "/whoami").path("name").asText();
    }

    /**
     * Store a file, unless it is stored already.
     *
     * @param hash the hash that its .pw.toml has
     * @param progress is told how much was sent, from 0 to 1
     * @return false if the file was stored already
     */
    public boolean upload(@NonNull File file, @NonNull String hash, @NonNull String filename,
                          @NonNull DoubleConsumer progress) throws IOException, InterruptedException {
        String path = "/vendor/" + hash + "/" + ModFetcher.encodePath(filename);
        JsonNode state = request("GET", path);
        if (state.path("stored").asBoolean()) return false;
        long length = file.length();
        if (length > state.path("maxBytes").asLong(Long.MAX_VALUE)) {
            throw new IOException(filename + " is larger than the " + state.path("maxBytes").asLong() / 1000000 +
                    " MB that can be uploaded.");
        }

        HttpURLConnection conn = open("PUT", path);
        try {
            conn.setRequestProperty("X-SHA256", Files.hash(file, Hashing.sha256()).toString());
            conn.setRequestProperty("Content-Type", "application/java-archive");
            conn.setFixedLengthStreamingMode(length);
            conn.setDoOutput(true);

            IOException broken = null;
            try (InputStream in = new FileInputStream(file); OutputStream out = conn.getOutputStream()) {
                byte[] buffer = new byte[64 * 1024];
                long sent = 0;
                for (int read; (read = in.read(buffer)) >= 0; ) {
                    if (Thread.interrupted()) throw new InterruptedException();
                    out.write(buffer, 0, read);
                    sent += read;
                    progress.accept(sent / (double) length);
                }
            } catch (IOException e) {
                broken = e;
            }
            try {
                read(conn);
            } catch (Refused e) {
                throw e;
            } catch (IOException e) {
                throw broken != null ? broken : e;
            }
            if (broken != null) throw broken;
            return true;
        } finally {
            conn.disconnect();
        }
    }

    private JsonNode request(String method, String path) throws IOException {
        HttpURLConnection conn = open(method, path);
        try {
            return read(conn);
        } finally {
            conn.disconnect();
        }
    }

    private HttpURLConnection open(String method, String path) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url + path).openConnection();
        conn.setRequestMethod(method);
        conn.setRequestProperty("User-Agent", "modpack-tools");
        conn.setRequestProperty("Authorization", "Bearer " + token);
        conn.setInstanceFollowRedirects(false); // Another server must not get the token
        conn.setUseCaches(false);
        conn.setConnectTimeout(CONNECT_TIMEOUT);
        conn.setReadTimeout(READ_TIMEOUT);
        return conn;
    }

    /** The upload script answered that it won't do it. */
    private static class Refused extends IOException {
        private Refused(String message) {
            super(message);
        }
    }

    private static JsonNode read(HttpURLConnection conn) throws IOException {
        int code = conn.getResponseCode();
        JsonNode answer = null;
        try (InputStream in = code < 400 ? conn.getInputStream() : conn.getErrorStream()) {
            if (in != null) answer = new ObjectMapper().readTree(ByteStreams.toByteArray(in));
        } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
            // Not the upload script, or an error page of the host
        }
        if (code >= 200 && code < 300 && answer != null && answer.isObject()) return answer;
        String message = answer != null ? Strings.emptyToNull(answer.path("error").asText("")) : null;
        throw new Refused(message != null ? message : "The upload address gave an unexpected answer (HTTP " + code + ").");
    }

}
