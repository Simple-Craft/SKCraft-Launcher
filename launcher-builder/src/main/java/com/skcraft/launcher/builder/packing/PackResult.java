/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packing;

import lombok.Data;

import java.io.File;
import java.util.Set;
import java.util.TreeSet;

/**
 * What {@link ObjectPacker#pack} did.
 */
@Data
public class PackResult {

    /** The new pack file, or null if every object was already packed. */
    private File packFile;
    /** How many objects the manifest uses. */
    private int objectCount;
    /** How many objects went into the new pack. */
    private int newObjectCount;
    /** The size of the new pack. */
    private long newBytes;
    /** The pack files the manifest refers to. */
    private Set<String> packsUsed = new TreeSet<String>();
    /** How many objects were removed from the pack index because no manifest uses them anymore. */
    private int removedObjectCount;
    /** Pack files in the packs directory that no manifest uses anymore. */
    private Set<String> unusedPacks = new TreeSet<String>();
    /** The size of the pack files that are still used. */
    private long usedPackBytes;
    /** The bytes in used pack files that belong to objects no manifest uses. */
    private long deadBytes;

    /**
     * @return true if over half of the pack data still published is no longer needed
     */
    public boolean isRepackSuggested() {
        return usedPackBytes > 0 && deadBytes * 2 > usedPackBytes;
    }

}
