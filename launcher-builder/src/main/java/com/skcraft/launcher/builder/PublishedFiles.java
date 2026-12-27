/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.skcraft.launcher.model.modpack.Manifest;
import com.skcraft.launcher.model.modpack.PackedObject;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.NonNull;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * The files of a modpack project that were not downloaded, because a published pack
 * file already has them. In {@code src/} each is an empty file that only marks where
 * the file goes, and {@code published.json} next to {@code src/} says what it is.
 *
 * <p>Such a project can be built into manifests and pack files, but not used in any
 * other way: its placeholders are not the real files.</p>
 */
public class PublishedFiles {

    public static final String FILENAME = "published.json";

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    /**
     * What a placeholder stands for.
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Entry {
        /** The SHA-1 of the file. */
        private String hash;
        /** Where the published pack files have it. */
        private PackedObject object;
    }

    /** By path in src/, with forward slashes. */
    private final Map<String, Entry> files = new TreeMap<String, Entry>();

    public void add(@NonNull String path, @NonNull String hash, @NonNull PackedObject object) {
        files.put(path, new Entry(hash.toLowerCase(), object.copy()));
    }

    public boolean isEmpty() {
        return files.isEmpty();
    }

    /**
     * @param srcDir the project's src/ folder
     * @param file a file in it
     * @return what the file stands for, or null if it is a real file
     */
    public Entry get(@NonNull File srcDir, @NonNull File file) {
        if (files.isEmpty()) return null;
        String path = srcDir.getAbsoluteFile().toPath().relativize(file.getAbsoluteFile().toPath()).toString();
        return files.get(path.replace(File.separatorChar, '/'));
    }

    /**
     * @return where the published pack files have each file, by SHA-1
     */
    public Map<String, PackedObject> getObjects() {
        Map<String, PackedObject> objects = new HashMap<String, PackedObject>();
        for (Entry entry : files.values()) {
            objects.put(entry.getHash(), entry.getObject());
        }
        return objects;
    }

    /**
     * @param projectDir the project folder, or null
     * @return its placeholders, of which most projects have none
     */
    public static PublishedFiles load(File projectDir) throws IOException {
        PublishedFiles published = new PublishedFiles();
        File file = projectDir != null ? new File(projectDir, FILENAME) : null;
        if (file != null && file.isFile()) {
            published.files.putAll(MAPPER.readValue(file,
                    new TypeReference<Map<String, Entry>>() {}));
        }
        return published;
    }

    public void write(@NonNull File projectDir) throws IOException {
        MAPPER.writeValue(new File(projectDir, FILENAME), files);
    }

    /**
     * Read where every published object is from a folder of published manifests.
     *
     * @return the objects by SHA-1
     */
    public static Map<String, PackedObject> readManifests(@NonNull File dir) throws IOException {
        File[] manifests = dir.listFiles();
        if (manifests == null) {
            throw new IOException(dir.getAbsolutePath() + " is not a folder of published manifests");
        }

        Map<String, PackedObject> objects = new HashMap<String, PackedObject>();
        for (File file : manifests) {
            if (!file.getName().endsWith(".json")) continue;
            Manifest manifest = PackageBuilder.readPackedManifest(file);
            if (manifest == null) continue;
            for (Map.Entry<String, PackedObject> entry : manifest.getObjectIndex().entrySet()) {
                if (entry.getValue() != null && entry.getValue().getPack() != null) {
                    objects.put(entry.getKey().toLowerCase(), entry.getValue());
                }
            }
        }
        return objects;
    }

}
