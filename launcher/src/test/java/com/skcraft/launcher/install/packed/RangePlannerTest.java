/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.install.packed;

import com.skcraft.launcher.model.modpack.PackedObject;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.net.URL;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class RangePlannerTest {

    private static final URL PACK_A = url("http://cdn.test/packs/a.pack");
    private static final URL PACK_B = url("http://cdn.test/packs/b.pack");

    private int counter;

    private PackedSlice slice(URL pack, long offset, long length) {
        return slice(pack, offset, length, String.format("%040x", ++counter));
    }

    private PackedSlice slice(URL pack, long offset, long length, String hash) {
        PackedObject object = new PackedObject("x.pack", offset, length, length, PackedObject.COMPRESSION_NONE);
        return new PackedSlice(pack, hash, object, new File("unused/" + hash), hash);
    }

    @Test
    void emptyInputGivesNoRequests() {
        assertTrue(new RangePlanner().plan(Collections.<PackedSlice>emptyList()).isEmpty());
    }

    @Test
    void adjacentSlicesAreMerged() {
        List<RangeRequest> plan = new RangePlanner(0, 1000).plan(Arrays.asList(
                slice(PACK_A, 0, 10), slice(PACK_A, 10, 20), slice(PACK_A, 30, 5)));

        assertEquals(1, plan.size());
        assertEquals(0, plan.get(0).getStart());
        assertEquals(35, plan.get(0).getEnd());
        assertEquals(3, plan.get(0).getSlices().size());
        assertEquals("bytes=0-34", plan.get(0).toRangeHeader());
    }

    @Test
    void gapUpToTheLimitIsMergedAndBeyondItIsSplit() {
        RangePlanner planner = new RangePlanner(100, 1_000_000);

        List<RangeRequest> merged = planner.plan(Arrays.asList(slice(PACK_A, 0, 10), slice(PACK_A, 110, 10)));
        assertEquals(1, merged.size());
        assertEquals(120, merged.get(0).getLength());

        List<RangeRequest> split = planner.plan(Arrays.asList(slice(PACK_A, 0, 10), slice(PACK_A, 111, 10)));
        assertEquals(2, split.size());
        assertEquals(0, split.get(0).getStart());
        assertEquals(10, split.get(0).getEnd());
        assertEquals(111, split.get(1).getStart());
        assertEquals(121, split.get(1).getEnd());
    }

    @Test
    void maximumRequestSizeIsRespected() {
        List<PackedSlice> slices = new ArrayList<PackedSlice>();
        for (int i = 0; i < 10; i++) {
            slices.add(slice(PACK_A, i * 100, 100));
        }

        List<RangeRequest> plan = new RangePlanner(0, 250).plan(slices);

        assertEquals(5, plan.size());
        int total = 0;
        for (RangeRequest request : plan) {
            assertTrue(request.getLength() <= 250, "request too big: " + request.getLength());
            total += request.getSlices().size();
        }
        assertEquals(10, total);
    }

    @Test
    void singleHugeSliceGetsItsOwnRequest() {
        List<RangeRequest> plan = new RangePlanner(1000, 100).plan(Arrays.asList(
                slice(PACK_A, 0, 10), slice(PACK_A, 10, 5000), slice(PACK_A, 5010, 10)));

        assertEquals(3, plan.size());
        assertEquals(5000, plan.get(1).getLength());
        assertEquals(1, plan.get(1).getSlices().size());
    }

    @Test
    void differentPacksGetSeparateRequests() {
        List<RangeRequest> plan = new RangePlanner(1000, 1000).plan(Arrays.asList(
                slice(PACK_B, 0, 10), slice(PACK_A, 0, 10), slice(PACK_B, 10, 10)));

        assertEquals(2, plan.size());
        assertEquals(PACK_A, plan.get(0).getPackUrl());
        assertEquals(1, plan.get(0).getSlices().size());
        assertEquals(PACK_B, plan.get(1).getPackUrl());
        assertEquals(2, plan.get(1).getSlices().size());
    }

    @Test
    void sameHashIsFetchedOnce() {
        String hash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        List<RangeRequest> plan = new RangePlanner().plan(Arrays.asList(
                slice(PACK_A, 0, 10, hash), slice(PACK_A, 0, 10, hash.toUpperCase())));

        assertEquals(1, plan.size());
        assertEquals(1, plan.get(0).getSlices().size());
    }

    @Test
    void emptySlicesAreLeftOut() {
        List<RangeRequest> plan = new RangePlanner().plan(Arrays.asList(slice(PACK_A, 0, 0), slice(PACK_A, 0, 5)));

        assertEquals(1, plan.size());
        assertEquals(1, plan.get(0).getSlices().size());
        assertEquals(5, plan.get(0).getLength());
    }

    @Test
    void slicesAreSortedByOffsetWhateverTheInputOrder() {
        List<PackedSlice> slices = new ArrayList<PackedSlice>();
        for (int i = 0; i < 50; i++) {
            slices.add(slice(PACK_A, i * 10, 10));
        }
        Collections.shuffle(slices, new Random(42));

        List<RangeRequest> plan = new RangePlanner(0, 1_000_000).plan(slices);

        assertEquals(1, plan.size());
        long previous = -1;
        for (PackedSlice slice : plan.get(0).getSlices()) {
            assertTrue(slice.getOffset() > previous);
            previous = slice.getOffset();
        }
    }

    @Test
    void outputIsTheSameForTheSameInput() {
        List<PackedSlice> slices = new ArrayList<PackedSlice>();
        for (int i = 0; i < 30; i++) {
            slices.add(slice(i % 2 == 0 ? PACK_A : PACK_B, i * 1000, 100 + i));
        }
        List<PackedSlice> shuffled = new ArrayList<PackedSlice>(slices);
        Collections.shuffle(shuffled, new Random(7));

        RangePlanner planner = new RangePlanner(500, 10_000);
        assertEquals(planner.plan(slices), planner.plan(shuffled));
    }

    @Test
    void rejectsBadSettings() {
        assertThrows(IllegalArgumentException.class, () -> new RangePlanner(-1, 10));
        assertThrows(IllegalArgumentException.class, () -> new RangePlanner(0, 0));
    }

    private static URL url(String url) {
        try {
            return new URL(url);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
