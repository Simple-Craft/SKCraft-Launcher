/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.install.packed;

import lombok.Getter;

import java.util.*;

/**
 * Groups the slices to download into as few HTTP range requests as is reasonable.
 *
 * <p>Slices are grouped by pack and sorted by offset. Neighbouring slices are merged
 * into one request when the gap between them is at most {@link #getMaxGap()} bytes
 * (the gap is downloaded and thrown away) and the merged request stays at most
 * {@link #getMaxRequestSize()} bytes. A single slice larger than that gets a request
 * of its own.</p>
 *
 * <p>Slices with the same hash are only downloaded once (the first one wins), and
 * empty slices are left out, as there is nothing to download for them.</p>
 */
public class RangePlanner {

    public static final long DEFAULT_MAX_GAP = 256 * 1024;
    public static final long DEFAULT_MAX_REQUEST_SIZE = 64 * 1024 * 1024;

    @Getter private final long maxGap;
    @Getter private final long maxRequestSize;

    public RangePlanner() {
        this(DEFAULT_MAX_GAP, DEFAULT_MAX_REQUEST_SIZE);
    }

    public RangePlanner(long maxGap, long maxRequestSize) {
        if (maxGap < 0) throw new IllegalArgumentException("maxGap must be >= 0");
        if (maxRequestSize <= 0) throw new IllegalArgumentException("maxRequestSize must be > 0");
        this.maxGap = maxGap;
        this.maxRequestSize = maxRequestSize;
    }

    /**
     * Plan the requests for the given slices.
     *
     * @param slices the slices to download
     * @return the requests, ordered by pack URL and then by offset
     */
    public List<RangeRequest> plan(Collection<PackedSlice> slices) {
        // Group by pack (sorted by URL so the output order is stable), dropping duplicate hashes
        Map<String, List<PackedSlice>> byPack = new TreeMap<String, List<PackedSlice>>();
        Set<String> seenHashes = new HashSet<String>();

        for (PackedSlice slice : slices) {
            if (slice.getLength() <= 0) continue;
            if (!seenHashes.add(slice.getHash().toLowerCase())) continue;

            String key = slice.getPackUrl().toString();
            List<PackedSlice> list = byPack.get(key);
            if (list == null) {
                list = new ArrayList<PackedSlice>();
                byPack.put(key, list);
            }
            list.add(slice);
        }

        List<RangeRequest> requests = new ArrayList<RangeRequest>();

        for (List<PackedSlice> packSlices : byPack.values()) {
            Collections.sort(packSlices, new Comparator<PackedSlice>() {
                @Override
                public int compare(PackedSlice o1, PackedSlice o2) {
                    int c = Long.compare(o1.getOffset(), o2.getOffset());
                    return c != 0 ? c : Long.compare(o1.getLength(), o2.getLength());
                }
            });

            List<PackedSlice> current = new ArrayList<PackedSlice>();
            long start = 0;
            long end = 0;

            for (PackedSlice slice : packSlices) {
                if (!current.isEmpty()) {
                    long gap = slice.getOffset() - end;
                    long mergedEnd = Math.max(end, slice.getEnd());

                    if (gap <= maxGap && mergedEnd - start <= maxRequestSize) {
                        current.add(slice);
                        end = mergedEnd;
                        continue;
                    }

                    requests.add(new RangeRequest(current.get(0).getPackUrl(), start, end, current));
                    current = new ArrayList<PackedSlice>();
                }

                current.add(slice);
                start = slice.getOffset();
                end = slice.getEnd();
            }

            if (!current.isEmpty()) {
                requests.add(new RangeRequest(current.get(0).getPackUrl(), start, end, current));
            }
        }

        return requests;
    }

}
