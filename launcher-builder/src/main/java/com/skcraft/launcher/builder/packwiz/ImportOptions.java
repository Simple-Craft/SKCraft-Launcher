/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import com.beust.jcommander.Parameter;
import lombok.Data;

import java.io.File;

@Data
public class ImportOptions {

    @Parameter(names = {"--input", "-i"},
            description = "The modpack to import: a modpack folder of this launcher (modpack.json and src), " +
                    "or the folder of a client instance that has a mods folder")
    private File inputDir;

    @Parameter(names = {"--output", "-o"}, description = "The new packwiz pack folder, which must be empty")
    private File outputDir;

    @Parameter(names = "--server-pack",
            description = "The unzipped server pack that ServerPackCreator made of the client instance. " +
                    "Mods that are missing from it become client-only mods.")
    private File serverPackDir;

    @Parameter(names = "--spc-config",
            description = "A serverpackcreator.conf, whose clientMods and whitelist say which mods are client-only")
    private File spcConfig;

    @Parameter(names = "--modrinth-sides",
            description = "Make a mod client-only or server-only when Modrinth says it doesn't work on the other side")
    private boolean modrinthSides;

    @Parameter(names = "--name", description = "The name of the pack (default: taken from the input)")
    private String name;

    @Parameter(names = "--pack-version", description = "The version of the pack")
    private String version = "1.0.0";

    @Parameter(names = "--mc-version", description = "The Minecraft version, if it can't be found in the input")
    private String gameVersion;

    @Parameter(names = "--loader", description = "forge, neoforge, fabric or quilt, if it can't be found in the input")
    private String loader;

    @Parameter(names = "--loader-version", description = "The mod loader version, if it can't be found in the input")
    private String loaderVersion;

    @Parameter(names = "--modrinth-api", description = "The URL of the Modrinth API")
    private String modrinthApiUrl = PackImporter.MODRINTH_API_URL;

    @Parameter(names = "--apply-sides",
            description = "Instead of importing: in this packwiz pack folder, give the mods that " +
                    "'packwiz curseforge detect' found the sides they had when they were imported, " +
                    "and say which imported jars still need a .pw.toml")
    private File applySidesDir;

    @Parameter(names = {"--help", "-h"}, help = true)
    private boolean help;

}
