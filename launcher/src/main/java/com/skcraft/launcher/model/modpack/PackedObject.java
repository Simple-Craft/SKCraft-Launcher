/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.model.modpack;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * The location of a single object stored inside a pack file.
 *
 * <p>Pack files are plain concatenations of objects. Each object is stored either
 * as-is ({@link #COMPRESSION_NONE}) or as a zlib stream ({@link #COMPRESSION_DEFLATE}),
 * at {@link #offset} and taking {@link #length} bytes in the pack. {@link #size} is the
 * size of the object once decompressed, and its SHA-1 is the key the object is
 * indexed by.</p>
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class PackedObject {

    public static final String COMPRESSION_NONE = "none";
    public static final String COMPRESSION_DEFLATE = "deflate";

    /** The pack file name, relative to the manifest's packs location. */
    private String pack;
    /** The offset of the stored bytes in the pack. */
    private long offset;
    /** The number of stored bytes in the pack. */
    private long length;
    /** The size of the object once decompressed. */
    private long size;
    /** How the object is stored: {@code none} or {@code deflate}. */
    private String compression = COMPRESSION_NONE;

    @JsonIgnore
    public boolean isDeflated() {
        return COMPRESSION_DEFLATE.equals(compression);
    }

    public PackedObject copy() {
        return new PackedObject(pack, offset, length, size, compression);
    }
}
