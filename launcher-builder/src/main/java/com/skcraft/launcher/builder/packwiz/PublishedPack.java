/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import com.google.common.base.Strings;
import com.skcraft.launcher.install.HttpDownloader;
import com.skcraft.launcher.install.packed.PackedObjectHandle;
import com.skcraft.launcher.model.modpack.Manifest;
import com.skcraft.launcher.model.modpack.PackedObject;
import com.skcraft.launcher.util.HttpRequest;
import lombok.Data;
import lombok.NonNull;
import lombok.extern.java.Log;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.util.HashMap;
import java.util.Map;

/**
 * The files that players and servers already get for a pack.
 *
 * <p>Some mod sites only give a file to programs with a key. When the published pack
 * has that file, it can be read from there, as the launcher does, so someone without
 * a key can still build and test the pack.</p>
 */
@Log
public class PublishedPack {

    private final URL folder;
    private final String name;
    /** Every object by SHA-1, or null while the manifests have not been read. */
    private Map<String, Location> objects;

    /**
     * @param folder the URL of the folder with the manifests
     * @param name the name the pack is published under, which is the name of its folder
     */
    public PublishedPack(@NonNull String folder, @NonNull String name) throws IOException {
        this.folder = new URL(folder + (folder.endsWith("/") ? "" : "/"));
        this.name = name;
    }

    @Data
    private static class Location {
        private final URL packsUrl;
        private final PackedObject object;
    }

    /**
     * Download a file.
     *
     * @param sha1 the SHA-1 of the file
     * @param tempDir where to download to
     * @param label what to call the file in messages
     * @return the file, whose hash has been checked, or null if the published pack doesn't have it
     */
    File fetch(@NonNull String sha1, @NonNull File tempDir, String label) throws IOException, InterruptedException {
        if (objects == null) readManifests();
        Location location = objects.get(sha1.toLowerCase());
        if (location == null) return null;

        HttpDownloader downloader = new HttpDownloader(tempDir);
        PackedObjectHandle handle = downloader.downloadPacked(
                location.getPacksUrl(), sha1.toLowerCase(), location.getObject(), label);
        downloader.execute();
        return handle.getFile();
    }

    private void readManifests() throws IOException, InterruptedException {
        Map<String, Location> found = new HashMap<String, Location>();
        for (String filename : new String[]{name + ".json", name + "-server.json"}) {
            URL url = new URL(folder, ModFetcher.encodePath(filename));
            HttpRequest request = HttpRequest.get(url).execute();
            try {
                // A pack that was never published, or that has no server manifest
                if (request.getResponseCode() == 404) continue;
                Manifest manifest = request.expectResponseCode(200).returnContent().asJson(Manifest.class);
                if (manifest.getObjectIndex() == null || Strings.isNullOrEmpty(manifest.getPacksLocation())) continue;

                String packs = manifest.getPacksLocation();
                URL packsUrl = new URL(url, packs.endsWith("/") ? packs : packs + "/");
                for (Map.Entry<String, PackedObject> entry : manifest.getObjectIndex().entrySet()) {
                    if (entry.getValue() != null && entry.getValue().getPack() != null) {
                        found.put(entry.getKey().toLowerCase(), new Location(packsUrl, entry.getValue()));
                    }
                }
            } finally {
                request.close();
            }
        }
        log.info("The published version of " + name + " has " + found.size() + " file(s)");
        objects = found;
    }

}
