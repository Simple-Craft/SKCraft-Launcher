/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.creator.model.creator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.base.CharMatcher;
import lombok.Data;
import lombok.NonNull;

import java.io.File;
import java.io.IOException;

/**
 * The Git repository that a packwiz pack is in. Its config.json says where its packs are published.
 */
@Data
public class PackRepository {

    private static final String CONFIG_FILENAME = "config.json";

    private final File directory;
    /** The folder with the manifests that players use. */
    private final String publishedUrl;
    /** The address of the upload script, or empty if there is none yet. */
    private final String uploadUrl;

    /** The folder of the mods that a person had to download. */
    public String getVendorUrl() {
        return publishedUrl + "/vendor";
    }

    /**
     * Find the repository of a pack that is in {@code <repository>/packs/<name>}.
     *
     * @return the repository, or null if the pack isn't in one
     */
    public static PackRepository find(@NonNull File packDir) throws IOException {
        File packs = packDir.getAbsoluteFile().getParentFile();
        File root = packs != null && packs.getName().equals("packs") ? packs.getParentFile() : null;
        File file = root != null ? new File(root, CONFIG_FILENAME) : null;
        if (file == null || !file.isFile()) return null;

        JsonNode config;
        try {
            config = new ObjectMapper().readTree(file);
        } catch (IOException e) {
            throw new IOException("Could not read " + file.getAbsolutePath() + ": " + e.getMessage(), e);
        }
        CharMatcher slashes = CharMatcher.is('/');
        String host = slashes.trimTrailingFrom(config.path("cdnHost").asText(""));
        String prefix = slashes.trimFrom(config.path("prefix").asText(""));
        return host.isEmpty() ? null : new PackRepository(root, prefix.isEmpty() ? host : host + "/" + prefix,
                config.path("uploadUrl").asText(""));
    }

}
