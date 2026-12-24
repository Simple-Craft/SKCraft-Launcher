/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import lombok.Getter;

/**
 * The mod loaders a packwiz pack can name, with the name each one goes by in
 * {@code pack.toml} and in a ServerPackCreator {@code variables.txt}.
 */
public enum LoaderType {

    FORGE("forge", "Forge"),
    NEOFORGE("neoforge", "NeoForge"),
    FABRIC("fabric", "Fabric"),
    QUILT("quilt", "Quilt");

    /** The key in the [versions] table of pack.toml. */
    @Getter private final String key;
    /** The MODLOADER value in a ServerPackCreator variables.txt. */
    @Getter private final String serverPackCreatorName;

    LoaderType(String key, String serverPackCreatorName) {
        this.key = key;
        this.serverPackCreatorName = serverPackCreatorName;
    }

    /**
     * @param name a loader name in any spelling, such as "NeoForge" or "fabric"
     * @return the loader, or null if the name is not one of them
     */
    public static LoaderType fromName(String name) {
        if (name == null) return null;
        for (LoaderType type : values()) {
            if (type.key.equalsIgnoreCase(name.trim())) {
                return type;
            }
        }
        return null;
    }

}
