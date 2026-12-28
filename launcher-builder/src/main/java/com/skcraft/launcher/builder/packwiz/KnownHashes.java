/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.base.Strings;
import com.google.common.hash.Hashing;
import com.google.common.io.Files;
import lombok.NonNull;
import lombok.extern.java.Log;

import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.TreeMap;

/**
 * Remembers the SHA-1 of files that a {@code .pw.toml} only has another hash of.
 * Manifests and pack files know files by their SHA-1, and Modrinth mods have a
 * SHA-512, so this is what tells which mods are published without downloading them.
 */
@Log
class KnownHashes {

    private static final String SHA1 = "sha1";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Where the hashes are kept between runs, or null to not keep them. */
    private final File file;
    /** SHA-1 by hash format and hash, such as {@code sha512:ab12...}. */
    private final Map<String, String> hashes = new TreeMap<String, String>();
    private boolean changed;

    KnownHashes(File file) {
        this.file = file;
    }

    static KnownHashes load(@NonNull File file) {
        KnownHashes known = new KnownHashes(file);
        if (file.isFile()) {
            try {
                known.hashes.putAll(MAPPER.readValue(file,
                        new TypeReference<Map<String, String>>() {}));
            } catch (IOException e) {
                log.warning("Could not read " + file.getAbsolutePath() + ", so every mod with another hash than " +
                        "SHA-1 is downloaded again: " + e.getMessage());
            }
        }
        return known;
    }

    private static String key(PackwizMod mod) {
        return format(mod) + ":" + Strings.nullToEmpty(mod.getDownload().getHash()).toLowerCase();
    }

    private static String format(PackwizMod mod) {
        return Strings.nullToEmpty(mod.getDownload().getHashFormat()).toLowerCase();
    }

    /**
     * @return the SHA-1 of the mod's file, or null if it isn't known
     */
    String findSha1(@NonNull PackwizMod mod) {
        if (SHA1.equals(format(mod))) {
            return Strings.emptyToNull(Strings.nullToEmpty(mod.getDownload().getHash()).toLowerCase());
        }
        return hashes.get(key(mod));
    }

    /**
     * Remember the SHA-1 of a file whose hash was checked against its .pw.toml.
     */
    void add(@NonNull PackwizMod mod, @NonNull File downloaded) throws IOException {
        if (file == null || findSha1(mod) != null) return;
        hashes.put(key(mod), Files.hash(downloaded, Hashing.sha1()).toString());
        changed = true;
    }

    void save() throws IOException {
        if (file == null || !changed) return;
        file.getAbsoluteFile().getParentFile().mkdirs();
        MAPPER.writerWithDefaultPrettyPrinter().writeValue(file, hashes);
        changed = false;
    }

}
