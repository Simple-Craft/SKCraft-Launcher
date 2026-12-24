/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import com.beust.jcommander.Parameter;
import lombok.Data;

import java.io.File;

@Data
public class MaterializeOptions {

    @Parameter(names = {"--pack", "-p"}, required = true,
            description = "The packwiz pack folder (the one with pack.toml)")
    private File packDir;

    @Parameter(names = {"--output", "-o"}, required = true,
            description = "Where to write the modpack project (modpack.json, loaders/ and src/). " +
                    "Its loaders/ and src/ folders are replaced.")
    private File outputDir;

    @Parameter(names = "--cache", description = "Where downloaded files are kept between runs")
    private File cacheDir = new File(System.getProperty("user.home"), ".cache/skcraft-pack-builder");

    @Parameter(names = "--vendor-url",
            description = "The URL of the folder of files that can't be downloaded from a mod site, " +
                    "laid out as <hash>/<filename>")
    private String vendorUrl;

    @Parameter(names = {"--help", "-h"}, help = true)
    private boolean help;

}
