/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

/**
 * A packwiz {@code .pw.toml} file: where to download one file of the pack from,
 * its hash, and which side it is for.
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class PackwizMod {

    public static final String FILE_SUFFIX = ".pw.toml";

    public static final String SIDE_BOTH = "both";
    public static final String SIDE_CLIENT = "client";
    public static final String SIDE_SERVER = "server";

    /** The download mode of a file that CurseForge has to be asked for. */
    public static final String MODE_CURSEFORGE = "metadata:curseforge";

    private String name;
    private String filename;
    private String side = SIDE_BOTH;
    /** Whether packwiz leaves the mod out when it updates every mod. */
    private boolean pin;
    private Download download = new Download();
    private Option option;
    private Update update;

    public void setSide(String side) {
        this.side = side != null && !side.isEmpty() ? side.toLowerCase() : SIDE_BOTH;
    }

    public void setDownload(Download download) {
        this.download = download != null ? download : new Download();
    }

    @JsonIgnore
    public boolean isOptional() {
        return option != null && option.isOptional();
    }

    /**
     * @return the CurseForge project and file, or null if the file is not from CurseForge
     */
    @JsonIgnore
    public Curseforge getCurseforge() {
        return update != null ? update.getCurseforge() : null;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Download {
        private String url;
        @JsonProperty("hash-format")
        private String hashFormat;
        private String hash;
        private String mode;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Option {
        private boolean optional;
        @JsonProperty("default")
        private boolean selectedByDefault;
        private String description;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Update {
        private Curseforge curseforge;
        private Modrinth modrinth;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Curseforge {
        @JsonProperty("file-id")
        private long fileId;
        @JsonProperty("project-id")
        private long projectId;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Modrinth {
        @JsonProperty("mod-id")
        private String modId;
        private String version;
    }

}
