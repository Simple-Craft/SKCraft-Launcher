/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder;

import com.skcraft.launcher.model.modpack.Manifest;
import lombok.NonNull;

import java.io.File;

/**
 * Collects the files a dedicated server needs: everything except what is in
 * {@code _CLIENT} folders, plus what is in {@code _SERVER} folders. It is the
 * manifest counterpart of {@link ServerCopyExport}.
 */
public class ServerFileCollector extends ClientFileCollector {

    public ServerFileCollector(@NonNull Manifest manifest, @NonNull PropertiesApplicator applicator,
                               @NonNull File destDir) {
        super(manifest, applicator, destDir);
    }

    @Override
    protected DirectoryBehavior getBehavior(@NonNull String name) {
        return getServerDirectoryBehavior(name);
    }

    public static DirectoryBehavior getServerDirectoryBehavior(@NonNull String name) {
        if (name.startsWith(".")) {
            return DirectoryBehavior.SKIP;
        } else if (name.equals("_CLIENT")) {
            return DirectoryBehavior.SKIP;
        } else if (name.equals("_SERVER") || name.equals("_OPTIONAL")) {
            return DirectoryBehavior.IGNORE;
        } else {
            return DirectoryBehavior.CONTINUE;
        }
    }

}
