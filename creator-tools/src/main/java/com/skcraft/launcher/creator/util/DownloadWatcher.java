/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.creator.util;

import com.google.common.hash.HashFunction;
import com.google.common.io.Files;
import com.skcraft.launcher.builder.packwiz.ModFetcher;
import com.skcraft.launcher.builder.packwiz.ModFetcher.MissingFileException;
import lombok.extern.java.Log;

import java.io.File;
import java.io.IOException;
import java.util.*;

/**
 * Finds the mods that a person downloads with a browser, by their hash, so their names don't matter.
 */
@Log
public class DownloadWatcher {

    private final List<MissingFileException> wanted;
    /** The size and time of the files that were looked at, so that only new and changed ones are read. */
    private final Map<File, String> seen = new HashMap<File, String>();

    public DownloadWatcher(Collection<MissingFileException> wanted) {
        this.wanted = new ArrayList<MissingFileException>(wanted);
    }

    /** Look for a file again after all, as the one that was found could not be used. */
    public void lookAgain(MissingFileException missing, File file) {
        wanted.add(missing);
        seen.remove(file);
    }

    /**
     * Look for wanted files in a folder. Each is only given once.
     *
     * @return the files that were found, by what they are for
     */
    public Map<MissingFileException, File> scan(File dir) throws InterruptedException {
        Map<MissingFileException, File> found = new LinkedHashMap<MissingFileException, File>();
        File[] files = dir.listFiles();
        if (files == null) return found;

        // The newest first, as that is most likely the one
        Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
        for (File file : files) {
            if (wanted.isEmpty()) break;
            if (Thread.interrupted()) throw new InterruptedException();

            // Browsers give a file this name when it is complete, or keep an empty file with it until then
            String name = file.getName().toLowerCase();
            if (!name.endsWith(".jar") && !name.endsWith(".zip")) continue;
            String state = file.length() + " " + file.lastModified();
            if (!file.isFile() || file.length() == 0 || state.equals(seen.get(file))) continue;

            try {
                Map<String, String> hashes = new HashMap<String, String>();
                for (Iterator<MissingFileException> it = wanted.iterator(); it.hasNext(); ) {
                    MissingFileException missing = it.next();
                    String hash = hashes.get(missing.getHashFormat());
                    if (hash == null) {
                        HashFunction function = ModFetcher.hashFunction(missing.getHashFormat());
                        hash = Files.hash(file, function).toString();
                        hashes.put(missing.getHashFormat(), hash);
                    }
                    if (hash.equals(missing.getHash())) {
                        found.put(missing, file);
                        it.remove();
                    }
                }
                seen.put(file, state);
            } catch (IOException e) {
                // Such as a file that the browser or a virus scanner has open. The next scan tries again.
                log.fine("Can't read " + file + " yet: " + e.getMessage());
            }
        }
        return found;
    }

}
