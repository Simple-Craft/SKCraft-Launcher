/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.install.packed;

import com.skcraft.launcher.model.modpack.PackedObject;
import lombok.Data;
import lombok.NonNull;

import java.io.File;
import java.net.URL;

/**
 * One object to extract from a pack file into its own file.
 */
@Data
public class PackedSlice {

    /** The URL of the pack file holding the object. */
    @NonNull private final URL packUrl;
    /** The SHA-1 of the decompressed object. */
    @NonNull private final String hash;
    /** Where the object is in the pack. */
    @NonNull private final PackedObject object;
    /** The file to write the decompressed object to. */
    @NonNull private final File destFile;
    /** A name to show while downloading. */
    private final String name;

    public long getOffset() {
        return object.getOffset();
    }

    public long getLength() {
        return object.getLength();
    }

    public long getEnd() {
        return object.getOffset() + object.getLength();
    }

}
