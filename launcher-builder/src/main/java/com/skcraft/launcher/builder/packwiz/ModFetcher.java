/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.base.Strings;
import com.google.common.hash.HashFunction;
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
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/**
 * Downloads the files that {@code .pw.toml} files describe into a cache folder,
 * and checks each one against the hash in its {@code .pw.toml}.
 *
 * <p>A file is looked for in this order: its download URL, the CurseForge API (for
 * files that have no URL because CurseForge has to be asked for it), and the
 * folder of vendored files. The vendored files are for mods that can't be
 * downloaded by a program: {@code <vendor URL>/<hash>/<filename>}.</p>
 */
@Log
public class ModFetcher {

    public static final String CURSEFORGE_KEY_ENV = "CURSEFORGE_API_KEY";

    private static final String NOT_ALLOWED =
            "CurseForge: the author of this mod doesn't allow other programs to download it";

    private final File cacheDir;
    /** The CurseForge API key, or null to skip the CurseForge API. */
    @Getter @Setter private String curseforgeApiKey;
    @Getter @Setter private String curseforgeApiUrl = "https://api.curseforge.com";
    /** The URL of the folder of vendored files, or null if there is none. */
    @Getter @Setter private String vendorUrl;
    /** The published version of the pack, to get files from that need a key elsewhere, or null. */
    @Getter @Setter private PublishedPack publishedPack;
    /** How many files had to be downloaded, as the rest were in the cache. */
    @Getter private int downloadCount;

    public ModFetcher(@NonNull File cacheDir) {
        this.cacheDir = cacheDir;
        this.curseforgeApiKey = Strings.emptyToNull(System.getenv(CURSEFORGE_KEY_ENV));
    }

    /**
     * Get the file that a {@code .pw.toml} describes.
     *
     * @param mod the contents of the .pw.toml
     * @param source the path of the .pw.toml, for messages
     * @return the file in the cache, which must not be changed
     * @throws IOException if the file can't be downloaded from anywhere, or no copy has the right hash
     */
    public File fetch(@NonNull PackwizMod mod, @NonNull String source) throws IOException, InterruptedException {
        PackwizMod.Download download = mod.getDownload();
        String filename = mod.getFilename();
        String format = Strings.nullToEmpty(download.getHashFormat()).toLowerCase();
        String hash = Strings.nullToEmpty(download.getHash()).toLowerCase();

        if (Strings.isNullOrEmpty(filename)) {
            throw new IOException(source + " has no filename");
        }
        if (hash.isEmpty()) {
            throw new IOException(source + " has no hash. Run 'packwiz refresh', or add the mod again.");
        }

        HashFunction hf = hashFunction(format);
        if (hf == null) {
            throw new IOException(source + " uses the hash format '" + format + "', which can't be checked here. " +
                    "Add the mod again with a current packwiz to get a sha1 or sha512 hash.");
        }

        File cached = cachedFile(format, hash);
        if (cached.isFile()) {
            if (Files.hash(cached, hf).toString().equals(hash)) {
                return cached;
            }
            log.warning("The cached copy of " + filename + " is damaged, downloading it again");
            cached.delete();
        }

        List<String> problems = new ArrayList<String>();
        boolean blocked = false;
        boolean uploadNeeded = false;

        // 1. The URL in the file
        String url = Strings.emptyToNull(download.getUrl());
        if (url != null && tryDownload(url, cached, hf, hash, problems)) {
            return cached;
        }

        // 2. CurseForge, which only gives URLs out through its API
        PackwizMod.Curseforge curseforge = mod.getCurseforge();
        boolean needsCurseforge = curseforge != null &&
                (url == null || PackwizMod.MODE_CURSEFORGE.equals(download.getMode()));
        if (needsCurseforge) {
            if (curseforgeApiKey == null) {
                problems.add("CurseForge: " + CURSEFORGE_KEY_ENV + " is not set, so CurseForge was not asked");
                uploadNeeded = true;
            } else {
                String curseforgeUrl = findCurseforgeUrl(curseforge, problems);
                blocked = NOT_ALLOWED.equals(problems.isEmpty() ? null : problems.get(problems.size() - 1));
                uploadNeeded = curseforgeUrl == null;
                if (curseforgeUrl != null && tryDownload(curseforgeUrl, cached, hf, hash, problems)) {
                    return cached;
                }
            }
        }

        // 3. The pack files that players use, which list their contents by SHA-1
        if (publishedPack != null && "sha1".equals(format) && tryPublished(filename, cached, hash, problems)) {
            return cached;
        }

        // 4. Our own copy
        if (vendorUrl != null) {
            String vendored = vendorUrl + (vendorUrl.endsWith("/") ? "" : "/") + hash + "/" + encodePath(filename);
            if (tryDownload(vendored, cached, hf, hash, problems)) {
                return cached;
            }
        } else {
            problems.add("Vendored files: no vendor URL was given");
        }

        throw new MissingFileException(mod, source, format, hash, blocked, uploadNeeded, problems);
    }

    private File cachedFile(String format, String hash) {
        return new File(cacheDir, format + "/" + hash.substring(0, Math.min(2, hash.length())) + "/" + hash);
    }

    /**
     * Put a file that a person downloaded in the cache, where {@link #fetch} finds it.
     *
     * @param file the download, which is copied
     * @return the file in the cache
     * @throws IOException if it is another file than the missing one, or it can't be copied
     */
    public File store(@NonNull MissingFileException missing, @NonNull File file) throws IOException {
        File cached = cachedFile(missing.getHashFormat(), missing.getHash());
        cached.getParentFile().mkdirs();
        File temp = File.createTempFile("store-", ".tmp", cached.getParentFile());
        try {
            Files.copy(file, temp);
            if (!Files.hash(temp, hashFunction(missing.getHashFormat())).toString().equals(missing.getHash())) {
                throw new IOException(file.getName() + " is not the file that the pack needs");
            }
            cached.delete();
            if (!temp.renameTo(cached)) {
                throw new IOException("could not move the file to " + cached.getAbsolutePath());
            }
            return cached;
        } finally {
            temp.delete();
        }
    }

    /**
     * A file that no source had, so someone has to download it by hand and upload it to the vendored files.
     */
    @Getter
    public static class MissingFileException extends IOException {
        private final String filename;
        /** The name of the mod. */
        private final String modName;
        /** The .pw.toml that wants the file. */
        private final String source;
        private final String hashFormat;
        private final String hash;
        /** The CurseForge project and file, or null. */
        private final PackwizMod.Curseforge curseforge;
        /** Whether CurseForge said that only people may download the file. False when it was not asked. */
        private final boolean blocked;
        /**
         * Whether the vendored files need a copy, as far as is known: CurseForge gave no address to download the
         * file from, or could not be asked. {@link CurseforgeCheck} can still find that it isn't needed.
         */
        private final boolean uploadNeeded;
        private final List<String> problems;

        MissingFileException(PackwizMod mod, String source, String hashFormat, String hash, boolean blocked,
                             boolean uploadNeeded, List<String> problems) {
            super(describe(mod.getFilename(), source, hash + "/" + mod.getFilename(), page(mod.getCurseforge()), problems));
            this.filename = mod.getFilename();
            this.modName = Strings.isNullOrEmpty(mod.getName()) ? mod.getFilename() : mod.getName();
            this.source = source;
            this.hashFormat = hashFormat;
            this.hash = hash;
            this.curseforge = mod.getCurseforge();
            this.blocked = blocked;
            this.uploadNeeded = uploadNeeded;
            this.problems = problems;
        }

        /** Where in the vendored files the file has to be uploaded: {@code <hash>/<filename>}. */
        public String getVendorPath() {
            return hash + "/" + filename;
        }

        /** Where a person can download the file, in words, or null if it isn't known. */
        public String getPage() {
            return page(curseforge);
        }

        private static String page(PackwizMod.Curseforge curseforge) {
            return curseforge != null ? projectPage(curseforge) + " (file " + curseforge.getFileId() + ")" : null;
        }

        private static String projectPage(PackwizMod.Curseforge curseforge) {
            return "https://www.curseforge.com/projects/" + curseforge.getProjectId();
        }

        /** The mod's page, or null if it isn't known. */
        public String getProjectPage() {
            return curseforge != null ? projectPage(curseforge) : null;
        }

        /**
         * The page that downloads this very file, or null if it isn't known. CurseForge needs the mod's name in
         * the address. packwiz names the .pw.toml after it, but someone may have renamed that, so the page
         * may not exist.
         */
        public String getDownloadPage() {
            if (curseforge == null || !source.endsWith(PackwizMod.FILE_SUFFIX)) return null;
            String slug = source.substring(source.lastIndexOf('/') + 1, source.length() - PackwizMod.FILE_SUFFIX.length());
            String kind = source.startsWith("resourcepacks/") ? "texture-packs"
                    : source.startsWith("shaderpacks/") ? "shaders" : "mc-mods";
            try {
                return "https://www.curseforge.com/minecraft/" + kind + "/" + encodePath(slug) + "/download/" +
                        curseforge.getFileId();
            } catch (IOException e) {
                return null;
            }
        }

        private static String describe(String filename, String source, String vendorPath, String page,
                                       List<String> problems) {
            StringBuilder message = new StringBuilder("Could not get " + filename + " (" + source + "):");
            for (String problem : problems) {
                message.append("\n  - ").append(problem);
            }
            message.append("\nIf the mod can't be downloaded by a program, download it by hand");
            if (page != null) {
                message.append(" (").append(page).append(")");
            }
            message.append(" and upload it to the vendored files as ").append(vendorPath);
            return message.toString();
        }
    }

    private boolean tryDownload(String url, File dest, HashFunction hf, String expected, List<String> problems)
            throws InterruptedException {
        File temp = null;
        try {
            dest.getParentFile().mkdirs();
            temp = File.createTempFile("fetch-", ".tmp", dest.getParentFile());

            log.info("Downloading " + url);
            HttpRequest.get(new URL(url)).execute().expectResponseCode(200).saveContent(temp);

            String actual = Files.hash(temp, hf).toString();
            if (!actual.equals(expected)) {
                problems.add(url + ": the file's hash is " + actual + ", expected " + expected);
                return false;
            }

            dest.delete();
            if (!temp.renameTo(dest)) {
                throw new IOException("could not move the download to " + dest.getAbsolutePath());
            }
            downloadCount++;
            return true;
        } catch (IOException e) {
            problems.add(url + ": " + e.getMessage());
            return false;
        } finally {
            if (temp != null) temp.delete();
        }
    }

    private boolean tryPublished(String filename, File dest, String sha1, List<String> problems)
            throws InterruptedException {
        try {
            File file = publishedPack.fetch(sha1, new File(cacheDir, "published"), filename);
            if (file == null) {
                problems.add("Published pack: no published version of the pack has this file");
                return false;
            }
            dest.getParentFile().mkdirs();
            Files.move(file, dest);
            downloadCount++;
            return true;
        } catch (IOException e) {
            problems.add("Published pack: " + e.getMessage());
            return false;
        }
    }

    /**
     * Ask CurseForge for the download URL of a file.
     *
     * @return the URL, or null if CurseForge doesn't give one for this file
     */
    private String findCurseforgeUrl(PackwizMod.Curseforge curseforge, List<String> problems)
            throws InterruptedException {
        String api = curseforgeApiUrl + (curseforgeApiUrl.endsWith("/") ? "" : "/") + "v1/mods/" +
                curseforge.getProjectId() + "/files/" + curseforge.getFileId();
        try {
            JsonNode response = HttpRequest.get(new URL(api))
                    .header("x-api-key", curseforgeApiKey)
                    .header("Accept", "application/json")
                    .execute()
                    .expectResponseCode(200)
                    .returnContent()
                    .asJson(JsonNode.class);

            JsonNode url = response.path("data").path("downloadUrl");
            if (url.isTextual() && !url.asText().isEmpty()) {
                return url.asText();
            }

            problems.add(NOT_ALLOWED);
            return null;
        } catch (IOException e) {
            problems.add("CurseForge (" + api + "): " + e.getMessage());
            return null;
        }
    }

    /** The function for a hash format of packwiz, or null if there is none here. */
    public static HashFunction hashFunction(String format) {
        if ("sha1".equals(format)) return Hashing.sha1();
        if ("sha256".equals(format)) return Hashing.sha256();
        if ("sha512".equals(format)) return Hashing.sha512();
        if ("md5".equals(format)) return Hashing.md5();
        return null;
    }

    /** Encode a file name for use in a URL path, keeping it readable. */
    public static String encodePath(String filename) throws IOException {
        StringBuilder encoded = new StringBuilder();
        for (String part : filename.split("/", -1)) {
            if (encoded.length() > 0) encoded.append('/');
            encoded.append(URLEncoder.encode(part, "UTF-8").replace("+", "%20"));
        }
        return encoded.toString();
    }

}
