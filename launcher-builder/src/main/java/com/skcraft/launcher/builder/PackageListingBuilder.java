/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder;

import com.beust.jcommander.JCommander;
import com.beust.jcommander.Parameter;
import com.beust.jcommander.ParameterException;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.base.Charsets;
import com.google.common.base.Strings;
import com.google.common.io.Files;
import com.skcraft.launcher.model.modpack.ManifestInfo;
import com.skcraft.launcher.model.modpack.PackageList;
import com.skcraft.launcher.persistence.Persistence;
import com.skcraft.launcher.util.SimpleLogFormatter;
import lombok.Data;
import lombok.NonNull;
import lombok.extern.java.Log;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Writes the package listing ({@code packages.json}) that the launcher reads to
 * find modpacks, without the creator tools.
 *
 * <p>Which modpacks are listed comes from a small file that can be kept in Git:</p>
 *
 * <pre>{ "packages": [ { "location": "mypack.json", "priority": 1 } ] }</pre>
 *
 * <p>The name, title and version of each modpack are read from its manifest, which
 * must be in the given folder.</p>
 */
@Log
public class PackageListingBuilder {

    public static final String DEFAULT_FILENAME = "packages.json";

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Listing {
        private List<Entry> packages = new ArrayList<Entry>();
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Entry {
        /** The manifest's file name, which is also its URL relative to the listing. */
        private String location;
        /** Modpacks with a higher priority are listed first. */
        private int priority;
        /** Shown in place of the manifest's title, if set. */
        private String title;
    }

    public static class Options {
        @Parameter(names = "--listing", required = true,
                description = "The file that says which modpacks to list")
        private File listingFile;
        @Parameter(names = "--dir", required = true, description = "The folder that holds the manifests")
        private File dir;
        @Parameter(names = "--output", description = "The file to write (default: packages.json in --dir)")
        private File outputFile;
    }

    /**
     * Create the package listing.
     *
     * @param listingFile the file that says which modpacks to list
     * @param dir the folder that holds their manifests
     * @return the listing
     * @throws IOException if a file can't be read or a listed manifest is missing
     */
    public static PackageList build(@NonNull File listingFile, @NonNull File dir) throws IOException {
        ObjectMapper mapper = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        Listing listing = mapper.readValue(listingFile, Listing.class);

        List<ManifestInfo> packages = new ArrayList<ManifestInfo>();
        if (listing.getPackages() != null) {
            for (Entry entry : listing.getPackages()) {
                if (Strings.isNullOrEmpty(entry.getLocation())) {
                    throw new IOException(listingFile + " has an entry without a location");
                }

                File manifestFile = new File(dir, entry.getLocation());
                if (!manifestFile.isFile()) {
                    throw new IOException("The manifest " + entry.getLocation() + " listed in " + listingFile +
                            " is not in " + dir.getAbsolutePath());
                }

                // A manifest has the name, title and version that a listing entry needs
                ManifestInfo info = mapper.readValue(manifestFile, ManifestInfo.class);
                if (Strings.isNullOrEmpty(info.getName()) || Strings.isNullOrEmpty(info.getVersion())) {
                    throw new IOException(manifestFile + " is not a modpack manifest");
                }
                if (!Strings.isNullOrEmpty(entry.getTitle())) {
                    info.setTitle(entry.getTitle());
                }
                info.setLocation(entry.getLocation());
                info.setPriority(entry.getPriority());
                packages.add(info);
            }
        }

        Collections.sort(packages);

        PackageList list = new PackageList();
        list.setMinimumVersion(PackageList.MIN_VERSION);
        list.setPackages(packages);
        return list;
    }

    public static void write(@NonNull PackageList list, @NonNull File file) throws IOException {
        file.getAbsoluteFile().getParentFile().mkdirs();
        Files.write(Persistence.writeValueAsString(list, Persistence.L2F_LIST_PRETTY_PRINTER), file, Charsets.UTF_8);
    }

    public static void main(String[] args) {
        SimpleLogFormatter.configureGlobalLogger();

        Options options = new Options();
        JCommander commander = new JCommander(options);
        commander.setProgramName("PackageListingBuilder");
        try {
            commander.parse(args);
        } catch (ParameterException e) {
            commander.usage();
            System.err.println("error: " + e.getMessage());
            System.exit(1);
            return;
        }

        File output = options.outputFile != null ? options.outputFile : new File(options.dir, DEFAULT_FILENAME);

        try {
            PackageList list = build(options.listingFile, options.dir);
            write(list, output);
            log.info("Wrote " + list.getPackages().size() + " modpack(s) to " + output.getAbsolutePath());
        } catch (IOException e) {
            System.err.println("error: " + e.getMessage());
            System.exit(1);
        }
    }

}
