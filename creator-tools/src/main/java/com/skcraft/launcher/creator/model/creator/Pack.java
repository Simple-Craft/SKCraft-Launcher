/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.creator.model.creator;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.skcraft.launcher.builder.BuilderConfig;
import com.skcraft.launcher.builder.BuilderOptions;
import com.skcraft.launcher.builder.packwiz.PackwizMaterializer;
import com.skcraft.launcher.builder.packwiz.PackwizPack;
import com.skcraft.launcher.persistence.Persistence;
import lombok.Data;
import lombok.extern.java.Log;

import java.io.File;
import java.io.IOException;
import java.util.logging.Level;

@Data
@Log
public class Pack {

    private String location;
    @JsonIgnore private Workspace workspace;
    @JsonIgnore private BuilderConfig cachedConfig;

    @JsonIgnore
    public File getDirectory() {
        File path = new File(location);
        if (path.isAbsolute()) {
            return path;
        } else {
            return new File(workspace.getDirectory(), location);
        }
    }

    /**
     * A packwiz pack has a .pw.toml file in place of each mod. Its folder is usually in
     * Git, so nothing may be created in it.
     */
    @JsonIgnore
    public boolean isPackwiz() {
        return new File(getDirectory(), PackwizPack.FILENAME).isFile();
    }

    /** Whether the directory has a modpack of either kind. */
    @JsonIgnore
    public boolean exists() {
        return isPackwiz() || getConfigFile().exists();
    }

    /**
     * The folder with the actual files of the modpack, which is what gets built. That is the
     * pack's own directory, except for a packwiz pack: its mods are downloaded into a folder
     * of the workspace by {@link com.skcraft.launcher.creator.controller.task.PackPreparer}.
     */
    @JsonIgnore
    public File getProjectDir() {
        File dir = getDirectory();
        if (!isPackwiz()) return dir;
        // Two packs in different places can have folders with the same name
        String id = dir.getName() + "-" + Integer.toHexString(dir.getAbsoluteFile().toURI().normalize().hashCode());
        return new File(Workspace.getDataDir(workspace.getDirectory()), "materialized/" + id);
    }

    @JsonIgnore
    public File getLoadersDir() {
        return new File(getProjectDir(), "loaders");
    }

    @JsonIgnore
    public File getSourceDir() {
        return new File(getProjectDir(), "src");
    }

    @JsonIgnore
    public File getModsDir() {
        return new File(getSourceDir(), "mods");
    }

    @JsonIgnore
    public File getConfigFile() {
        return new File(getDirectory(), BuilderOptions.DEFAULT_CONFIG_FILENAME);
    }

    /**
     * Read the settings of the pack, to change them.
     */
    public BuilderConfig readConfig() throws IOException {
        return isPackwiz() ? PackwizMaterializer.readConfig(getDirectory())
                : Persistence.read(getConfigFile(), BuilderConfig.class);
    }

    public void load() {
        if (isPackwiz()) {
            try {
                setCachedConfig(readConfig());
            } catch (IOException e) {
                log.log(Level.WARNING, "Could not read the pack in " + getDirectory().getAbsolutePath(), e);
                setCachedConfig(null);
            }
            return;
        }

        setCachedConfig(Persistence.read(getConfigFile(), BuilderConfig.class, true));
        getLoadersDir().mkdirs();
        getSourceDir().mkdirs();
    }

    public void createGuideFolders() {
        new File(getSourceDir(), "config").mkdirs();
        new File(getSourceDir(), "mods").mkdirs();
        new File(getSourceDir(), "resourcepacks").mkdirs();
    }

    @JsonIgnore
    public boolean isLoaded() {
        return cachedConfig != null;
    }

}
