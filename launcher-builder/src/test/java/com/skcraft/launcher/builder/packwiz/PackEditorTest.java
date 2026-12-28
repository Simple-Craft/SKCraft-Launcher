/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.base.Joiner;
import com.google.common.io.Files;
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
 * Changes a pack with stand-ins for packwiz and Modrinth.
 */
class PackEditorTest {

    @TempDir File temp;

    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, ObjectNode> projects = new LinkedHashMap<String, ObjectNode>();
    private final Map<String, ObjectNode> versions = new LinkedHashMap<String, ObjectNode>();
    private HttpServer server;
    private File pack;
    private File scripts;
    private PackEditor editor;

    @BeforeEach
    void setUp() throws IOException {
        pack = new File(temp, "pack");
        scripts = new File(temp, "scripts");
        write(pack, "pack.toml", "name = \"Test\"\n[versions]\nminecraft = \"1.21.1\"\n");
        write(pack, "index.toml", "old\n");
        write(pack, "mods/library-forge.pw.toml", curseforge("Library", "library-1.jar"));
        write(pack, "mods/alpha.pw.toml", modrinth("Alpha", "alpha-1.jar", "id-alpha", "alpha-v1"));

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v2/", exchange -> {
            String query = URLDecoder.decode(exchange.getRequestURI().getRawQuery(), "UTF-8");
            Map<String, ObjectNode> from = exchange.getRequestURI().getPath().endsWith("/versions") ? versions : projects;
            ArrayNode found = json.createArrayNode();
            for (Map.Entry<String, ObjectNode> entry : from.entrySet()) {
                if (query.contains("\"" + entry.getKey() + "\"")) found.add(entry.getValue());
            }
            byte[] body = json.writeValueAsBytes(found);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        PackwizCommand packwiz = new PackwizCommand(Arrays.asList(
                new File(System.getProperty("java.home"), "bin/java").getPath(), "-cp",
                System.getProperty("java.class.path"), FakePackwiz.class.getName(), scripts.getAbsolutePath()));
        editor = new PackEditor(pack, packwiz,
                new ModrinthClient("http://127.0.0.1:" + server.getAddress().getPort()));
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private static void write(File dir, String path, String content) throws IOException {
        TestFiles.write(new File(dir, path), content.getBytes("UTF-8"));
    }

    private static String curseforge(String name, String filename) {
        return "name = \"" + name + "\"\nfilename = \"" + filename + "\"\nside = \"both\"\n\n[option]\noptional = true\n\n" +
                "[download]\nhash-format = \"sha1\"\nhash = \"aa\"\nmode = \"metadata:curseforge\"\n\n" +
                "[update]\n[update.curseforge]\nfile-id = 2\nproject-id = 1\n";
    }

    private static String modrinth(String name, String filename, String id, String version) {
        return "name = \"" + name + "\"\nfilename = \"" + filename + "\"\nside = \"client\"\n\n" +
                "[download]\nurl = \"https://x\"\nhash-format = \"sha512\"\nhash = \"bb\"\n\n" +
                "[update]\n[update.modrinth]\nmod-id = \"" + id + "\"\nversion = \"" + version + "\"\n";
    }

    /** Put a project on Modrinth, that packwiz adds with these other projects. */
    private JsonNode project(String slug, String title, String[] needs, String... packwizAdds) throws IOException {
        String id = "id-" + slug;
        ObjectNode version = json.createObjectNode().put("id", slug + "-v1").put("project_id", id);
        ArrayNode dependencies = version.putArray("dependencies");
        for (String need : needs) {
            dependencies.addObject().put("project_id", "id-" + need).put("dependency_type", "required");
        }
        dependencies.addObject().put("project_id", "id-unwanted").put("dependency_type", "optional");
        versions.put(slug + "-v1", version);
        ObjectNode project = json.createObjectNode().put("id", id).put("slug", slug).put("title", title);
        projects.put(id, project);

        write(scripts, id + "/mods/" + slug + ".pw.toml", modrinth(title, slug + "-1.jar", id, slug + "-v1"));
        for (String other : packwizAdds) {
            Files.copy(new File(scripts, "id-" + other + "/mods/" + other + ".pw.toml"),
                    new File(scripts, id + "/mods/" + other + ".pw.toml"));
        }
        write(scripts, id + "/output.txt", "Project \"" + title + "\" successfully added! (" + slug + "-1.jar)");
        return project;
    }

    private static String[] needs(String... slugs) {
        return slugs;
    }

    private Map<String, String> tree() throws IOException {
        Map<String, String> found = new TreeMap<String, String>();
        for (File file : Files.fileTreeTraverser().preOrderTraversal(pack)) {
            if (file.isFile()) found.put(file.getPath(), new String(TestFiles.read(file), "UTF-8"));
        }
        return found;
    }

    private static List<String> ids(List<PackEditor.Entry> entries) {
        List<String> ids = new ArrayList<String>();
        for (PackEditor.Entry entry : entries) ids.add(entry.getId());
        return ids;
    }

    private PackEditor.Entry find(String id) throws IOException {
        for (PackEditor.Entry entry : editor.list()) {
            if (entry.getId().equals(id)) return entry;
        }
        throw new AssertionError(id + " is not in the pack");
    }

    @Test
    void addsWhatDependenciesNeedAndCanBeUndone() throws Exception {
        project("deep", "Deep", needs());
        project("middle", "Middle", needs("deep"));
        JsonNode top = project("top", "Top", needs("middle", "alpha"), "middle");
        Map<String, String> before = tree();

        PackEditor.Change change = editor.addFromModrinth(top, "top-v1");
        assertEquals(Arrays.asList("deep", "middle", "top"), ids(change.getAdded()));
        assertTrue(change.getChanged().isEmpty());
        assertTrue(change.getNotes().isEmpty(), change.getNotes().toString());

        change.undo();
        assertEquals(before, tree());
    }

    @Test
    void keepsTheModsThatComeFromAnotherSite() throws Exception {
        // The same mod: once under another name, once under the same name, which packwiz writes over
        project("library", "Library", needs());
        write(pack, "mods/engine.pw.toml", curseforge("Engine", "engine-cf.jar"));
        project("engine", "Engine", needs());
        JsonNode top = project("top", "Top", needs("library", "engine"), "library", "engine");
        String library = tree().get(new File(pack, "mods/library-forge.pw.toml").getPath());
        String engine = tree().get(new File(pack, "mods/engine.pw.toml").getPath());

        PackEditor.Change change = editor.addFromModrinth(top, "top-v1");
        assertEquals(Collections.singletonList("top"), ids(change.getAdded()));
        assertTrue(change.getChanged().isEmpty());
        assertEquals(2, change.getNotes().size(), change.getNotes().toString());
        assertEquals(library, tree().get(new File(pack, "mods/library-forge.pw.toml").getPath()));
        assertEquals(engine, tree().get(new File(pack, "mods/engine.pw.toml").getPath()));
    }

    @Test
    void refusesAModThatIsInThePackAlready() throws Exception {
        JsonNode library = project("library", "Library [NeoForge]", needs());
        Map<String, String> before = tree();
        IOException e = assertThrows(IOException.class, () -> editor.addFromModrinth(library, "library-v1"));
        assertTrue(e.getMessage().contains("in the pack already"), e.getMessage());

        // CurseForge: only what packwiz wrote says which mod it is
        write(scripts, "https___cf_library/mods/library.pw.toml", curseforge("Library", "library-2.jar"));
        write(scripts, "https___cf_library/output.txt", "Project \"Library\" successfully added! (library-2.jar)");
        assertThrows(IOException.class, () -> editor.addFromCurseforge("https://cf/library"));
        write(scripts, "https___cf_alpha/mods/alpha.pw.toml", curseforge("Alpha", "alpha-2.jar"));
        write(scripts, "https___cf_alpha/output.txt", "Project \"Alpha\" successfully added! (alpha-2.jar)");
        assertThrows(IOException.class, () -> editor.addFromCurseforge("https://cf/alpha"));
        assertEquals(before, tree());
    }

    @Test
    void failureLeavesThePackAsItWas() throws Exception {
        JsonNode broken = project("broken", "Broken", needs());
        assertTrue(new File(scripts, "id-broken/output.txt").delete());
        write(scripts, "id-broken/mods/alpha.pw.toml", "half written");
        write(scripts, "id-broken/index.toml", "half written");
        Map<String, String> before = tree();

        IOException e = assertThrows(IOException.class, () -> editor.addFromModrinth(broken, "broken-v1"));
        assertTrue(e.getMessage().contains("Failed to add project"), e.getMessage());
        assertEquals(before, tree());
    }

    @Test
    void updateTellsWhatChangedAndWhatWentWrong() throws Exception {
        projects.put("id-new", json.createObjectNode().put("id", "id-new").put("slug", "new").put("title", "New"));
        ObjectNode version = json.createObjectNode().put("id", "alpha-v2").put("project_id", "id-alpha");
        version.putArray("dependencies").addObject().put("project_id", "id-new").put("dependency_type", "required");
        versions.put("alpha-v2", version);
        write(scripts, "update/mods/alpha.pw.toml", modrinth("Alpha", "alpha-2.jar", "id-alpha", "alpha-v2"));
        write(scripts, "update/output.txt", "Checking for updates...\nFailed to check updates for Library: no version");

        PackEditor.Change change = editor.update(null);
        assertEquals(Collections.singletonList("alpha"), ids(change.getChanged()));
        assertEquals("alpha-1.jar", change.getPrevious().get("mods/alpha.pw.toml").getMod().getFilename());
        assertEquals("alpha-2.jar", change.getChanged().get(0).getMod().getFilename());
        assertEquals("Failed to check updates for Library: no version\nAlpha needs New, which is not in the pack.",
                Joiner.on('\n').join(change.getNotes()));
    }

    @Test
    void sideAndPinKeepTheRestOfTheFile() throws Exception {
        String before = tree().get(new File(pack, "mods/library-forge.pw.toml").getPath());
        editor.setSide(Collections.singletonList(find("library-forge")), "server");
        PackEditor.Change change = editor.setPinned(Collections.singletonList(find("library-forge")), true);
        assertEquals(1, change.getChanged().size());
        assertTrue(find("library-forge").getMod().isPin());
        assertEquals("server", find("library-forge").getMod().getSide());
        assertTrue(find("library-forge").getMod().isOptional());

        editor.setPinned(Collections.singletonList(find("library-forge")), false);
        editor.setSide(Collections.singletonList(find("library-forge")), "both");
        assertEquals(before, tree().get(new File(pack, "mods/library-forge.pw.toml").getPath()));
        assertTrue(editor.setPinned(Collections.singletonList(find("alpha")), false).isEmpty());
    }

    @Test
    void removes() throws Exception {
        PackEditor.Change change = editor.remove(Collections.singletonList(find("alpha")));
        assertEquals(Collections.singletonList("alpha"), ids(change.getRemoved()));
        assertEquals(Collections.singletonList("library-forge"), ids(editor.list()));
        change.undo();
        assertEquals(2, editor.list().size());
    }

    @Test
    void addsAndReplacesAFileOfAPerson() throws Exception {
        Map<String, String> before = tree();
        PackEditor.Change change = editor.addFile("My \"Own\" Mod", "own-1.jar", "aa11", "https://cdn/aa11/own-1.jar", "client");
        assertEquals(Collections.singletonList("my-own-mod"), ids(change.getAdded()));
        PackwizMod mod = find("my-own-mod").getMod();
        assertEquals("My \"Own\" Mod", mod.getName());
        assertEquals("client", mod.getSide());
        assertEquals("sha1", mod.getDownload().getHashFormat());

        // A newer file under the same name keeps the other settings
        String path = "mods/my-own-mod.pw.toml";
        write(pack, path, tree().get(new File(pack, path).getPath()) + "\n[option]\noptional = true\n");
        change = editor.addFile("My Own Mod", "own-$2.jar", "bb22", "https://cdn/bb22/own-$2.jar", "both");
        assertEquals(Collections.singletonList("my-own-mod"), ids(change.getChanged()));
        assertTrue(change.getAdded().isEmpty());
        mod = find("my-own-mod").getMod();
        assertEquals("own-$2.jar", mod.getFilename());
        assertEquals("https://cdn/bb22/own-$2.jar", mod.getDownload().getUrl());
        assertEquals("bb22", mod.getDownload().getHash());
        assertEquals("both", mod.getSide());
        assertTrue(mod.isOptional());

        // Mods from a site are not replaced, and two files can't have the same name
        assertThrows(IOException.class, () -> editor.addFile("Alpha", "x.jar", "cc", "https://cdn/x", "both"));
        assertThrows(IOException.class, () -> editor.addFile("Other", "alpha-1.jar", "cc", "https://cdn/x", "both"));
        editor.remove(Collections.singletonList(find("my-own-mod")));
        assertEquals(before.keySet(), tree().keySet());
    }

    @Test
    void readsTheNameFromTheJar() throws Exception {
        assertEquals("Neo Name", JarName.find(jar("a-1.0.jar", "META-INF/neoforge.mods.toml",
                "modLoader=\"javafml\"\n[[mods]]\nmodId=\"a\"\ndisplayName=\"Neo Name\"\n")));
        assertEquals("Fabric Name", JarName.find(jar("b-1.0.jar", "fabric.mod.json", "{\"name\": \"Fabric Name\"}")));
        assertEquals("my-mod", JarName.find(jar("my-mod-1.21.1-2.0.jar", "META-INF/mods.toml",
                "[[mods]]\ndisplayName=\"${mod_name}\"\n")));
        assertEquals("broken", JarName.find(jar("broken-v3.jar", "fabric.mod.json", "{")));
        write(temp, "text.jar", "not a jar");
        assertThrows(IOException.class, () -> JarName.find(new File(temp, "text.jar")));
    }

    private File jar(String filename, String path, String content) throws IOException {
        File file = new File(temp, filename);
        try (java.util.zip.ZipOutputStream out = new java.util.zip.ZipOutputStream(new java.io.FileOutputStream(file))) {
            out.putNextEntry(new java.util.zip.ZipEntry(path));
            out.write(content.getBytes("UTF-8"));
        }
        return file;
    }

}
