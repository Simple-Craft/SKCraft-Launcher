/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.toml.TomlMapper;
import com.google.common.base.Strings;
import com.skcraft.launcher.testutil.TestFiles;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Finds CurseForge mods on a stand-in for Modrinth.
 */
class ModrinthCheckTest {

    private static final String SHA1 = Strings.repeat("a", 40);
    private static final String SHA512 = Strings.repeat("b", 128);

    @TempDir File temp;

    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, ObjectNode> projects = new LinkedHashMap<String, ObjectNode>();
    private final Map<String, ArrayNode> versions = new LinkedHashMap<String, ArrayNode>();
    private HttpServer server;

    @BeforeEach
    void setUp() throws IOException {
        write("pack.toml", "name = \"Test\"\n[versions]\nminecraft = \"1.21.1\"\nneoforge = \"21.1.1\"\n");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v2/", exchange -> {
            String path = exchange.getRequestURI().getPath().substring(4);
            String query = URLDecoder.decode(Strings.nullToEmpty(exchange.getRequestURI().getRawQuery()), "UTF-8");
            Object answer = answer(path, query);
            byte[] body = json.writeValueAsBytes(answer);
            exchange.sendResponseHeaders(answer != null ? 200 : 404, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private Object answer(String path, String query) {
        if (path.equals("version_files")) {
            ObjectNode found = json.createObjectNode();
            for (ArrayNode list : versions.values()) {
                list.forEach(v -> v.get("files").forEach(f -> found.set(f.at("/hashes/sha1").asText(), v)));
            }
            return found;
        }
        ArrayNode list = json.createArrayNode();
        if (path.equals("projects")) {
            projects.values().stream().filter(p -> query.contains("\"" + p.get("slug").asText() + "\"")).forEach(list::add);
            return list;
        }
        if (path.equals("search")) {
            projects.values().forEach(list::add);
            return json.createObjectNode().set("hits", list);
        }
        for (Map.Entry<String, ArrayNode> entry : versions.entrySet()) {
            if (path.equals("project/" + entry.getKey() + "/version")) {
                return query.contains("[\"1.21.1\"]") && query.contains("[\"neoforge\"]") ? entry.getValue() : list;
            }
            for (com.fasterxml.jackson.databind.JsonNode version : entry.getValue()) {
                if (path.equals("version/" + version.get("id").asText())) return version;
            }
        }
        return null;
    }

    private void onModrinth(String slug, String title, String version, String filename, String sha1) {
        String id = "id-" + slug;
        projects.put(slug, json.createObjectNode().put("id", id).put("project_id", id).put("slug", slug).put("title", title));
        ObjectNode node = json.createObjectNode().put("id", version).put("project_id", id)
                .put("date_published", "2026-01-0" + (versions.containsKey(id) ? 2 : 1));
        ObjectNode file = node.putArray("files").addObject().put("url", "https://cdn/" + filename)
                .put("filename", filename).put("primary", true);
        file.putObject("hashes").put("sha1", sha1).put("sha512", SHA512);
        versions.computeIfAbsent(id, k -> json.createArrayNode()).add(node);
    }

    private File write(String path, String content) throws IOException {
        return TestFiles.write(new File(temp, path), content.getBytes("UTF-8"));
    }

    private File curseforge(String name, String title, String filename, String sha1) throws IOException {
        return write("mods/" + name + ".pw.toml", "name = \"" + title + "\"\nfilename = \"" + filename +
                "\"\nside = \"client\"\npin = true\n\n[option]\noptional = true\ndescription = \"Nice\"\n\n" +
                "[download]\nhash-format = \"sha1\"\nhash = \"" + sha1 + "\"\nmode = \"metadata:curseforge\"\n\n" +
                "[update]\n[update.curseforge]\nfile-id = 2\nproject-id = 1\n");
    }

    private String run(boolean apply, String... switches) throws Exception {
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        return ModrinthCheck.run(new ModrinthCheck(temp, new ModrinthClient(url)), apply, Arrays.asList(switches));
    }

    private static String text(File file) throws IOException {
        return new String(TestFiles.read(file), "UTF-8");
    }

    @Test
    void exactFileMovesAndKeepsItsSettings() throws Exception {
        File file = curseforge("alpha", "Alpha", "alpha-cf.jar", SHA1);
        File other = curseforge("beta", "Beta", "beta-1.jar", Strings.repeat("c", 40));
        onModrinth("alpha-mod", "Alpha", "v1", "alpha-mr.jar", SHA1);
        onModrinth("beta", "Beta", "v2", "beta-2.jar", Strings.repeat("d", 40));
        String before = text(file);
        String otherBefore = text(other);

        String report = run(false);
        assertTrue(report.contains("1 have the same file on Modrinth, 1 may be there"), report);
        assertEquals(before, text(file), "a check changes nothing");

        run(true);

        PackwizMod mod = new TomlMapper().readValue(file, PackwizMod.class);
        assertEquals("alpha-cf.jar", mod.getFilename(), "the name in the mods folder stays");
        assertEquals("client", mod.getSide());
        assertTrue(mod.isOptional());
        assertTrue(text(file).contains("pin = true"));
        assertNull(mod.getCurseforge());
        assertNull(mod.getDownload().getMode());
        assertEquals("https://cdn/alpha-mr.jar", mod.getDownload().getUrl());
        assertEquals(SHA512, mod.getDownload().getHash());
        assertEquals("id-alpha-mod", mod.getUpdate().getModrinth().getModId());
        assertEquals("v1", mod.getUpdate().getModrinth().getVersion());
        assertEquals(otherBefore, text(other), "a possible match is left to a person");
    }

    @Test
    void possibleMatchesAreFoundByNameAndSwitchedOnRequest() throws Exception {
        File file = curseforge("gamma-neoforge", "Gamma [NeoForge]", "gamma-1.jar", SHA1);
        curseforge("lonely", "Lonely", "lonely.jar", Strings.repeat("e", 40));
        onModrinth("gamma", "Gamma", "old", "gamma-1.jar", Strings.repeat("d", 40));
        onModrinth("gamma", "Gamma", "new", "gamma-2.jar", Strings.repeat("f", 40));

        String report = run(true);
        assertTrue(report.contains("0 have the same file on Modrinth, 1 may be there with another file, and 1 were not"), report);
        assertTrue(report.contains("same file name | old |"), report);

        run(false, "gamma-neoforge=new");
        PackwizMod mod = new TomlMapper().readValue(file, PackwizMod.class);
        assertEquals("gamma-2.jar", mod.getFilename());
        assertEquals("new", mod.getUpdate().getModrinth().getVersion());
        assertEquals("client", mod.getSide());
    }

    @Test
    void unknownNameChangesNothing() throws Exception {
        File file = curseforge("alpha", "Alpha", "alpha.jar", SHA1);
        onModrinth("alpha", "Alpha", "v1", "alpha.jar", SHA1);
        String before = text(file);

        assertThrows(IOException.class, () -> run(true, "alhpa"));
        assertEquals(before, text(file));
    }

}
