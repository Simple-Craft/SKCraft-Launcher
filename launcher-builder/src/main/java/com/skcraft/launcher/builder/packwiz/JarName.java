/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.toml.TomlMapper;
import com.google.common.io.ByteStreams;
import lombok.NonNull;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Finds the name of a mod in its jar.
 */
public final class JarName {

    private static final String[] TOML_FILES = {"META-INF/neoforge.mods.toml", "META-INF/mods.toml"};
    private static final ObjectMapper json = new ObjectMapper()
            .configure(JsonParser.Feature.ALLOW_UNQUOTED_CONTROL_CHARS, true);
    private static final TomlMapper toml = new TomlMapper();

    private JarName() {
    }

    /**
     * @return the name that the mod gives itself, or else its file name without the version
     * @throws IOException if the file is not a jar
     */
    public static String find(@NonNull File jar) throws IOException {
        try (ZipFile zip = new ZipFile(jar)) {
            for (String path : TOML_FILES) {
                JsonNode mods = read(zip, path, toml);
                String name = mods != null ? clean(mods.path("mods").path(0).path("displayName")) : null;
                if (name != null) return name;
            }
            JsonNode fabric = read(zip, "fabric.mod.json", json);
            String name = fabric != null ? clean(fabric.path("name")) : null;
            if (name != null) return name;
        }
        String stem = jar.getName().replaceFirst("(?i)\\.jar$", "");
        String name = stem.replaceFirst("[-_+ ]+(mc|v)?\\d.*$", "");
        return name.isEmpty() ? stem : name;
    }

    private static JsonNode read(ZipFile zip, String path, ObjectMapper mapper) throws IOException {
        ZipEntry entry = zip.getEntry(path);
        if (entry == null) return null;
        try (InputStream in = zip.getInputStream(entry)) {
            return mapper.readTree(ByteStreams.toByteArray(in));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return null; // The name is only a suggestion
        }
    }

    /** A name of a build that didn't fill it in, such as ${mod_name}, is no name. */
    private static String clean(JsonNode node) {
        String name = node.asText("").replaceAll("\\s+", " ").trim();
        return name.isEmpty() || name.contains("${") ? null : name;
    }

}
