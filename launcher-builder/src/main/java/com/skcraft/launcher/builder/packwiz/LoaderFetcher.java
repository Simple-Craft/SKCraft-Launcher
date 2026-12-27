/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import com.google.common.hash.Hashing;
import com.google.common.io.Files;
import com.skcraft.launcher.util.HttpRequest;
import lombok.Getter;
import lombok.NonNull;
import lombok.Setter;
import lombok.extern.java.Log;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * Downloads the mod loader jar that the package builder expects in a modpack's
 * {@code loaders} folder: the installer for Forge and NeoForge, and the loader
 * itself for Fabric and Quilt. Each download is checked against the SHA-1 that
 * the loader's Maven repository publishes next to it.
 */
@Log
public class LoaderFetcher {

    private final File cacheDir;
    @Getter @Setter private String forgeMaven = "https://maven.minecraftforge.net/";
    @Getter @Setter private String neoforgeMaven = "https://maven.neoforged.net/releases/";
    @Getter @Setter private String fabricMaven = "https://maven.fabricmc.net/";
    @Getter @Setter private String quiltMaven = "https://maven.quiltmc.org/repository/release/";

    public LoaderFetcher(@NonNull File cacheDir) {
        this.cacheDir = cacheDir;
    }

    /**
     * The places the loader jar may be at, most likely first.
     */
    List<String> getUrls(LoaderType type, String gameVersion, String loaderVersion) {
        List<String> urls = new ArrayList<String>();

        switch (type) {
            case FORGE: {
                String version = gameVersion + "-" + loaderVersion;
                // Forge for 1.7 to 1.9 repeats the game version at the end
                String oldVersion = version + "-" + gameVersion;
                urls.add(forgeMaven + "net/minecraftforge/forge/" + version + "/forge-" + version + "-installer.jar");
                urls.add(forgeMaven + "net/minecraftforge/forge/" + oldVersion + "/forge-" + oldVersion +
                        "-installer.jar");
                break;
            }
            case NEOFORGE: {
                String modern = neoforgeMaven + "net/neoforged/neoforge/" + loaderVersion + "/neoforge-" +
                        loaderVersion + "-installer.jar";
                // NeoForge for 1.20.1 was still published as "forge"
                String version = gameVersion + "-" + loaderVersion;
                String first = neoforgeMaven + "net/neoforged/forge/" + version + "/forge-" + version +
                        "-installer.jar";
                if ("1.20.1".equals(gameVersion)) {
                    urls.add(first);
                    urls.add(modern);
                } else {
                    urls.add(modern);
                    urls.add(first);
                }
                break;
            }
            case FABRIC:
                urls.add(fabricMaven + "net/fabricmc/fabric-loader/" + loaderVersion + "/fabric-loader-" +
                        loaderVersion + ".jar");
                break;
            case QUILT:
                urls.add(quiltMaven + "org/quiltmc/quilt-loader/" + loaderVersion + "/quilt-loader-" +
                        loaderVersion + ".jar");
                break;
        }

        return urls;
    }

    /**
     * Get the loader jar for a modpack.
     *
     * @return the file in the cache, named as it should be in the loaders folder
     * @throws IOException if the jar can't be downloaded or doesn't match its published SHA-1
     */
    public File fetch(@NonNull LoaderType type, @NonNull String gameVersion, @NonNull String loaderVersion)
            throws IOException, InterruptedException {
        List<String> problems = new ArrayList<String>();

        for (String url : getUrls(type, gameVersion, loaderVersion)) {
            File cached = new File(cacheDir, "loaders/" + url.substring(url.lastIndexOf('/') + 1));
            if (cached.isFile()) {
                return cached;
            }

            File temp = null;
            try {
                cached.getParentFile().mkdirs();
                temp = File.createTempFile("loader-", ".tmp", cached.getParentFile());

                log.info("Downloading " + url);
                HttpRequest.get(new URL(url)).execute().expectResponseCode(200).saveContent(temp);

                String published = HttpRequest.get(new URL(url + ".sha1")).execute().expectResponseCode(200)
                        .returnContent().asString("UTF-8").trim();
                // Some repositories put the file name after the hash
                String expected = published.split("\\s+")[0].toLowerCase();
                String actual = Files.hash(temp, Hashing.sha1()).toString();
                if (!actual.equals(expected)) {
                    problems.add(url + ": the file's SHA-1 is " + actual + ", but the repository says " + expected);
                    continue;
                }

                if (!temp.renameTo(cached)) {
                    throw new IOException("could not move the download to " + cached.getAbsolutePath());
                }
                return cached;
            } catch (IOException e) {
                problems.add(url + ": " + e.getMessage());
            } finally {
                if (temp != null) temp.delete();
            }
        }

        StringBuilder message = new StringBuilder("Could not get " + type.getServerPackCreatorName() + " " +
                loaderVersion + " for Minecraft " + gameVersion + ". Check the versions in pack.toml.");
        for (String problem : problems) {
            message.append("\n  - ").append(problem);
        }
        throw new IOException(message.toString());
    }

}
