/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import com.google.common.io.ByteStreams;
import com.google.common.io.Files;
import com.skcraft.launcher.builder.packwiz.ModFetcher.MissingFileException;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.java.Log;
import org.apache.commons.io.FileUtils;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.logging.Level;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Lets packwiz get the CurseForge mods that {@link ModFetcher} has no key for.
 *
 * <p>packwiz may ask CurseForge with a key of its own. Its export downloads every mod of a pack, or
 * lists the ones that only people may download and stops. This exports a temporary pack that has
 * only the missing mods.</p>
 */
@Log
@RequiredArgsConstructor
public class CurseforgeCheck {

    private static final String[] OVERRIDES = {"overrides/", "client-overrides/", "server-overrides/"};

    @NonNull private final File packDir;
    @NonNull private final PackwizCommand packwiz;
    @NonNull private final ModFetcher fetcher;

    /** Whether CurseForge was not asked about a file yet. */
    public static boolean canCheck(MissingFileException missing) {
        return missing.getCurseforge() != null && missing.isUploadNeeded() && !missing.isBlocked();
    }

    /**
     * Put the files that packwiz can download in the cache of the fetcher.
     *
     * @return the files that are still missing: a person has to download them
     */
    public List<MissingFileException> fetch(@NonNull List<MissingFileException> files) throws InterruptedException {
        List<MissingFileException> left = new ArrayList<MissingFileException>(files);
        List<MissingFileException> wanted = new ArrayList<MissingFileException>();
        for (MissingFileException file : files) {
            if (canCheck(file)) wanted.add(file);
        }

        File temp = null;
        try {
            if (!wanted.isEmpty()) {
                temp = java.nio.file.Files.createTempDirectory("curseforge-check-").toFile();
                // The second time is without the mods that made packwiz stop
                if (!export(temp, "first", wanted, left) && !wanted.isEmpty()) export(temp, "second", wanted, left);
            }
        } catch (IOException e) {
            log.log(Level.WARNING, "packwiz can't get the missing mods", e);
        } finally {
            if (temp != null) delete(temp);
        }
        return left;
    }

    private static void delete(File dir) {
        try {
            FileUtils.deleteDirectory(dir);
        } catch (IOException e) {
            log.log(Level.WARNING, "Can't delete " + dir, e);
        }
    }

    /**
     * @param wanted what to export. Mods that only people may download are taken out.
     * @param left the files that were found are taken out
     * @return false if packwiz stopped at such mods, so that the others were not downloaded
     */
    private boolean export(File temp, String name, List<MissingFileException> wanted, List<MissingFileException> left)
            throws IOException, InterruptedException {
        File pack = new File(temp, name);
        pack.mkdirs();
        Files.copy(new File(packDir, PackwizPack.FILENAME), new File(pack, PackwizPack.FILENAME));
        Files.touch(new File(pack, "index.toml"));
        for (MissingFileException file : wanted) {
            File target = new File(pack, file.getSource());
            target.getParentFile().mkdirs();
            Files.copy(new File(packDir, file.getSource()), target);
        }

        File zip = new File(temp, name + ".mrpack");
        // In the usual cache can be files that a person downloaded, which packwiz would not say
        PackwizCommand.Result result = packwiz.execute(pack, "modrinth", "export", "-o", zip.getAbsolutePath(),
                "--cache", new File(temp, "cache").getAbsolutePath());
        if (result.getCode() == 0) {
            takeFiles(zip, new File(temp, "file"), wanted, left);
            return true;
        }

        boolean stopped = false;
        for (Iterator<MissingFileException> it = wanted.iterator(); it.hasNext(); ) {
            if (isListed(it.next(), result.getLines())) {
                it.remove();
                stopped = true;
            }
        }
        if (!stopped) throw new IOException("packwiz stopped with code " + result.getCode());
        return false;
    }

    /** Whether packwiz printed "name (file name) from address", for a mod that a person has to download. */
    private static boolean isListed(MissingFileException file, List<String> lines) {
        for (String line : lines) {
            if (line.contains(" (" + file.getFilename() + ") from ")) return true;
        }
        return false;
    }

    private void takeFiles(File zip, File temp, List<MissingFileException> wanted, List<MissingFileException> left)
            throws IOException {
        try (ZipFile zipFile = new ZipFile(zip)) {
            for (MissingFileException file : wanted) {
                String path = file.getSource().substring(0, file.getSource().lastIndexOf('/') + 1) + file.getFilename();
                for (String folder : OVERRIDES) {
                    ZipEntry entry = zipFile.getEntry(folder + path);
                    if (entry == null) continue;
                    try {
                        try (InputStream in = zipFile.getInputStream(entry); OutputStream out = new FileOutputStream(temp)) {
                            ByteStreams.copy(in, out);
                        }
                        fetcher.store(file, temp);
                        left.remove(file);
                    } catch (IOException e) {
                        log.log(Level.WARNING, "Can't use " + file.getFilename() + " from packwiz", e);
                    }
                    break;
                }
            }
        }
    }

}
