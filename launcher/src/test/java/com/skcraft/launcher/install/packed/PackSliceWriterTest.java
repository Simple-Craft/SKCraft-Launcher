/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.install.packed;

import com.skcraft.launcher.model.modpack.PackedObject;
import com.skcraft.launcher.testutil.TestFiles;
import com.skcraft.launcher.testutil.TestPackWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class PackSliceWriterTest {

    @TempDir File temp;

    private final Random random = new Random(1234);

    private PackedSlice slice(String hash, PackedObject object) throws Exception {
        return new PackedSlice(new URL("http://cdn.test/p.pack"), hash, object, new File(temp, "out/" + hash), hash);
    }

    @Test
    void splitsAStreamIntoVerifiedFiles() throws Exception {
        TestPackWriter pack = new TestPackWriter("p.pack");
        List<byte[]> contents = new ArrayList<byte[]>();
        List<PackedSlice> slices = new ArrayList<PackedSlice>();

        for (int i = 0; i < 20; i++) {
            byte[] data = i % 3 == 0 ? TestFiles.text(random, 500 + i * 37) : TestFiles.randomBytes(random, 300 + i * 11);
            PackedObject object = pack.add(data, i % 3 == 0);
            contents.add(data);
            slices.add(slice(TestFiles.sha1(data), object));
        }

        PackSliceWriter.write(new ByteArrayInputStream(pack.toByteArray()), 0, slices);

        for (int i = 0; i < contents.size(); i++) {
            assertArrayEquals(contents.get(i), TestFiles.read(slices.get(i).getDestFile()));
        }
    }

    @Test
    void inflatesDeflatedSlices() throws Exception {
        TestPackWriter pack = new TestPackWriter("p.pack");
        byte[] data = TestFiles.text(random, 20_000);
        PackedObject object = pack.add(data, true);
        assertTrue(object.getLength() < data.length / 2, "test data should compress");

        PackedSlice slice = slice(TestFiles.sha1(data), object);
        PackSliceWriter.write(new ByteArrayInputStream(pack.toByteArray()), 0, Collections.singletonList(slice));

        assertArrayEquals(data, TestFiles.read(slice.getDestFile()));
    }

    @Test
    void skipsGapsAndUnwantedObjects() throws Exception {
        TestPackWriter pack = new TestPackWriter("p.pack");
        pack.filler(100);
        byte[] a = TestFiles.randomBytes(random, 50);
        PackedObject objectA = pack.add(a, false);
        pack.add(TestFiles.randomBytes(random, 70), false); // not wanted
        pack.filler(13);
        byte[] b = TestFiles.text(random, 400);
        PackedObject objectB = pack.add(b, true);

        PackedSlice sliceA = slice(TestFiles.sha1(a), objectA);
        PackedSlice sliceB = slice(TestFiles.sha1(b), objectB);
        PackSliceWriter.write(new ByteArrayInputStream(pack.toByteArray()), 0, Arrays.asList(sliceA, sliceB));

        assertArrayEquals(a, TestFiles.read(sliceA.getDestFile()));
        assertArrayEquals(b, TestFiles.read(sliceB.getDestFile()));
    }

    @Test
    void streamCanStartPartWayIntoThePack() throws Exception {
        TestPackWriter pack = new TestPackWriter("p.pack");
        pack.filler(1000);
        byte[] data = TestFiles.randomBytes(random, 64);
        PackedObject object = pack.add(data, false);

        byte[] all = pack.toByteArray();
        byte[] tail = Arrays.copyOfRange(all, 900, all.length);

        PackedSlice slice = slice(TestFiles.sha1(data), object);
        PackSliceWriter.write(new ByteArrayInputStream(tail), 900, Collections.singletonList(slice));

        assertArrayEquals(data, TestFiles.read(slice.getDestFile()));
    }

    @Test
    void hashMismatchFailsAndLeavesNoFile() throws Exception {
        TestPackWriter pack = new TestPackWriter("p.pack");
        byte[] data = TestFiles.randomBytes(random, 100);
        PackedObject object = pack.add(data, false);

        PackedSlice slice = slice("0000000000000000000000000000000000000000", object);
        IOException e = assertThrows(IOException.class, () ->
                PackSliceWriter.write(new ByteArrayInputStream(pack.toByteArray()), 0, Collections.singletonList(slice)));

        assertTrue(e.getMessage().contains("wrong hash"), e.getMessage());
        assertFalse(slice.getDestFile().exists());
        assertNoPartFiles();
    }

    @Test
    void sizeMismatchFails() throws Exception {
        TestPackWriter pack = new TestPackWriter("p.pack");
        byte[] data = TestFiles.text(random, 1000);
        PackedObject object = pack.add(data, true);
        object.setSize(999);

        PackedSlice slice = slice(TestFiles.sha1(data), object);
        assertThrows(IOException.class, () ->
                PackSliceWriter.write(new ByteArrayInputStream(pack.toByteArray()), 0, Collections.singletonList(slice)));
        assertFalse(slice.getDestFile().exists());
    }

    @Test
    void shortStreamFails() throws Exception {
        TestPackWriter pack = new TestPackWriter("p.pack");
        byte[] a = TestFiles.randomBytes(random, 100);
        byte[] b = TestFiles.randomBytes(random, 100);
        PackedSlice sliceA = slice(TestFiles.sha1(a), pack.add(a, false));
        PackedSlice sliceB = slice(TestFiles.sha1(b), pack.add(b, false));

        byte[] cut = Arrays.copyOf(pack.toByteArray(), 150);
        assertThrows(EOFException.class, () ->
                PackSliceWriter.write(new ByteArrayInputStream(cut), 0, Arrays.asList(sliceA, sliceB)));

        // The complete first object is kept, the second is not written
        assertArrayEquals(a, TestFiles.read(sliceA.getDestFile()));
        assertFalse(sliceB.getDestFile().exists());
        assertNoPartFiles();
    }

    @Test
    void shortStreamInsideDeflatedObjectFails() throws Exception {
        TestPackWriter pack = new TestPackWriter("p.pack");
        byte[] data = TestFiles.text(random, 50_000);
        PackedSlice slice = slice(TestFiles.sha1(data), pack.add(data, true));

        byte[] cut = Arrays.copyOf(pack.toByteArray(), (int) slice.getLength() / 2);
        assertThrows(IOException.class, () ->
                PackSliceWriter.write(new ByteArrayInputStream(cut), 0, Collections.singletonList(slice)));
        assertFalse(slice.getDestFile().exists());
    }

    @Test
    void existingFilesAreSkippedNotRewritten() throws Exception {
        TestPackWriter pack = new TestPackWriter("p.pack");
        byte[] a = TestFiles.randomBytes(random, 100);
        byte[] b = TestFiles.randomBytes(random, 100);
        PackedSlice sliceA = slice(TestFiles.sha1(a), pack.add(a, false));
        PackedSlice sliceB = slice(TestFiles.sha1(b), pack.add(b, false));

        TestFiles.write(sliceA.getDestFile(), "already here".getBytes("UTF-8"));
        PackSliceWriter.write(new ByteArrayInputStream(pack.toByteArray()), 0, Arrays.asList(sliceA, sliceB));

        assertEquals("already here", new String(TestFiles.read(sliceA.getDestFile()), "UTF-8"));
        assertArrayEquals(b, TestFiles.read(sliceB.getDestFile()));
    }

    @Test
    void overlappingSlicesAreRejected() throws Exception {
        byte[] data = TestFiles.randomBytes(random, 100);
        PackedSlice a = slice(TestFiles.sha1(data), new PackedObject("p.pack", 0, 60, 60, "none"));
        PackedSlice b = slice("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", new PackedObject("p.pack", 50, 50, 50, "none"));

        assertThrows(IOException.class, () ->
                PackSliceWriter.write(new ByteArrayInputStream(data), 0, Arrays.asList(a, b)));
    }

    @Test
    void writesEmptyObjects() throws Exception {
        PackedSlice slice = slice(PackSliceWriter.EMPTY_SHA1, new PackedObject("p.pack", 0, 0, 0, "none"));
        PackSliceWriter.writeEmpty(slice);
        assertTrue(slice.getDestFile().isFile());
        assertEquals(0, slice.getDestFile().length());

        PackedSlice notEmpty = slice("cccccccccccccccccccccccccccccccccccccccc", new PackedObject("p.pack", 0, 0, 0, "none"));
        assertThrows(IOException.class, () -> PackSliceWriter.writeEmpty(notEmpty));
    }

    private void assertNoPartFiles() {
        File out = new File(temp, "out");
        String[] names = out.list();
        if (names != null) {
            for (String name : names) {
                assertFalse(name.endsWith(".part"), "left a temporary file behind: " + name);
            }
        }
    }
}
