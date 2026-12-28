/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.dataformat.toml.TomlMapper;
import com.google.common.base.Charsets;
import com.google.common.base.Joiner;
import com.google.common.base.Strings;
import com.google.common.io.Files;
import lombok.Data;
import lombok.Getter;
import lombok.NonNull;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Changes the mods of a packwiz pack.
 *
 * <p>Every change either works, or leaves the pack as it was. packwiz itself doesn't know that a
 * mod from one site can be in the pack from the other, so after it adds a mod this takes
 * out the second copies that it brought along.</p>
 */
public class PackEditor {

    private static final String[] PACK_FILES = {PackwizPack.FILENAME, PackwizPack.INDEX_FILENAME};
    private static final Pattern ADDED = Pattern.compile("^Project \".*\" successfully added! \\((.*)\\)$");
    /** Dependencies can have dependencies. This only stops a loop that never ends. */
    private static final int MAX_ROUNDS = 10;

    private final TomlMapper toml = new TomlMapper();
    @Getter private final File packDir;
    private final PackwizCommand packwiz;
    private final ModrinthClient modrinth;

    public PackEditor(@NonNull File packDir, @NonNull PackwizCommand packwiz, @NonNull ModrinthClient modrinth) {
        this.packDir = packDir;
        this.packwiz = packwiz;
        this.modrinth = modrinth;
    }

    /** One .pw.toml of the pack. */
    @Data
    public static class Entry {
        private final File file;
        /** The path in the pack folder, with forward slashes. */
        private final String path;
        private final PackwizMod mod;

        /** The name that packwiz knows it by. */
        public String getId() {
            String name = file.getName();
            return name.substring(0, name.length() - PackwizMod.FILE_SUFFIX.length());
        }

        public String getTitle() {
            return !Strings.isNullOrEmpty(mod.getName()) ? mod.getName() : getId();
        }

        String getModrinthId() {
            PackwizMod.Update update = mod.getUpdate();
            return update != null && update.getModrinth() != null ? update.getModrinth().getModId() : null;
        }
    }

    /** What a change did. */
    public class Change {
        private final Snapshot before;
        @Getter private final List<Entry> added = new ArrayList<Entry>();
        @Getter private final List<Entry> removed = new ArrayList<Entry>();
        /** The mods with another file or setting, as they are now. */
        @Getter private final List<Entry> changed = new ArrayList<Entry>();
        /** Each entry of {@link #changed} as it was, by its path. */
        @Getter private final Map<String, Entry> previous = new HashMap<String, Entry>();
        /** What a person should know or check. */
        @Getter private final List<String> notes = new ArrayList<String>();

        private Change(Snapshot before) {
            this.before = before;
        }

        public boolean isEmpty() {
            return added.isEmpty() && removed.isEmpty() && changed.isEmpty();
        }

        /** Put the pack back as it was before this change. */
        public void undo() throws IOException {
            before.restore();
        }
    }

    private interface Action {
        void run(Change change) throws IOException, InterruptedException;
    }

    /** The files that packwiz writes, as they were. */
    private class Snapshot {
        private final Map<File, byte[]> files = new LinkedHashMap<File, byte[]>();
        private final List<Entry> entries;

        private Snapshot() throws IOException {
            entries = list();
            for (File file : editedFiles()) {
                files.put(file, Files.toByteArray(file));
            }
        }

        private boolean isChanged(File file) throws IOException {
            byte[] content = files.get(file);
            return content != null && (!file.isFile() || !Arrays.equals(content, Files.toByteArray(file)));
        }

        private void restore() throws IOException {
            for (File file : editedFiles()) {
                if (!files.containsKey(file)) delete(file);
            }
            for (Map.Entry<File, byte[]> entry : files.entrySet()) {
                if (isChanged(entry.getKey())) restore(entry.getKey());
            }
        }

        private void restore(File file) throws IOException {
            Files.createParentDirs(file);
            Files.write(files.get(file), file);
        }
    }

    // ------------------------------------------------------------------------
    // Reading
    // ------------------------------------------------------------------------

    public PackwizPack readPack() throws IOException {
        return toml.readValue(new File(packDir, PackwizPack.FILENAME), PackwizPack.class);
    }

    /** Read every .pw.toml of the pack, in order of path. */
    public List<Entry> list() throws IOException {
        List<File> files = new ArrayList<File>();
        findMods(packDir, files);
        List<Entry> entries = new ArrayList<Entry>();
        for (File file : files) {
            String path = packDir.toURI().relativize(file.toURI()).getPath();
            try {
                entries.add(new Entry(file, path, toml.readValue(file, PackwizMod.class)));
            } catch (IOException e) {
                throw new IOException("Could not read " + path + ": " + e.getMessage(), e);
            }
        }
        return entries;
    }

    private static void findMods(File dir, List<File> found) {
        File[] files = dir.listFiles();
        if (files == null) return;
        Arrays.sort(files);
        for (File file : files) {
            if (file.isDirectory()) {
                if (!file.getName().startsWith(".")) findMods(file, found);
            } else if (file.getName().endsWith(PackwizMod.FILE_SUFFIX)) {
                found.add(file);
            }
        }
    }

    private List<File> editedFiles() {
        List<File> files = new ArrayList<File>();
        findMods(packDir, files);
        for (String name : PACK_FILES) {
            File file = new File(packDir, name);
            if (file.isFile()) files.add(file);
        }
        return files;
    }

    // ------------------------------------------------------------------------
    // Changing
    // ------------------------------------------------------------------------

    /**
     * Add a project from Modrinth, and what it needs.
     *
     * @param project the project, with its id or project_id, slug and title
     * @param versionId the version to add
     */
    public Change addFromModrinth(@NonNull JsonNode project, @NonNull String versionId)
            throws IOException, InterruptedException {
        String id = project.path("project_id").asText(project.path("id").asText());
        for (Entry entry : list()) {
            if (id.equals(entry.getModrinthId()) || entry.getId().equals(project.path("slug").asText())
                    || ModrinthCheck.sameName(entry.getTitle(), project.path("title").asText())) {
                throw alreadyAdded(entry);
            }
        }
        return add("modrinth", "add", "--project-id", id, "--version-id", versionId);
    }

    /**
     * Add a mod from CurseForge, and what it needs.
     *
     * @param url the address of the mod's page, or of one of its files
     */
    public Change addFromCurseforge(@NonNull String url) throws IOException, InterruptedException {
        Change change = add("curseforge", "add", url);
        change.getNotes().add("CurseForge doesn't say whether a mod is for players or servers, so its mods are set " +
                "to both. Set the side of a mod that only works in the game itself to client.");
        return change;
    }

    /**
     * Find the file that was added by hand before under a name, so that a newer one replaces it.
     *
     * @return the older file, or null if there is none
     * @throws IOException if the pack has the mod in another way, so the file can't be added
     */
    public Entry findReplaced(@NonNull String name, @NonNull String filename) throws IOException {
        String path = filePath(name);
        Entry replaced = null;
        for (Entry entry : list()) {
            boolean sameName = entry.getPath().equalsIgnoreCase(path) || ModrinthCheck.sameName(entry.getTitle(), name);
            // Only a file that was added by hand has nothing to update it from
            if (sameName && entry.getMod().getUpdate() == null && replaced == null) {
                replaced = entry;
            } else if (sameName || filename.equalsIgnoreCase(entry.getMod().getFilename())) {
                throw alreadyAdded(entry);
            }
        }
        return replaced;
    }

    private static String filePath(String name) {
        return "mods/" + PackImporter.slugify(name) + PackwizMod.FILE_SUFFIX;
    }

    /**
     * Add a jar that isn't on a mod site, or replace the one that was added under this name before.
     *
     * @param url where the jar can be downloaded
     */
    public Change addFile(@NonNull final String name, @NonNull final String filename, @NonNull final String sha1,
                          @NonNull final String url, @NonNull final String side) throws IOException, InterruptedException {
        final Entry replaced = findReplaced(name, filename);
        return change(new Action() {
            @Override
            public void run(Change change) throws IOException {
                String content;
                File file;
                if (replaced == null) {
                    file = new File(packDir, filePath(name));
                    content = "name = " + PackImporter.quote(name) + "\nfilename = " + PackImporter.quote(filename) +
                            "\nside = " + PackImporter.quote(side) + "\n\n[download]\nurl = " + PackImporter.quote(url) +
                            "\nhash-format = \"sha1\"\nhash = " + PackImporter.quote(sha1) + "\n";
                } else {
                    // Keep the rest, such as whether the mod is optional
                    file = replaced.getFile();
                    content = Files.toString(file, Charsets.UTF_8);
                    content = PackImporter.setValue(content, "side", PackImporter.quote(side));
                    content = replaceValue(content, "filename", filename);
                    content = replaceValue(content, "url", url);
                    content = replaceValue(content, "hash-format", "sha1");
                    content = replaceValue(content, "hash", sha1);
                }
                PackwizMod mod = toml.readValue(content, PackwizMod.class);
                if (!filename.equals(mod.getFilename()) || !url.equals(mod.getDownload().getUrl())
                        || !sha1.equals(mod.getDownload().getHash())) {
                    throw new IOException("Could not change " + file.getName() + ". Remove the mod and add it again.");
                }
                Files.createParentDirs(file);
                Files.write(content, file, Charsets.UTF_8);
                change.getNotes().add("Nobody knows what this file needs. If the game says that a mod is missing, add it too.");
                change.getNotes().add("Update All can't update this file. Add the newer file with the same name instead.");
            }
        });
    }

    private static String replaceValue(String content, String key, String value) {
        return Pattern.compile("(?m)^[ \\t]*" + Pattern.quote(key) + "[ \\t]*=.*$").matcher(content)
                .replaceAll(Matcher.quoteReplacement(key + " = " + PackImporter.quote(value)));
    }

    private static IOException alreadyAdded(Entry entry) {
        return new IOException(entry.getTitle() + " is in the pack already (" + entry.getPath() + "). " +
                "Update it, or remove it first to use another source.");
    }

    private Change add(final String... args) throws IOException, InterruptedException {
        return change(new Action() {
            @Override
            public void run(Change change) throws IOException, InterruptedException {
                Snapshot before = change.before;
                Set<String> kept = new TreeSet<String>();
                Set<String> asked = new HashSet<String>();

                String filename = addedFile(packwiz.run(packDir, args));
                for (Entry entry : before.entries) {
                    // packwiz wrote over a mod that has the same name on another site
                    if (before.isChanged(entry.getFile()) && filename.equals(read(entry).getMod().getFilename())) {
                        throw alreadyAdded(entry);
                    }
                }
                for (Entry entry : list()) {
                    if (before.files.containsKey(entry.getFile()) || !filename.equals(entry.getMod().getFilename())) {
                        continue;
                    }
                    Entry existing = findSame(before.entries, entry);
                    if (existing != null) throw alreadyAdded(existing);
                }
                keepExisting(before, kept);

                // packwiz only adds what the mod itself needs, not what those mods need
                for (int round = 0; round < MAX_ROUNDS; round++) {
                    Map<String, String> needed = findMissing(newEntries(before));
                    needed.keySet().removeAll(asked);
                    if (needed.isEmpty()) break;
                    for (Map.Entry<String, String> dependency : needed.entrySet()) {
                        asked.add(dependency.getKey());
                        try {
                            packwiz.run(packDir, "modrinth", "add", "--project-id", dependency.getKey());
                        } catch (IOException e) {
                            change.getNotes().add(dependency.getValue() + ", but it could not be added: " + e.getMessage());
                        }
                    }
                    keepExisting(before, kept);
                }

                for (String title : kept) {
                    change.getNotes().add("Something added needs " + title + ", which the pack has already. " +
                            "Its version was not changed.");
                }
            }
        });
    }

    private static String addedFile(List<String> output) throws IOException {
        String filename = null;
        for (String line : output) {
            Matcher matcher = ADDED.matcher(line);
            if (matcher.matches()) filename = matcher.group(1);
        }
        if (filename == null) throw new IOException("packwiz added nothing:\n" + Joiner.on('\n').join(output));
        return filename;
    }

    private Entry read(Entry entry) throws IOException {
        return new Entry(entry.getFile(), entry.getPath(), toml.readValue(entry.getFile(), PackwizMod.class));
    }

    private List<Entry> newEntries(Snapshot before) throws IOException {
        List<Entry> entries = new ArrayList<Entry>();
        for (Entry entry : list()) {
            if (!before.files.containsKey(entry.getFile())) entries.add(entry);
        }
        return entries;
    }

    /** Undo what packwiz did to mods that were in the pack, and take out second copies of them. */
    private void keepExisting(Snapshot before, Set<String> kept) throws IOException {
        for (Entry entry : before.entries) {
            if (before.isChanged(entry.getFile())) {
                before.restore(entry.getFile());
                kept.add(entry.getTitle());
            }
        }
        for (Entry entry : newEntries(before)) {
            Entry existing = findSame(before.entries, entry);
            if (existing != null) {
                delete(entry.getFile());
                kept.add(existing.getTitle());
            }
        }
    }

    private static Entry findSame(List<Entry> entries, Entry wanted) {
        for (Entry entry : entries) {
            if (ModrinthCheck.sameName(entry.getTitle(), wanted.getTitle())
                    || Strings.nullToEmpty(entry.getMod().getFilename()).equalsIgnoreCase(wanted.getMod().getFilename())
                    || (entry.getModrinthId() != null && entry.getModrinthId().equals(wanted.getModrinthId()))) {
                return entry;
            }
        }
        return null;
    }

    /**
     * Find what mods from Modrinth need that isn't in the pack.
     *
     * @return a sentence such as "A needs B" by the ID of the project that is missing
     */
    private Map<String, String> findMissing(List<Entry> entries) throws IOException, InterruptedException {
        Map<String, String> titles = new LinkedHashMap<String, String>();
        for (Entry entry : entries) {
            if (entry.getModrinthId() != null) {
                titles.put(entry.getMod().getUpdate().getModrinth().getVersion(), entry.getTitle());
            }
        }
        Map<String, String> neededBy = new LinkedHashMap<String, String>();
        for (JsonNode version : modrinth.findVersionsById(titles.keySet())) {
            for (JsonNode dependency : version.path("dependencies")) {
                String id = dependency.path("project_id").asText("");
                if ("required".equals(dependency.path("dependency_type").asText()) && !id.isEmpty()
                        && !id.equals("null") && !neededBy.containsKey(id)) {
                    neededBy.put(id, titles.get(version.path("id").asText()));
                }
            }
        }

        List<Entry> all = list();
        for (Entry entry : all) neededBy.remove(entry.getModrinthId());

        Map<String, String> missing = new LinkedHashMap<String, String>();
        for (JsonNode project : modrinth.findProjects(neededBy.keySet())) {
            String title = project.path("title").asText();
            boolean present = false;
            for (Entry entry : all) {
                present |= ModrinthCheck.sameName(entry.getTitle(), title)
                        || entry.getId().equals(project.path("slug").asText());
            }
            String id = project.path("id").asText();
            if (!present) missing.put(id, neededBy.get(id) + " needs " + title);
        }
        return missing;
    }

    /**
     * Update mods to the newest version for the pack.
     *
     * @param entry the mod, or null for every mod that isn't pinned
     */
    public Change update(final Entry entry) throws IOException, InterruptedException {
        if (entry != null) {
            for (Entry other : list()) {
                if (other.getId().equals(entry.getId()) && !other.getPath().equals(entry.getPath())) {
                    throw new IOException("packwiz can't tell " + entry.getPath() + " and " + other.getPath() +
                            " apart. Rename one of them.");
                }
            }
        }
        return change(new Action() {
            @Override
            public void run(Change change) throws IOException, InterruptedException {
                // packwiz finds mods through its index
                packwiz.run(packDir, "refresh");
                List<String> output = entry != null ? packwiz.run(packDir, "update", entry.getId())
                        : packwiz.run(packDir, "update", "--all");
                for (String line : output) {
                    // It goes on after these, and doesn't count them as a failure
                    if (line.startsWith("Failed to ") || line.startsWith("Update skipped ")
                            || line.startsWith("A supported update system ")) {
                        change.getNotes().add(line);
                    }
                }

                List<Entry> updated = new ArrayList<Entry>();
                for (Entry current : list()) {
                    if (change.before.isChanged(current.getFile())) updated.add(current);
                }
                for (String sentence : findMissing(updated).values()) {
                    change.getNotes().add(sentence + ", which is not in the pack.");
                }
            }
        });
    }

    public Change remove(final Collection<Entry> entries) throws IOException, InterruptedException {
        return change(new Action() {
            @Override
            public void run(Change change) throws IOException {
                for (Entry entry : entries) delete(entry.getFile());
            }
        });
    }

    /**
     * @param side both, client or server
     */
    public Change setSide(Collection<Entry> entries, @NonNull String side) throws IOException, InterruptedException {
        return edit(entries, "side", PackImporter.quote(side));
    }

    /** A pinned mod is left out when all mods are updated. */
    public Change setPinned(Collection<Entry> entries, boolean pinned) throws IOException, InterruptedException {
        return edit(entries, "pin", pinned ? "true" : null);
    }

    private Change edit(final Collection<Entry> entries, final String key, final String value)
            throws IOException, InterruptedException {
        return change(new Action() {
            @Override
            public void run(Change change) throws IOException {
                for (Entry entry : entries) {
                    String content = Files.toString(entry.getFile(), Charsets.UTF_8);
                    String edited = PackImporter.setValue(content, key, value);
                    toml.readValue(edited, PackwizMod.class); // Never write a file that can't be read
                    if (!edited.equals(content)) Files.write(edited, entry.getFile(), Charsets.UTF_8);
                }
            }
        });
    }

    private Change change(Action action) throws IOException, InterruptedException {
        Change change = new Change(new Snapshot());
        boolean done = false;
        try {
            action.run(change);
            packwiz.run(packDir, "refresh");

            Set<File> present = new HashSet<File>();
            for (Entry entry : list()) {
                present.add(entry.getFile());
                if (!change.before.files.containsKey(entry.getFile())) {
                    change.getAdded().add(entry);
                } else if (change.before.isChanged(entry.getFile())) {
                    change.getChanged().add(entry);
                }
            }
            for (Entry entry : change.before.entries) {
                if (!present.contains(entry.getFile())) change.getRemoved().add(entry);
                change.getPrevious().put(entry.getPath(), entry);
            }
            done = true;
            return change;
        } finally {
            if (!done) change.before.restore();
        }
    }

    private static void delete(File file) throws IOException {
        if (file.exists() && !file.delete()) {
            throw new IOException("Could not delete " + file.getAbsolutePath());
        }
    }

}
