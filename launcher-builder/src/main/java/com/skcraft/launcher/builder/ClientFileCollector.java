/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder;

import com.google.common.hash.HashFunction;
import com.google.common.hash.Hashing;
import com.google.common.io.Files;
import com.skcraft.launcher.model.modpack.FileInstall;
import com.skcraft.launcher.model.modpack.Manifest;
import lombok.NonNull;
import lombok.Setter;
import lombok.extern.java.Log;
import org.apache.commons.io.FilenameUtils;

import java.io.File;
import java.io.IOException;
import java.util.Map;

/**
 * Walks a path and adds hashed path versions to the given
 * {@link com.skcraft.launcher.model.modpack.Manifest}.
 */
@Log
public class ClientFileCollector extends DirectoryWalker {

    private final Manifest manifest;
    private final PropertiesApplicator applicator;
    private final File destDir;
    private HashFunction hf = Hashing.sha1();
    /**
     * If set, files are not copied to the destination directory. Where each one is gets
     * put in this map instead, by hash.
     */
    @Setter private Map<String, File> sources;
    private PublishedFiles published = new PublishedFiles();
    private File srcDir;

    /**
     * Create a new collector.
     *
     * @param manifest the manifest
     * @param applicator applies properties to manifest entries
     * @param destDir the destination directory to copy the hashed objects
     */
    public ClientFileCollector(@NonNull Manifest manifest, @NonNull PropertiesApplicator applicator,
                               @NonNull File destDir) {
        this.manifest = manifest;
        this.applicator = applicator;
        this.destDir = destDir;
    }

    /**
     * Take the hash and size of some files from what is published, as only a
     * placeholder of them is there.
     *
     * @param published the placeholders
     * @param srcDir the directory that their paths are relative to
     */
    public void setPublished(@NonNull PublishedFiles published, @NonNull File srcDir) {
        this.published = published;
        this.srcDir = srcDir;
    }

    @Override
    protected DirectoryBehavior getBehavior(@NonNull String name) {
        return getDirectoryBehavior(name);
    }

    @Override
    protected void onFile(File file, String relPath) throws IOException {
        if (file.getName().endsWith(FileInfoScanner.FILE_SUFFIX)
                || file.getName().endsWith(FileUrlScanner.URL_FILE_SUFFIX)) {
            return;
        }

        PublishedFiles.Entry known = srcDir != null ? published.get(srcDir, file) : null;
        if (known != null && sources == null) {
            throw new IOException(relPath + " is only a placeholder for a published file, so it can't be " +
                    "written as a loose object. Make the project again with all its files.");
        }

        FileInstall entry = new FileInstall();
        String hash = known != null ? known.getHash() : Files.hash(file, hf).toString();
        String to = FilenameUtils.separatorsToUnix(FilenameUtils.normalize(relPath));
        
        // url.txt override file
        File urlFile = new File(file.getAbsoluteFile().getParentFile(),
                file.getName() + FileUrlScanner.URL_FILE_SUFFIX);
        String location;
        boolean copy = true;
        if (urlFile.exists() && FileUrlScanner.isEnabled()) {
            FileUrlRedirect redirect = FileUrlRedirect.fromFile(urlFile);

            location = redirect.getUrl().toString();
            copy = false;
        } else {
            location = hash.substring(0, 2) + "/" + hash.substring(2, 4) + "/" + hash;
        }
        
        File destPath = new File(destDir, location);
        entry.setHash(hash);
        entry.setLocation(location);
        entry.setTo(to);
        entry.setSize(known != null ? known.getObject().getSize() : file.length());
        applicator.apply(entry);
        ClientFileCollector.log.info(String.format("Adding %s from %s...", relPath, file.getAbsolutePath()));
        if (!copy || known != null) {
            // Downloaded from its own URL, or already in a published pack file
        } else if (sources != null) {
            sources.put(hash, file);
        } else {
            destPath.getParentFile().mkdirs();
            Files.copy(file, destPath);
        }
        manifest.getTasks().add(entry);
    }

    public static DirectoryBehavior getDirectoryBehavior(@NonNull String name) {
        if (name.startsWith(".")) {
            return DirectoryBehavior.SKIP;
        } else if (name.equals("_OPTIONAL")) {
            return DirectoryBehavior.IGNORE;
        } else if (name.equals("_SERVER")) {
            return DirectoryBehavior.SKIP;
        } else if (name.equals("_CLIENT")) {
            return DirectoryBehavior.IGNORE;
        } else {
            return DirectoryBehavior.CONTINUE;
        }
    }

}
