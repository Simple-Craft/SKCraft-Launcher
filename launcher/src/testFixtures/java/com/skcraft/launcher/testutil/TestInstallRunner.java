/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.testutil;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.skcraft.launcher.install.*;
import com.skcraft.launcher.model.loader.LocalLoader;
import com.skcraft.launcher.model.modpack.Manifest;
import com.skcraft.launcher.model.modpack.ManifestEntry;
import lombok.Getter;

import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Installs manifests into a content directory the way {@code BaseUpdater} does
 * (file tasks, download, install, then removal of files the new version dropped),
 * keeping the install log and update cache between runs like an instance does.
 *
 * <p>Only file tasks are covered: there is no game jar, libraries, assets or loader.</p>
 */
public class TestInstallRunner {

    private final ObjectMapper mapper = new ObjectMapper();
    @Getter private final File contentDir;
    private final File tempDir;
    @Getter private InstallLog installLog = new InstallLog();
    @Getter private UpdateCache updateCache = new UpdateCache();

    public TestInstallRunner(File contentDir, File tempDir) {
        this.contentDir = contentDir;
        this.tempDir = tempDir;
        installLog.setBaseDir(contentDir);
    }

    /**
     * Read a manifest as the launcher does, with the base URL to fetch objects from.
     */
    public Manifest readManifest(File manifestFile, java.net.URL baseUrl) throws Exception {
        Manifest manifest = mapper.readValue(manifestFile, Manifest.class);
        manifest.setBaseUrl(baseUrl);
        return manifest;
    }

    public void install(Manifest manifest) throws Exception {
        contentDir.mkdirs();

        Installer installer = new Installer(tempDir);
        ((HttpDownloader) installer.getDownloader()).setRetryDelay(10);

        InstallLog previousLog = installLog;
        InstallLog currentLog = new InstallLog();
        currentLog.setBaseDir(contentDir);

        InstallExtras extras = new InstallExtras(contentDir, new HashMap<String, LocalLoader>());
        for (ManifestEntry entry : manifest.getTasks()) {
            entry.install(installer, currentLog, updateCache, extras);
        }

        installer.download();
        installer.execute(null);
        installer.executeLate(null);

        for (Map.Entry<String, Set<String>> entry : previousLog.getEntrySet()) {
            for (String path : entry.getValue()) {
                if (!currentLog.has(path)) {
                    new File(contentDir, path).delete();
                }
            }
        }

        // Round-trip the logs through JSON, as they are saved between launches
        installLog = mapper.readValue(mapper.writeValueAsBytes(currentLog), InstallLog.class);
        installLog.setBaseDir(contentDir);
        updateCache = mapper.readValue(mapper.writeValueAsBytes(updateCache), UpdateCache.class);
    }
}
