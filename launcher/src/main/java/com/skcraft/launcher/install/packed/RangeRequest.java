/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.install.packed;

import lombok.Data;
import lombok.NonNull;

import java.net.URL;
import java.util.List;

/**
 * One HTTP range request against a pack file, covering one or more slices.
 */
@Data
public class RangeRequest {

    @NonNull private final URL packUrl;
    /** The first byte to request. */
    private final long start;
    /** One past the last byte to request. */
    private final long end;
    /** The slices in this range, sorted by offset and not overlapping. */
    @NonNull private final List<PackedSlice> slices;

    public long getLength() {
        return end - start;
    }

    /**
     * @return the value for the HTTP {@code Range} header
     */
    public String toRangeHeader() {
        return "bytes=" + start + "-" + (end - 1);
    }

}
