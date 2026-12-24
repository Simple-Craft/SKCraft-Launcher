/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.Lists;
import com.skcraft.launcher.model.modpack.LaunchModifier;
import com.skcraft.launcher.model.modpack.Manifest;
import lombok.Data;

import java.util.List;

import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Strings.emptyToNull;

@Data
public class BuilderConfig {

    private String name;
    private String title;
    private String gameVersion;
    @JsonProperty("launch")
    private LaunchModifier launchModifier = new LaunchModifier();
    private List<FeaturePattern> features = Lists.newArrayList();
    private FnPatternList userFiles = new FnPatternList();
    /**
     * Files that a server manifest only installs when they are missing, so that
     * changes made on the server are kept. Null means {@link #DEFAULT_SERVER_USER_FILES}.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private FnPatternList serverUserFiles;

    /** Files a server owner is expected to edit, or that the server writes itself. */
    public static final List<String> DEFAULT_SERVER_USER_FILES = ImmutableList.of(
            "server.properties", "eula.txt", "ops.json", "whitelist.json",
            "banned-players.json", "banned-ips.json", "usercache.json");

    public void setLaunchModifier(LaunchModifier launchModifier) {
        this.launchModifier = launchModifier != null ? launchModifier : new LaunchModifier();
    }

    public void setFeatures(List<FeaturePattern> features) {
        this.features = features != null ? features : Lists.<FeaturePattern>newArrayList();
    }

    public void setUserFiles(FnPatternList userFiles) {
        this.userFiles = userFiles != null ? userFiles : new FnPatternList();
    }

    public void update(Manifest manifest) {
        manifest.updateName(getName());
        manifest.updateTitle(getTitle());
        manifest.updateGameVersion(getGameVersion());
        manifest.setLaunchModifier(getLaunchModifier());
    }

    public void registerProperties(PropertiesApplicator applicator) {
        if (features != null) {
            for (FeaturePattern feature : features) {
                checkNotNull(emptyToNull(feature.getFeature().getName()),
                        "Empty feature name found");
                applicator.register(feature);
            }
        }

        applicator.setUserFiles(userFiles);
    }

    /**
     * Set up the applicator for a server manifest: a server installs every file, so
     * features are left out, and its own list of user files is used.
     */
    public void registerServerProperties(PropertiesApplicator applicator) {
        FnPatternList patterns = serverUserFiles;
        if (patterns == null) {
            patterns = new FnPatternList();
            patterns.setInclude(Lists.newArrayList(DEFAULT_SERVER_USER_FILES));
        }

        applicator.setUserFiles(patterns);
    }

}
