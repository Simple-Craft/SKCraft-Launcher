/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import com.google.common.base.Charsets;
import com.google.common.io.Files;

import java.io.File;
import java.util.Arrays;
import java.util.List;

/**
 * A stand-in for the packwiz program. What a command does is in a folder: the files it
 * writes to the pack, and output.txt with what it prints.
 */
public class FakePackwiz {

    public static void main(String[] args) throws Exception {
        File pack = new File("").getAbsoluteFile();
        List<String> words = Arrays.asList(args).subList(1, args.length - 1);
        if (!args[args.length - 1].equals("-y")) throw new IllegalArgumentException("asks questions");

        if (words.get(0).equals("refresh")) {
            Files.append("refreshed\n", new File(pack, "index.toml"), Charsets.UTF_8);
            return;
        }
        String name = words.get(0).equals("update") ? "update" : words.get(words.size() == 3 ? 2 : 3);
        File script = new File(args[0], name.replaceAll("[^a-z0-9-]", "_"));
        copy(script, pack);
        File output = new File(script, "output.txt");
        System.out.println(output.isFile() ? Files.toString(output, Charsets.UTF_8) : "Failed to add project: none");
        if (!output.isFile()) System.exit(1);
    }

    private static void copy(File from, File to) throws Exception {
        File[] files = from.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.getName().equals("output.txt")) continue;
            File target = new File(to, file.getName());
            if (file.isDirectory()) {
                target.mkdirs();
                copy(file, target);
            } else {
                Files.copy(file, target);
            }
        }
    }

}
