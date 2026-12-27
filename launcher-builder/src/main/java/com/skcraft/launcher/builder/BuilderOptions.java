/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder;

import com.beust.jcommander.Parameter;
import com.beust.jcommander.ParameterException;
import lombok.Data;

import java.io.File;

@Data
public class BuilderOptions {

    public static final String DEFAULT_CONFIG_FILENAME = "modpack.json";
    public static final String DEFAULT_VERSION_FILENAME = "version.json";
    public static final String DEFAULT_SRC_DIRNAME = "src";
    public static final String DEFAULT_LOADERS_DIRNAME = "loaders";

    // Configuration

    // Override config
    @Parameter(names = "--name")
    private String name;
    @Parameter(names = "--title")
    private String title;
    @Parameter(names = "--mc-version")
    private String gameVersion;

    // Required
    @Parameter(names = "--version", required = true)
    private String version;
    @Parameter(names = "--manifest-dest", required = true)
    private File manifestPath;

    // Overall paths
    @Parameter(names = {"--input", "-i"})
    private File inputPath;
    @Parameter(names = {"--output", "-o"})
    private File outputPath;

    // Input paths
    @Parameter(names = "--config")
    private File configPath;
    @Parameter(names = "--version-file")
    private File versionManifestPath;
    @Parameter(names = "--files")
    private File filesDir;
    @Parameter(names = "--loaders")
    private File loadersDir;

    // Output paths
    @Parameter(names = "--objects-dest")
    private File objectsDir;
    @Parameter(names = "--libraries-dest")
    private File librariesDir;

    @Parameter(names = "--libraries-cache", description = "Where downloaded libraries are kept between builds")
    private File librariesCacheDir;

    @Parameter(names = "--libs-url")
    private String librariesLocation = "libraries";
    @Parameter(names = "--objects-url")
    private String objectsLocation = "objects";

    // Packing
    @Parameter(names = "--packs-dest", description = "Where to write pack files and the pack index")
    private File packsDir;
    @Parameter(names = "--packs-url", description = "The location of the pack files, relative to the manifest")
    private String packsLocation = "packs";
    @Parameter(names = "--loose-objects", description = "Write one file per object instead of pack files (old format)")
    private boolean looseObjects;
    @Parameter(names = "--repack", description = "Put every object in one new pack instead of only new objects")
    private boolean repack;

    // Misc
    @Parameter(names = "--pretty-print")
    private boolean prettyPrinting;
    @Parameter(names = "--side", description = "Which manifest to build: 'client' for the launcher (default), " +
            "or 'server' for the files a dedicated server needs (_SERVER files included, _CLIENT files left out)")
    private String side = SIDE_CLIENT;

    public static final String SIDE_CLIENT = "client";
    public static final String SIDE_SERVER = "server";

    public boolean isServerSide() {
        return SIDE_SERVER.equalsIgnoreCase(side);
    }

    public void choosePaths() throws ParameterException {
        if (!SIDE_CLIENT.equalsIgnoreCase(side) && !SIDE_SERVER.equalsIgnoreCase(side)) {
            throw new ParameterException("--side must be '" + SIDE_CLIENT + "' or '" + SIDE_SERVER + "'");
        }

        if (configPath == null) {
            requireInputPath("--config");
            configPath = new File(inputPath, DEFAULT_CONFIG_FILENAME);
        }

        if (versionManifestPath == null) {
            requireInputPath("--version");
            versionManifestPath = new File(inputPath, DEFAULT_VERSION_FILENAME);
        }

        if (filesDir == null) {
            requireInputPath("--files");
            filesDir = new File(inputPath, DEFAULT_SRC_DIRNAME);
        }

        if (loadersDir == null) {
            requireInputPath("--loaders");
            loadersDir = new File(inputPath, DEFAULT_LOADERS_DIRNAME);
        }

        if (objectsDir == null && looseObjects) {
            requireOutputPath("--objects-dest");
            objectsDir = new File(outputPath, objectsLocation);
        }

        if (packsDir == null && !looseObjects) {
            requireOutputPath("--packs-dest");
            packsDir = new File(outputPath, packsLocation);
        }

        if (librariesDir == null) {
            requireOutputPath("--libs-dest");
            librariesDir = new File(outputPath, librariesLocation);
        }
    }

    private void requireOutputPath(String name) throws ParameterException {
        if (outputPath == null) {
            throw new ParameterException("Because " + name + " was not specified, --output needs to be specified as the output directory and then " + name + " will be default to a pre-set path within the output directory");
        }
    }

    private void requireInputPath(String name) throws ParameterException {
        if (inputPath == null) {
            throw new ParameterException("Because " + name + " was not specified, --input needs to be specified as the project directory and then " + name + " will be default to a pre-set path within the project directory");
        }
    }

}
