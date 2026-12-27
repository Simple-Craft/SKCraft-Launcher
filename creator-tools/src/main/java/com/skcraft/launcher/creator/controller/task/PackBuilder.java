/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.creator.controller.task;

import com.skcraft.concurrency.ProgressObservable;
import com.skcraft.launcher.LauncherException;
import com.skcraft.launcher.LauncherUtils;
import com.skcraft.launcher.builder.PackageBuilder;
import com.skcraft.launcher.builder.packing.PackResult;
import com.skcraft.launcher.creator.model.creator.Pack;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import lombok.Getter;
import lombok.Setter;

public class PackBuilder implements Callable<PackBuilder>, ProgressObservable {

    private final Pack pack;
    private final File outputDir;
    private final String version;
    private final String manifestFilename;
    private final boolean clean;
    private final boolean downloadUrls;
    /** Put every object in one new pack instead of only new objects. */
    @Getter @Setter private boolean repack;
    /** What was packed, once the build has finished. */
    @Getter private PackResult packResult;

    public PackBuilder(Pack pack, File outputDir, String version, String manifestFilename, boolean clean, boolean downloadUrls) {
        this.pack = pack;
        this.outputDir = outputDir;
        this.version = version;
        this.manifestFilename = manifestFilename;
        this.clean = clean;
        this.downloadUrls = downloadUrls;
    }

    @Override
    public PackBuilder call() throws Exception {
        if (clean) {
            List<File> failures = new ArrayList<File>();

            try {
                LauncherUtils.interruptibleDelete(outputDir, failures);
            } catch (IOException e) {
                Thread.sleep(1000);
                LauncherUtils.interruptibleDelete(outputDir, failures);
            }

            if (failures.size() > 0) {
                throw new LauncherException(failures.size() + " failed to delete", "There were " + failures.size() + " failures during cleaning.");
            }
        }

        //noinspection ResultOfMethodCallIgnored
        outputDir.mkdirs();

        System.setProperty("com.skcraft.builder.ignoreURLOverrides", downloadUrls ? "false" : "true");
        List<String> args = new ArrayList<String>();
        args.add("--version");
        args.add(version);
        args.add("--manifest-dest");
        args.add(getManifestFile().getAbsolutePath());
        args.add("-i");
        args.add(pack.getProjectDir().getAbsolutePath());
        args.add("-o");
        args.add(outputDir.getAbsolutePath());
        if (repack) {
            args.add("--repack");
        }
        packResult = PackageBuilder.build(args.toArray(new String[args.size()]));

        return this;
    }

    public File getManifestFile() {
        return new File(outputDir, manifestFilename);
    }

    /**
     * @return a message listing the files to upload for this build
     */
    public String getUploadSummary() {
        if (pack.isPackwiz()) {
            return "The pack builds without problems. The files are in:\n" + outputDir.getAbsolutePath() +
                    "\n\nDon't upload them. This pack is published from GitHub: commit your changes, for example\n" +
                    "with GitHub Desktop, and open a pull request. Players get them once it is merged.";
        }

        StringBuilder message = new StringBuilder("Successfully generated the package files.\n\nUpload these files:\n");
        if (packResult != null && packResult.getPackFile() != null) {
            message.append("  \u2022 ").append(relative(packResult.getPackFile())).append(" (")
                    .append(packResult.getNewObjectCount()).append(" new files, ")
                    .append(humanSize(packResult.getNewBytes())).append(")\n");
        } else if (packResult != null) {
            message.append("  \u2022 (no new pack file: nothing changed in the files)\n");
        }
        message.append("  \u2022 ").append(relative(getManifestFile())).append("\n");
        message.append("  \u2022 packages.json, if it changed\n");
        if (packResult == null) {
            message.append("  \u2022 the objects/ and libraries/ folders\n");
        } else {
            message.append("\nUpload the pack file before the manifest. This version uses ")
                    .append(packResult.getPacksUsed().size())
                    .append(" pack file(s); keep those published.");
            if (!packResult.getUnusedPacks().isEmpty()) {
                message.append("\n\nNo manifest uses these pack files anymore. Once the new manifest is\n" +
                        "uploaded, delete them from Bunny and from the packs folder:\n");
                for (String name : packResult.getUnusedPacks()) {
                    message.append("  \u2022 packs/").append(name).append("\n");
                }
            }
            if (packResult.isRepackSuggested()) {
                message.append("\nMost of the pack data in use is old, replaced files. Consider building\n" +
                        "with \"Repack all files\" ticked to shrink it.");
            }
        }
        return message.toString();
    }

    private String relative(File file) {
        String base = outputDir.getAbsolutePath();
        String path = file.getAbsolutePath();
        if (path.startsWith(base)) {
            path = path.substring(base.length());
            while (path.startsWith(File.separator)) path = path.substring(1);
        }
        return path.replace(File.separatorChar, '/');
    }

    private static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        return String.format("%.1f MB", bytes / (1024.0 * 1024));
    }

    @Override
    public double getProgress() {
        return -1;
    }

    @Override
    public String getStatus() {
        return "Building modpack...";
    }
}
