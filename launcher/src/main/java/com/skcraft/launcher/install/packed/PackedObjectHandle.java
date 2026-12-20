/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.install.packed;

import lombok.Getter;
import lombok.NonNull;

import java.io.File;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A downloaded object shared by every install task that needs it.
 *
 * <p>The same object (same hash) can be installed at several paths but is only
 * downloaded once. Each user takes a reference; the last one to {@link #release()}
 * can move the file instead of copying it.</p>
 */
public class PackedObjectHandle {

    @Getter private final File file;
    @Getter private final String hash;
    private final AtomicInteger references = new AtomicInteger();

    public PackedObjectHandle(@NonNull File file, @NonNull String hash) {
        this.file = file;
        this.hash = hash;
    }

    /**
     * Take a reference to the file.
     *
     * @return this object
     */
    public PackedObjectHandle retain() {
        references.incrementAndGet();
        return this;
    }

    /**
     * Give up a reference to the file.
     *
     * @return true if this was the last reference, so the file can be moved away
     */
    public boolean release() {
        return references.decrementAndGet() <= 0;
    }

    public int getReferenceCount() {
        return references.get();
    }

}
