/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import com.google.common.base.Charsets;
import com.google.common.collect.ImmutableSet;
import com.google.common.io.Files;
import com.skcraft.launcher.builder.FnMatch;
import lombok.extern.java.Log;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Decides which files of a packwiz pack folder are not part of the modpack.
 *
 * <p>The pack's own files in its root folder are never part of it, and neither is
 * what packwiz itself always leaves out. More files can
 * be left out with a {@code .packwizignore} file, of which the simple patterns
 * are understood: a name ({@code README.md}, {@code *.md}) matches in every
 * folder, a path ({@code docs/notes.txt}, {@code /build}) matches from the pack
 * folder, and a pattern ending in {@code /} only matches folders. Patterns
 * starting with {@code !} are not supported and are skipped.</p>
 */
@Log
public class PackwizIgnore {

    public static final String FILENAME = ".packwizignore";

    /** Files in the root of a pack folder that describe the pack rather than belong to it. */
    private static final Set<String> ROOT_FILES = ImmutableSet.of(
            PackwizPack.FILENAME, PackwizPack.INDEX_FILENAME, "modpack.json", "serverpackcreator.conf",
            PackImporter.PENDING_FILENAME,
            "README.md", "CHANGELOG.md", "LICENSE", "LICENSE.md", "LICENSE.txt");

    private static final EnumSet<FnMatch.Flag> NAME_FLAGS = EnumSet.noneOf(FnMatch.Flag.class);
    private static final EnumSet<FnMatch.Flag> PATH_FLAGS = EnumSet.of(FnMatch.Flag.PATHNAME);

    /** What packwiz leaves out of every pack. */
    private static final String[] DEFAULTS = {".DS_Store", "/*.zip", "*.mrpack", "packwiz.exe", "packwiz"};

    private final List<Pattern> patterns = new ArrayList<Pattern>();

    PackwizIgnore() {
        for (String line : DEFAULTS) {
            add(line);
        }
    }

    public static PackwizIgnore load(File packDir) throws IOException {
        PackwizIgnore ignore = new PackwizIgnore();
        File file = new File(packDir, FILENAME);
        if (file.isFile()) {
            for (String line : Files.readLines(file, Charsets.UTF_8)) {
                ignore.add(line);
            }
        }
        return ignore;
    }

    void add(String line) {
        String text = line.trim();
        if (text.isEmpty() || text.startsWith("#")) return;
        if (text.startsWith("!")) {
            log.warning(FILENAME + ": '" + text + "' is skipped, patterns starting with ! are not supported");
            return;
        }

        Pattern pattern = new Pattern();
        if (text.endsWith("/")) {
            pattern.directoryOnly = true;
            text = text.substring(0, text.length() - 1);
        }
        if (text.startsWith("/")) {
            pattern.path = true;
            text = text.substring(1);
        } else if (text.contains("/")) {
            pattern.path = true;
        }
        if (text.isEmpty()) return;

        pattern.glob = text;
        patterns.add(pattern);
    }

    /**
     * @param path the path from the pack folder, with forward slashes
     * @param directory true if the path is a folder
     * @return true if the file or folder is not part of the modpack
     */
    public boolean isIgnored(String path, boolean directory) {
        String name = path.substring(path.lastIndexOf('/') + 1);

        if (!directory && !path.contains("/") && (name.startsWith(".") || ROOT_FILES.contains(name))) {
            return true;
        }
        if (directory && name.startsWith(".")) {
            return true;
        }

        for (Pattern pattern : patterns) {
            if (pattern.directoryOnly && !directory) continue;

            if (pattern.path) {
                if (FnMatch.fnmatch(pattern.glob, path, PATH_FLAGS)) return true;
            } else if (FnMatch.fnmatch(pattern.glob, name, NAME_FLAGS)) {
                return true;
            }
        }

        return false;
    }

    private static class Pattern {
        String glob;
        boolean path;
        boolean directoryOnly;
    }

}
