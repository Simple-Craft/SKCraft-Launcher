/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A packwiz {@code pack.toml}: the name of the pack and the versions of the game
 * and mod loader it uses.
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class PackwizPack {

    public static final String FILENAME = "pack.toml";
    public static final String INDEX_FILENAME = "index.toml";
    public static final String MINECRAFT = "minecraft";

    private String name;
    private String author;
    private String version;
    @JsonProperty("pack-format")
    private String packFormat;
    private Map<String, String> versions = new LinkedHashMap<String, String>();

    public void setVersions(Map<String, String> versions) {
        this.versions = versions != null ? versions : new LinkedHashMap<String, String>();
    }

    @JsonIgnore
    public String getMinecraftVersion() {
        return versions.get(MINECRAFT);
    }

    /**
     * @return the mod loader the pack names in its versions, or null for a pack without one
     */
    @JsonIgnore
    public LoaderType getLoaderType() {
        for (LoaderType type : LoaderType.values()) {
            if (versions.get(type.getKey()) != null) {
                return type;
            }
        }
        return null;
    }

    @JsonIgnore
    public String getLoaderVersion() {
        LoaderType type = getLoaderType();
        return type != null ? versions.get(type.getKey()) : null;
    }

}
