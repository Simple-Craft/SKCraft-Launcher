/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import com.fasterxml.jackson.dataformat.toml.TomlMapper;
import com.google.common.base.Charsets;
import com.google.common.io.Files;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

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
        if (words.get(1).equals("export")) {
            export(new File(args[0]), pack, words);
            return;
        }
        String name = words.get(0).equals("update") ? "update" : words.get(words.size() == 3 ? 2 : 3);
        File script = new File(args[0], name.replaceAll("[^a-z0-9-]", "_"));
        copy(script, pack);
        File output = new File(script, "output.txt");
        System.out.println(output.isFile() ? Files.toString(output, Charsets.UTF_8) : "Failed to add project: none");
        if (!output.isFile()) System.exit(1);
    }

    /**
     * Like the real one: the files are in a folder by their name, and a mod that has none there is one that a
     * person has to download. Fails when there is no such folder.
     */
    private static void export(File scripts, File pack, List<String> words) throws Exception {
        if (!words.get(2).equals("-o") || !words.get(4).equals("--cache")) throw new IllegalArgumentException();
        File web = new File(scripts, "web");
        if (!web.isDirectory()) {
            System.out.println("Error retrieving external files: no connection");
            System.exit(1);
        }
        StringBuilder manual = new StringBuilder();
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(words.get(3)))) {
            zip.putNextEntry(new ZipEntry("overrides/"));
            for (String folder : new String[]{"mods", "resourcepacks"}) {
                File[] files = new File(pack, folder).listFiles();
                if (files == null) continue;
                for (File file : files) {
                    PackwizMod mod = new TomlMapper().readValue(file, PackwizMod.class);
                    File data = new File(web, mod.getFilename());
                    if (data.isFile()) {
                        zip.putNextEntry(new ZipEntry((PackwizMod.SIDE_CLIENT.equals(mod.getSide()) ? "client-" : "") +
                                "overrides/" + folder + "/" + mod.getFilename()));
                        Files.copy(data, zip);
                    } else {
                        manual.append("Some [Mod] (new) (").append(mod.getFilename()).append(") from https://x/files/1\n");
                    }
                }
            }
        }
        if (manual.length() > 0) {
            System.out.println("Found some manual downloads:\n" + manual + "Once you have done so, re-run this command.");
            System.exit(1);
        }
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
