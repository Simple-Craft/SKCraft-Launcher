/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.install;

import com.google.common.io.Files;
import com.skcraft.launcher.Launcher;
import com.skcraft.launcher.install.packed.PackedObjectHandle;
import lombok.NonNull;
import lombok.extern.java.Log;

import java.io.File;
import java.io.IOException;
import java.util.logging.Level;

import static com.skcraft.launcher.util.SharedLocale.tr;

/**
 * Installs an object downloaded from a pack file to its target path and records it
 * in the install log.
 *
 * <p>The object's file may be shared with other tasks, so it is copied unless this
 * task holds the last reference to it, in which case it is moved.</p>
 */
@Log
public class PackedFileMover implements InstallTask {

    private final InstallLog installLog;
    private final PackedObjectHandle handle;
    private final File to;

    public PackedFileMover(InstallLog installLog, @NonNull PackedObjectHandle handle, @NonNull File to) {
        this.installLog = installLog;
        this.handle = handle;
        this.to = to;
    }

    @Override
    public void execute(Launcher launcher) throws IOException {
        File from = handle.getFile();
        log.log(Level.INFO, "Installing to {0} (from {1})...", new Object[]{to.getAbsoluteFile(), from.getName()});

        if (!from.exists()) {
            throw new IOException("Downloaded object " + handle.getHash() + " is missing at " + from);
        }

        to.getAbsoluteFile().getParentFile().mkdirs();
        to.delete();

        if (handle.release()) {
            if (!from.renameTo(to)) {
                Files.copy(from, to);
                from.delete();
            }
        } else {
            Files.copy(from, to);
        }

        if (installLog != null) {
            installLog.add(to, to);
        }
    }

    @Override
    public double getProgress() {
        return -1;
    }

    @Override
    public String getStatus() {
        return tr("installer.movingFile", handle.getFile(), to);
    }

}
