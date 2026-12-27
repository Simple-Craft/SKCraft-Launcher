/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.serversync;

import com.beust.jcommander.JCommander;
import com.beust.jcommander.ParameterException;
import com.skcraft.launcher.Launcher;
import com.skcraft.launcher.install.HttpDownloader;
import com.skcraft.launcher.install.InstallExtras;
import com.skcraft.launcher.install.InstallLog;
import com.skcraft.launcher.install.Installer;
import com.skcraft.launcher.install.UpdateCache;
import com.skcraft.launcher.model.loader.LocalLoader;
import com.skcraft.launcher.model.modpack.FileInstall;
import com.skcraft.launcher.model.modpack.Manifest;
import com.skcraft.launcher.model.modpack.ManifestEntry;
import com.skcraft.launcher.persistence.Persistence;
import com.skcraft.launcher.util.HttpRequest;
import com.skcraft.launcher.util.SharedLocale;
import com.skcraft.launcher.util.SimpleLogFormatter;
import lombok.Data;
import lombok.Getter;
import lombok.NonNull;
import lombok.Setter;
import lombok.extern.java.Log;
import org.apache.commons.io.FilenameUtils;

import java.io.File;
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.logging.Level;

/**
 * Brings the modpack files of a dedicated server up to date, the way the launcher
 * does for a player. Run it before the server starts.
 *
 * <p>It reads a server manifest (built with {@code --side server}) and downloads
 * what is new or changed from the same pack files that players download from. Files
 * that a newer version of the modpack no longer has are deleted, but only files
 * that this tool installed: worlds, logs and anything else on the server are never
 * touched. What was installed is remembered in the {@code .packsync} folder.</p>
 */
@Log
public class ServerSync {

    public static final String STATE_DIRNAME = ".packsync";
    private static final int LISTED_PATHS = 40;

    private final URL manifestUrl;
    private final File dir;
    private final File stateDir;
    private final File logFile;
    private final File cacheFile;

    /** Folders in which files that are not from the modpack are moved to a backup. */
    @Getter @Setter private List<String> pruneDirs = new ArrayList<String>();
    /** Only work out what would change. */
    @Getter @Setter private boolean dryRun;
    /** The time between download attempts in milliseconds, or -1 for the default. */
    @Getter @Setter private int retryDelay = -1;
    /** True from when files in the server folder start to change until every change is recorded. */
    @Getter private boolean applying;

    public ServerSync(@NonNull URL manifestUrl, @NonNull File dir) throws IOException {
        this.manifestUrl = manifestUrl;
        this.dir = dir.getCanonicalFile();
        this.stateDir = new File(this.dir, STATE_DIRNAME);
        this.logFile = new File(stateDir, "install_log.json");
        this.cacheFile = new File(stateDir, "update_cache.json");
    }

    /**
     * What a sync changed, or would change.
     */
    @Data
    public static class Result {
        private String name;
        private String version;
        private boolean dryRun;
        /** Files that were new or changed. */
        private Set<String> installed = new TreeSet<String>();
        /** Files of an earlier version that were deleted. */
        private Set<String> removed = new TreeSet<String>();
        /** Files that were not from the modpack and were moved to the backup folder. */
        private Set<String> pruned = new TreeSet<String>();
        private int fileCount;
        private File backupDir;
    }

    /**
     * @return true if this server folder has been synced before
     */
    public boolean hasPreviousSync() {
        return logFile.isFile();
    }

    public Result sync() throws Exception {
        InstallLog previousLog = Persistence.read(logFile, InstallLog.class);
        UpdateCache updateCache = Persistence.read(cacheFile, UpdateCache.class);

        log.info("Reading " + manifestUrl);
        HttpRequest.BufferedResponse response = HttpRequest.get(manifestUrl)
                .execute()
                .expectResponseCode(200)
                .returnContent();
        Manifest manifest = response.asJson(Manifest.class);

        if (manifest.getMinimumVersion() > Launcher.PROTOCOL_VERSION) {
            throw new IOException("The modpack needs a newer version of this tool. Download the " +
                    "launcher-server-sync jar that goes with the current launcher.");
        }
        // A manifest for players has the game in it, and client-only mods that can stop a server from starting
        if (manifest.getVersionManifest() != null) {
            throw new IOException(manifestUrl + " is the manifest that players install, not the one for " +
                    "servers. The server manifest is built with --side server, and its name usually ends " +
                    "in -server.json.");
        }
        if (manifest.getBaseUrl() == null) {
            manifest.setBaseUrl(manifestUrl);
        }

        Result result = new Result();
        result.setName(manifest.getName());
        result.setVersion(manifest.getVersion());
        result.setDryRun(dryRun);

        Installer installer = new Installer(new File(stateDir, "temp"));
        HttpDownloader downloader = (HttpDownloader) installer.getDownloader();
        if (retryDelay >= 0) {
            downloader.setRetryDelay(retryDelay);
        }

        InstallLog currentLog = new InstallLog();
        currentLog.setBaseDir(dir);
        InstallExtras extras = new InstallExtras(dir, new HashMap<String, LocalLoader>());

        // Queue what is missing or changed. Nothing in the server folder changes yet.
        List<FileInstall> files = new ArrayList<FileInstall>();
        Set<String> wanted = new HashSet<String>();
        for (ManifestEntry entry : manifest.getTasks()) {
            // Anything else is for installing a mod loader on a player's computer
            if (!(entry instanceof FileInstall)) continue;

            FileInstall file = (FileInstall) entry;
            if (file.getWhen() != null && !file.getWhen().matches()) continue;

            String path = file.getTargetPath();
            checkPath(path);
            files.add(file);
            wanted.add(path);
            file.install(installer, currentLog, updateCache, extras);
        }
        result.setFileCount(files.size());

        for (FileInstall file : files) {
            if (!currentLog.has(file.getTargetPath())) {
                result.getInstalled().add(file.getTargetPath());
            }
        }

        if (dryRun) {
            for (Map.Entry<String, Set<String>> entry : previousLog.getEntrySet()) {
                for (String path : entry.getValue()) {
                    if (!wanted.contains(path) && new File(dir, path).exists()) {
                        result.getRemoved().add(path);
                    }
                }
            }
            prune(wanted, result);
            return result;
        }

        stateDir.mkdirs();
        if (!result.getInstalled().isEmpty()) {
            log.info("Downloading " + result.getInstalled().size() + " file(s)...");
            download(installer, downloader);
        }

        // From here on a failure can leave the server with files of two versions
        applying = true;
        installer.execute(null);
        installer.executeLate(null);

        for (Map.Entry<String, Set<String>> entry : previousLog.getEntrySet()) {
            for (String path : entry.getValue()) {
                if (!currentLog.has(path)) {
                    File file = new File(dir, path);
                    if (file.exists()) {
                        if (!file.delete()) {
                            throw new IOException("Could not delete " + file.getAbsolutePath() +
                                    ", which the modpack no longer has");
                        }
                        result.getRemoved().add(path);
                    }
                }
            }
        }

        prune(wanted, result);

        // Remember the version of every file, so a file that is changed on the server is
        // left alone until the modpack itself changes that file
        for (FileInstall file : files) {
            updateCache.mark(FilenameUtils.normalize(file.getTargetPath()), file.getImpliedVersion());
        }

        Persistence.write(logFile, currentLog);
        Persistence.write(cacheFile, updateCache);
        response.saveContent(new File(stateDir, "manifest.json"));
        applying = false;

        deleteRecursively(installer.getTempDir());
        return result;
    }

    private void download(Installer installer, final HttpDownloader downloader)
            throws IOException, InterruptedException {
        Thread progress = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    while (true) {
                        Thread.sleep(5000);
                        double done = downloader.getProgress();
                        if (done >= 0) {
                            log.info(String.format("Downloading... %d%%", Math.round(Math.min(1, done) * 100)));
                        }
                    }
                } catch (InterruptedException ignored) {
                }
            }
        }, "Download progress");
        progress.setDaemon(true);
        progress.start();

        try {
            installer.download();
        } finally {
            progress.interrupt();
        }
    }

    /**
     * Move the files in the pruned folders that are not from the modpack to a backup folder.
     */
    private void prune(Set<String> wanted, Result result) throws IOException {
        if (pruneDirs.isEmpty()) return;

        File backupDir = new File(stateDir, "backup-" + new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date()));

        for (String name : pruneDirs) {
            String prefix = name.replace('\\', '/').replaceAll("^/+|/+$", "");
            checkPath(prefix);
            if (prefix.isEmpty() || prefix.equals(".")) {
                throw new IOException("The server folder itself can't be pruned, only folders in it such as mods");
            }

            File[] children = new File(dir, prefix).listFiles();
            if (children == null) continue;

            for (File child : children) {
                String path = prefix + "/" + child.getName();
                if (!child.isFile() || wanted.contains(path)) continue;
                // In a dry run, files of an earlier version are still there, and are already listed
                if (result.getRemoved().contains(path)) continue;

                result.getPruned().add(path);
                if (!dryRun) {
                    File dest = new File(backupDir, path);
                    dest.getParentFile().mkdirs();
                    if (!child.renameTo(dest)) {
                        throw new IOException("Could not move " + child.getAbsolutePath() + " to " +
                                dest.getAbsolutePath());
                    }
                }
            }
        }

        if (!result.getPruned().isEmpty() && !dryRun) {
            result.setBackupDir(backupDir);
        }
    }

    /** A manifest may only name files inside the server folder. */
    private static void checkPath(String path) throws IOException {
        String normalized = "/" + path.replace('\\', '/') + "/";
        if (path.startsWith("/") || path.startsWith("\\") || path.contains(":") || normalized.contains("/../")) {
            throw new IOException("'" + path + "' is not a path inside the server folder");
        }
    }

    private static void deleteRecursively(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        file.delete();
    }

    private static void logPaths(String title, Set<String> paths) {
        if (paths.isEmpty()) return;

        log.info(title + " (" + paths.size() + "):");
        int listed = 0;
        for (String path : paths) {
            if (listed++ == LISTED_PATHS) {
                log.info("  ... and " + (paths.size() - LISTED_PATHS) + " more");
                break;
            }
            log.info("  " + path);
        }
    }

    /**
     * Log a failure so that it stands out in a console full of other lines: it is the last
     * thing this tool prints, and the server's own lines may come right after it.
     */
    private static void banner(String title, String reason, String... lines) {
        String rule = "==========================================================================";
        StringBuilder text = new StringBuilder();
        text.append('\n').append(rule).append('\n');
        text.append("  ").append(title).append('\n');
        text.append(rule).append('\n');
        for (String line : reason.split("\n")) {
            text.append("  ").append(line.trim().isEmpty() ? "" : line).append('\n');
        }
        text.append('\n');
        for (String line : lines) {
            text.append("  ").append(line).append('\n');
        }
        text.append(rule);
        log.severe(text.toString());
    }

    /**
     * Sync and report what happened.
     *
     * @param strict true to fail when the modpack can't be checked, even if an earlier sync worked
     * @return the exit code: 0 if the server can start, 1 if it should not
     */
    public static int run(ServerSync sync, boolean strict) {
        try {
            Result result = sync.sync();
            boolean dry = result.isDryRun();

            logPaths(dry ? "Would install" : "Installed", result.getInstalled());
            logPaths(dry ? "Would delete" : "Deleted", result.getRemoved());
            logPaths(dry ? "Would move to a backup folder" : "Moved to " + result.getBackupDir(), result.getPruned());

            if (result.getInstalled().isEmpty() && result.getRemoved().isEmpty() && result.getPruned().isEmpty()) {
                log.info(result.getName() + " " + result.getVersion() + " is up to date (" +
                        result.getFileCount() + " files).");
            } else if (dry) {
                log.info("Nothing was changed. Run without --dry-run to update to " + result.getName() + " " +
                        result.getVersion() + ".");
            } else {
                log.info("Updated to " + result.getName() + " " + result.getVersion() + " (" +
                        result.getFileCount() + " files).");
            }
            return 0;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 1;
        } catch (Exception e) {
            // An IOException says what went wrong in its message. Anything else is a bug, and its
            // stack trace is what shows where.
            if (e instanceof IOException) {
                log.log(Level.FINE, "Could not update the modpack", e);
            } else {
                log.log(Level.SEVERE, "Could not update the modpack", e);
            }
            String reason = e.getMessage() != null ? e.getMessage() : e.toString();

            if (sync.isApplying()) {
                banner("MODPACK UPDATE FAILED: DO NOT START THE SERVER", reason,
                        "The update stopped halfway, so the server may have files of two versions.",
                        "Fix the problem above and run this again before starting the server.");
                return 1;
            }
            if (!strict && sync.hasPreviousSync()) {
                banner("MODPACK UPDATE FAILED: STARTING WITH THE FILES OF THE LAST UPDATE", reason,
                        "No files were changed. The server starts with the version it had before,",
                        "so players with the new version may not be able to join.");
                return 0;
            }
            banner("MODPACK UPDATE FAILED: THE SERVER WILL NOT START", reason,
                    "No files were changed. This server was never synced, so it has no",
                    "version of the modpack to start with. Fix the problem above and start again.");
            return 1;
        }
    }

    public static void main(String[] args) throws IOException {
        SimpleLogFormatter.configureGlobalLogger();
        SharedLocale.loadBundle("com.skcraft.launcher.lang.Launcher", Locale.getDefault());

        ServerSyncOptions options = new ServerSyncOptions();
        JCommander commander = new JCommander(options);
        commander.setProgramName("launcher-server-sync");
        try {
            commander.parse(args);
        } catch (ParameterException e) {
            commander.usage();
            System.err.println("error: " + e.getMessage());
            System.exit(2);
            return;
        }
        if (options.isHelp()) {
            commander.usage();
            return;
        }

        URL url;
        try {
            url = new URL(options.getManifestUrl());
        } catch (MalformedURLException e) {
            System.err.println("error: --manifest-url is not a URL: " + options.getManifestUrl());
            System.exit(2);
            return;
        }

        ServerSync sync = new ServerSync(url, options.getDir());
        sync.setPruneDirs(options.getPruneDirs());
        sync.setDryRun(options.isDryRun());

        System.exit(run(sync, options.isStrict()));
    }

}
