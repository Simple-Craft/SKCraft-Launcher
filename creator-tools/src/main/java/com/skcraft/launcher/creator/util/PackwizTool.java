/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.creator.util;

import com.google.common.base.Strings;
import com.google.common.hash.Hashing;
import com.google.common.io.Files;
import com.skcraft.launcher.creator.Creator;
import com.skcraft.launcher.util.HttpRequest;
import lombok.NonNull;
import lombok.extern.java.Log;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.Properties;

/**
 * Gets the packwiz program.
 *
 * <p>A released Creator Tools has a packwiz.properties, written by the release workflow, with the
 * address and the SHA-256 of the packwiz that was built with it. It is downloaded when it is
 * first needed. Without that file, as when built on a developer's computer, the packwiz that
 * is installed is used.</p>
 */
@Log
public class PackwizTool {

    private static final String RESOURCE = "packwiz.properties";

    private final File toolsDir;
    private final Properties pinned;
    private final String platform;

    public PackwizTool(@NonNull File dataDir) throws IOException {
        this(dataDir, readPinned(), platform(System.getProperty("os.name"), System.getProperty("os.arch")));
    }

    PackwizTool(File dataDir, Properties pinned, String platform) {
        this.toolsDir = new File(dataDir, "tools");
        this.pinned = pinned;
        this.platform = platform;
    }

    private static Properties readPinned() throws IOException {
        Properties properties = new Properties();
        try (InputStream in = Creator.class.getResourceAsStream(RESOURCE)) {
            if (in != null) properties.load(in);
        }
        return properties;
    }

    /** The name of the build for a computer, such as windows-amd64. */
    static String platform(String os, String arch) {
        os = Strings.nullToEmpty(os).toLowerCase();
        String name = os.contains("win") ? "windows" : os.contains("mac") ? "darwin" : "linux";
        return name + "-" + ("aarch64".equalsIgnoreCase(arch) || "arm64".equalsIgnoreCase(arch) ? "arm64" : "amd64");
    }

    /**
     * Get the program, downloading it when needed.
     */
    public File get() throws IOException, InterruptedException {
        if (pinned.isEmpty()) return findInstalled();

        String extension = platform.startsWith("windows") ? ".exe" : "";
        // Windows and macOS can run the amd64 build on arm64
        String build = platform;
        if (pinned.getProperty(build) == null) build = platform.replace("arm64", "amd64");
        String sha256 = pinned.getProperty(build);
        if (sha256 == null) throw new IOException("There is no packwiz for this computer (" + platform + ").");

        File file = new File(toolsDir, "packwiz-" + sha256.substring(0, 12) + extension);
        if (file.isFile() && matches(file, sha256)) return file;

        toolsDir.mkdirs();
        URL url = new URL(pinned.getProperty("url") + "packwiz-" + build + extension);
        File temp = File.createTempFile("packwiz-", ".tmp", toolsDir);
        try {
            log.info("Downloading " + url);
            HttpRequest.get(url).execute().expectResponseCode(200).saveContent(temp);
            if (!matches(temp, sha256)) {
                throw new IOException("The packwiz from " + url + " is not the one that this version of Creator Tools " +
                        "was released with, so it was not used.");
            }
            file.delete();
            Files.move(temp, file);
            file.setExecutable(true);
            return file;
        } finally {
            temp.delete();
        }
    }

    private static boolean matches(File file, String sha256) throws IOException {
        return Files.hash(file, Hashing.sha256()).toString().equalsIgnoreCase(sha256);
    }

    private File findInstalled() throws IOException {
        String name = platform.startsWith("windows") ? "packwiz.exe" : "packwiz";
        for (String dir : Strings.nullToEmpty(System.getenv("PATH")).split(File.pathSeparator)) {
            File file = new File(dir.replace("\"", ""), name);
            if (!dir.isEmpty() && file.isFile()) return file;
        }
        throw new IOException("This Creator Tools was not made by a release, so it can't download packwiz. " +
                "Install packwiz and add its folder to PATH.");
    }

}
