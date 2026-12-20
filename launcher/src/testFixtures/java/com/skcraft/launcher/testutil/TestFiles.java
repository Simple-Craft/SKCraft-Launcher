/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.testutil;

import com.google.common.hash.Hashing;
import com.google.common.io.Files;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Random;

/**
 * Deterministic test content.
 */
public final class TestFiles {

    private TestFiles() {
    }

    /** Random bytes, which don't compress (like a jar). */
    public static byte[] randomBytes(Random random, int size) {
        byte[] data = new byte[size];
        random.nextBytes(data);
        return data;
    }

    /** Repetitive text, which compresses well (like a config file). */
    public static byte[] text(Random random, int size) {
        String[] words = {"enabled", "true", "false", "speed", "# comment", "B:", "I:", "S:", "general {", "}",
                "maxEntities", "spawnRate", "=", "\n", "    "};
        StringBuilder builder = new StringBuilder();
        while (builder.length() < size) {
            builder.append(words[random.nextInt(words.length)]).append(' ');
        }
        return builder.substring(0, size).getBytes(StandardCharsets.UTF_8);
    }

    public static File write(File file, byte[] data) throws IOException {
        file.getAbsoluteFile().getParentFile().mkdirs();
        Files.write(data, file);
        return file;
    }

    public static String sha1(byte[] data) {
        return Hashing.sha1().hashBytes(data).toString();
    }

    public static String sha1(File file) throws IOException {
        return Files.hash(file, Hashing.sha1()).toString();
    }

    public static byte[] read(File file) throws IOException {
        return Files.toByteArray(file);
    }
}
