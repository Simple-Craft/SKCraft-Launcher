/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.skcraft.launcher.model.loader.LoaderManifest;
import com.skcraft.launcher.model.minecraft.Side;
import com.skcraft.launcher.model.modpack.*;
import com.skcraft.launcher.testutil.TestFiles;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.*;
import java.util.zip.InflaterInputStream;

import static org.junit.jupiter.api.Assertions.*;

class ObjectPackerTest {

    @TempDir File temp;

    private final ObjectMapper mapper = new ObjectMapper();
    private File objectsDir;
    private File packsDir;
    private Random random;
    /** Other manifests in the same output folder, passed to every build. */
    private final List<Manifest> otherManifests = new ArrayList<Manifest>();

    @BeforeEach
    void setUp() {
        objectsDir = new File(temp, "staging");
        packsDir = new File(temp, "upload/packs");
        random = new Random(2024);
    }

    /** A manifest whose files' contents are kept for checking. */
    private class Build {
        final Manifest manifest = new Manifest();
        final Map<String, byte[]> contents = new LinkedHashMap<String, byte[]>();

        Build() {
            manifest.setName("Test Pack");
        }

        Build file(String to, byte[] data) throws IOException {
            String hash = TestFiles.sha1(data);
            String location = hash.substring(0, 2) + "/" + hash.substring(2, 4) + "/" + hash;
            TestFiles.write(new File(objectsDir, location), data);

            FileInstall entry = new FileInstall();
            entry.setHash(hash);
            entry.setLocation(location);
            entry.setTo(to);
            entry.setSize(data.length);
            manifest.getTasks().add(entry);
            contents.put(hash, data);
            return this;
        }

        PackResult pack(String version) throws IOException {
            return pack(version, false);
        }

        PackResult pack(String version, boolean repack) throws IOException {
            ObjectPacker packer = new ObjectPacker(packsDir, mapper);
            packer.setRepack(repack);
            packer.setOtherManifests(otherManifests);
            packer.loadIndex();
            manifest.setVersion(version);
            return packer.pack(manifest, objectsDir, "Test Pack-" + version);
        }
    }

    private byte[] readObject(PackedObject object) throws IOException {
        byte[] pack = TestFiles.read(new File(packsDir, object.getPack()));
        byte[] stored = Arrays.copyOfRange(pack, (int) object.getOffset(), (int) (object.getOffset() + object.getLength()));
        if (!object.isDeflated()) {
            return stored;
        }
        InputStream in = new InflaterInputStream(new ByteArrayInputStream(stored));
        return com.google.common.io.ByteStreams.toByteArray(in);
    }

    private void assertEveryObjectReadsBack(Build build) throws IOException {
        assertEquals(build.contents.keySet(), build.manifest.getObjectIndex().keySet());
        for (Map.Entry<String, byte[]> entry : build.contents.entrySet()) {
            PackedObject object = build.manifest.getObjectIndex().get(entry.getKey());
            assertArrayEquals(entry.getValue(), readObject(object), "object " + entry.getKey());
            assertEquals(entry.getValue().length, object.getSize());
        }
    }

    private Build version1() throws IOException {
        Random r = new Random(1);
        Build build = new Build();
        for (int i = 0; i < 30; i++) {
            build.file("mods/mod" + i + ".jar", TestFiles.randomBytes(r, 1000 + r.nextInt(30000)));
        }
        for (int i = 0; i < 20; i++) {
            build.file("config/mod" + i + ".cfg", TestFiles.text(r, 200 + r.nextInt(4000)));
        }
        build.file("config/empty.cfg", new byte[0]);
        return build;
    }

    private String[] packFiles() {
        String[] names = packsDir.list((dir, name) -> name.endsWith(ObjectPacker.PACK_EXTENSION));
        Arrays.sort(names);
        return names;
    }

    @Test
    void firstBuildWritesOnePackHoldingEveryObject() throws Exception {
        Build build = version1();
        PackResult result = build.pack("1");

        assertNotNull(result.getPackFile());
        assertTrue(result.getPackFile().isFile());
        assertEquals(build.contents.size(), result.getNewObjectCount());
        assertEquals(build.contents.size(), result.getObjectCount());
        assertEquals(1, packFiles().length);
        assertEquals(Collections.singleton(result.getPackFile().getName()), result.getPacksUsed());
        assertTrue(result.getPackFile().getName().startsWith("Test_Pack-1-"), result.getPackFile().getName());
        assertEquals(result.getNewBytes(), result.getPackFile().length());
        assertEveryObjectReadsBack(build);
        assertTrue(new File(packsDir, ObjectPacker.INDEX_FILENAME).isFile());
    }

    @Test
    void unchangedRebuildWritesNoPack() throws Exception {
        version1().pack("1");
        Build again = version1();
        PackResult result = again.pack("2");

        assertNull(result.getPackFile());
        assertEquals(0, result.getNewObjectCount());
        assertEquals(1, packFiles().length);
        assertEveryObjectReadsBack(again);
    }

    @Test
    void changedFilesGoIntoANewSmallPack() throws Exception {
        PackResult first = version1().pack("1");

        Build second = version1();
        // Change three files
        second.manifest.getTasks().clear();
        second.contents.clear();
        Random r = new Random(1);
        for (int i = 0; i < 30; i++) {
            byte[] data = TestFiles.randomBytes(r, 1000 + r.nextInt(30000));
            second.file("mods/mod" + i + ".jar", i == 5 ? TestFiles.randomBytes(random, 5000) : data);
        }
        for (int i = 0; i < 20; i++) {
            byte[] data = TestFiles.text(r, 200 + r.nextInt(4000));
            second.file("config/mod" + i + ".cfg", i == 3 ? TestFiles.text(random, 999) : data);
        }
        second.file("config/new.cfg", TestFiles.text(random, 333));

        PackResult result = second.pack("2");

        assertEquals(3, result.getNewObjectCount());
        assertEquals(2, packFiles().length);
        assertEquals(new TreeSet<String>(Arrays.asList(first.getPackFile().getName(), result.getPackFile().getName())),
                result.getPacksUsed());
        assertEveryObjectReadsBack(second);

        // The replaced versions of the changed files, and the dropped empty.cfg, leave the index
        assertEquals(3, result.getRemovedObjectCount());
        assertEquals(second.contents.keySet(), readIndex().keySet());
    }

    @Test
    void duplicateContentIsStoredOnce() throws Exception {
        byte[] data = TestFiles.randomBytes(random, 4000);
        Build build = new Build().file("a/one.bin", data).file("b/two.bin", data).file("c/three.bin", data);

        PackResult result = build.pack("1");

        assertEquals(1, result.getNewObjectCount());
        assertEquals(4000, result.getPackFile().length());
        assertEveryObjectReadsBack(build);
    }

    @Test
    void textIsCompressedAndJarsAreNot() throws Exception {
        byte[] text = TestFiles.text(random, 50_000);
        byte[] jarNamedText = TestFiles.text(random, 50_000);
        byte[] noise = TestFiles.randomBytes(random, 50_000);

        Build build = new Build()
                .file("config/big.cfg", text)
                .file("mods/compressible.jar", jarNamedText)
                .file("data/noise.dat", noise);
        build.pack("1");

        Map<String, PackedObject> index = build.manifest.getObjectIndex();
        PackedObject textObject = index.get(TestFiles.sha1(text));
        assertTrue(textObject.isDeflated());
        assertTrue(textObject.getLength() < text.length / 2);

        // Jars are already compressed, so they are never tried
        assertFalse(index.get(TestFiles.sha1(jarNamedText)).isDeflated());
        // Random data doesn't shrink enough, so it is stored as-is
        PackedObject noiseObject = index.get(TestFiles.sha1(noise));
        assertFalse(noiseObject.isDeflated());
        assertEquals(noise.length, noiseObject.getLength());

        assertEveryObjectReadsBack(build);
    }

    @Test
    void emptyFilesTakeNoSpace() throws Exception {
        Build build = new Build().file("empty.txt", new byte[0]).file("x.bin", TestFiles.randomBytes(random, 10));
        build.pack("1");

        PackedObject empty = build.manifest.getObjectIndex().get(TestFiles.sha1(new byte[0]));
        assertEquals(0, empty.getLength());
        assertEquals(0, empty.getSize());
        assertEquals(PackedObject.COMPRESSION_NONE, empty.getCompression());
    }

    @Test
    void manifestOnlyListsObjectsItUses() throws Exception {
        version1().pack("1");

        Build small = new Build().file("only.txt", TestFiles.text(random, 100));
        small.pack("2");

        assertEquals(1, small.manifest.getObjectIndex().size());
    }

    @Test
    void repackPutsOnlyLiveObjectsInOnePack() throws Exception {
        version1().pack("1");
        Build second = version1().file("extra.cfg", TestFiles.text(random, 500));
        second.pack("2");
        assertEquals(2, packFiles().length);

        Build third = new Build();
        Random r = new Random(3);
        for (int i = 0; i < 5; i++) {
            third.file("mods/new" + i + ".jar", TestFiles.randomBytes(r, 2000));
        }
        third.file("config/kept.cfg", second.contents.values().iterator().next());

        PackResult result = third.pack("3", true);

        assertEquals(third.contents.size(), result.getNewObjectCount());
        assertEquals(Collections.singleton(result.getPackFile().getName()), result.getPacksUsed());
        assertEveryObjectReadsBack(third);

        PackIndex index = mapper.readValue(new File(packsDir, ObjectPacker.INDEX_FILENAME), PackIndex.class);
        assertEquals(third.contents.keySet(), index.getObjects().keySet(), "repack must drop dead objects from the index");
        // Old packs are left alone: older manifests may still point at them
        assertEquals(3, packFiles().length);
    }

    @Test
    void missingIndexMeansEverythingIsPackedAgain() throws Exception {
        version1().pack("1");
        assertTrue(new File(packsDir, ObjectPacker.INDEX_FILENAME).delete());

        Build again = version1();
        PackResult result = again.pack("2");

        assertEquals(again.contents.size(), result.getNewObjectCount());
        assertEveryObjectReadsBack(again);
    }

    @Test
    void corruptIndexMeansEverythingIsPackedAgain() throws Exception {
        version1().pack("1");
        TestFiles.write(new File(packsDir, ObjectPacker.INDEX_FILENAME), "{ this is not json".getBytes("UTF-8"));

        Build again = version1();
        PackResult result = again.pack("2");

        assertEquals(again.contents.size(), result.getNewObjectCount());
        assertEveryObjectReadsBack(again);
    }

    @Test
    void packsAreDeterministic() throws Exception {
        PackResult first = version1().pack("1");
        byte[] firstPack = TestFiles.read(first.getPackFile());
        byte[] firstIndex = TestFiles.read(new File(packsDir, ObjectPacker.INDEX_FILENAME));

        // Build the same thing again from scratch elsewhere
        File otherPacks = new File(temp, "other/packs");
        File otherObjects = new File(temp, "other/staging");
        objectsDir = otherObjects;
        packsDir = otherPacks;
        PackResult second = version1().pack("1");

        assertEquals(first.getPackFile().getName(), second.getPackFile().getName());
        assertArrayEquals(firstPack, TestFiles.read(second.getPackFile()));
        assertArrayEquals(firstIndex, TestFiles.read(new File(otherPacks, ObjectPacker.INDEX_FILENAME)));
    }

    @Test
    void relatedFilesAreStoredNextToEachOther() throws Exception {
        Build build = new Build()
                .file("mods/b.jar", TestFiles.randomBytes(random, 100))
                .file("config/z.cfg", TestFiles.randomBytes(random, 100))
                .file("mods/a.jar", TestFiles.randomBytes(random, 100))
                .file("config/a.cfg", TestFiles.randomBytes(random, 100));
        build.pack("1");

        List<String> order = new ArrayList<String>();
        List<ManifestEntry> tasks = new ArrayList<ManifestEntry>(build.manifest.getTasks());
        tasks.sort(Comparator.comparingLong(t ->
                build.manifest.getObjectIndex().get(((FileInstall) t).getHash()).getOffset()));
        for (ManifestEntry task : tasks) {
            order.add(((FileInstall) task).getTo());
        }
        assertEquals(Arrays.asList("config/a.cfg", "config/z.cfg", "mods/a.jar", "mods/b.jar"), order);
    }

    @Test
    void externalUrlFilesAreNotPacked() throws Exception {
        Build build = new Build().file("mods/local.jar", TestFiles.randomBytes(random, 100));
        FileInstall external = new FileInstall();
        external.setHash("eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee");
        external.setLocation("https://example.com/mods/big.jar");
        external.setTo("mods/big.jar");
        build.manifest.getTasks().add(external);

        build.pack("1");

        assertEquals(1, build.manifest.getObjectIndex().size());
        assertNull(build.manifest.findPackedObject(external.getHash()));
    }

    @Test
    void loaderFilesArePacked() throws Exception {
        Build build = new Build().file("mods/a.jar", TestFiles.randomBytes(random, 100));
        byte[] binpatch = TestFiles.randomBytes(random, 2000);
        String hash = TestFiles.sha1(binpatch);
        String location = hash.substring(0, 2) + "/" + hash.substring(2, 4) + "/" + hash;
        TestFiles.write(new File(objectsDir, location), binpatch);

        DownloadableFile file = new DownloadableFile();
        file.setName("client.lzma");
        file.setHash(hash);
        file.setLocation(location);
        file.setSide(Side.CLIENT);
        file.setSize(binpatch.length);
        build.manifest.getLoaders().put("forge", new LoaderManifest(null, null, Collections.singletonList(file)));
        build.contents.put(hash, binpatch);

        build.pack("1");

        assertEveryObjectReadsBack(build);
    }

    @Test
    void missingObjectFailsTheBuild() throws Exception {
        Build build = new Build().file("mods/a.jar", TestFiles.randomBytes(random, 100));
        FileInstall broken = new FileInstall();
        broken.setHash("ffffffffffffffffffffffffffffffffffffffff");
        broken.setLocation("ff/ff/ffffffffffffffffffffffffffffffffffffffff");
        broken.setTo("mods/broken.jar");
        build.manifest.getTasks().add(broken);

        IOException e = assertThrows(IOException.class, () -> build.pack("1"));
        assertTrue(e.getMessage().contains("missing"), e.getMessage());
    }

    private Map<String, PackedObject> readIndex() throws IOException {
        return mapper.readValue(new File(packsDir, ObjectPacker.INDEX_FILENAME), PackIndex.class).getObjects();
    }

    // ---- Deletions ----

    @Test
    void deletedFileIsRemovedFromTheManifestAndTheIndex() throws Exception {
        byte[] kept = TestFiles.randomBytes(random, 1000);
        byte[] deleted = TestFiles.randomBytes(random, 1000);
        new Build().file("mods/kept.jar", kept).file("mods/deleted.jar", deleted).pack("1");
        assertTrue(readIndex().containsKey(TestFiles.sha1(deleted)));

        Build second = new Build().file("mods/kept.jar", kept);
        PackResult result = second.pack("2");

        assertEquals(1, result.getRemovedObjectCount());
        assertEquals(Collections.singleton(TestFiles.sha1(kept)), second.manifest.getObjectIndex().keySet());
        assertEquals(Collections.singleton(TestFiles.sha1(kept)), readIndex().keySet());
        for (ManifestEntry task : second.manifest.getTasks()) {
            assertNotEquals("mods/deleted.jar", ((FileInstall) task).getTo());
        }
    }

    @Test
    void replacedVersionOfAFileIsRemovedFromTheIndex() throws Exception {
        byte[] oldVersion = TestFiles.randomBytes(random, 1000);
        byte[] newVersion = TestFiles.randomBytes(random, 1200);
        new Build().file("mods/mod.jar", oldVersion).pack("1");

        PackResult result = new Build().file("mods/mod.jar", newVersion).pack("2");

        assertEquals(1, result.getRemovedObjectCount());
        assertFalse(readIndex().containsKey(TestFiles.sha1(oldVersion)));
        assertTrue(readIndex().containsKey(TestFiles.sha1(newVersion)));
    }

    @Test
    void fileRestoredAfterBeingDeletedIsPackedAgain() throws Exception {
        byte[] mod = TestFiles.randomBytes(random, 1000);
        byte[] other = TestFiles.randomBytes(random, 1000);
        new Build().file("mods/mod.jar", mod).file("mods/other.jar", other).pack("1");
        new Build().file("mods/other.jar", other).pack("2");

        Build third = new Build().file("mods/mod.jar", mod).file("mods/other.jar", other);
        PackResult result = third.pack("3");

        assertEquals(1, result.getNewObjectCount());
        assertEquals(result.getPackFile().getName(), third.manifest.findPackedObject(TestFiles.sha1(mod)).getPack());
        assertEveryObjectReadsBack(third);
    }

    @Test
    void packWithNothingLeftInUseIsReportedUnused() throws Exception {
        PackResult first = new Build().file("mods/a.jar", TestFiles.randomBytes(random, 1000)).pack("1");
        PackResult second = new Build().file("mods/a.jar", TestFiles.randomBytes(random, 1000)).pack("2");

        assertEquals(Collections.singleton(first.getPackFile().getName()), second.getUnusedPacks());
        assertEquals(Collections.singleton(second.getPackFile().getName()), second.getPacksUsed());
        assertEquals(0, second.getDeadBytes());
    }

    @Test
    void packWithSomeObjectsStillInUseIsNotReportedUnused() throws Exception {
        byte[] kept = TestFiles.randomBytes(random, 1000);
        PackResult first = new Build().file("mods/kept.jar", kept)
                .file("mods/gone.jar", TestFiles.randomBytes(random, 3000)).pack("1");

        PackResult second = new Build().file("mods/kept.jar", kept).pack("2");

        assertTrue(second.getUnusedPacks().isEmpty());
        assertEquals(Collections.singleton(first.getPackFile().getName()), second.getPacksUsed());
        assertEquals(3000, second.getDeadBytes());
        assertEquals(4000, second.getUsedPackBytes());
        assertTrue(second.isRepackSuggested(), "75% of the pack is dead data");
    }

    @Test
    void repackIsNotSuggestedWhileMostDataIsLive() throws Exception {
        byte[] kept = TestFiles.randomBytes(random, 3000);
        new Build().file("mods/kept.jar", kept).file("mods/gone.jar", TestFiles.randomBytes(random, 1000)).pack("1");

        PackResult second = new Build().file("mods/kept.jar", kept).pack("2");

        assertEquals(1000, second.getDeadBytes());
        assertFalse(second.isRepackSuggested());
    }

    @Test
    void repackLeavesOnlyUnusedOldPacks() throws Exception {
        PackResult first = version1().pack("1");
        PackResult second = version1().file("extra.cfg", TestFiles.text(random, 500)).pack("2");

        PackResult repacked = version1().file("extra.cfg", TestFiles.text(new Random(9), 500)).pack("3", true);

        assertEquals(new TreeSet<String>(Arrays.asList(first.getPackFile().getName(), second.getPackFile().getName())),
                repacked.getUnusedPacks());
        assertEquals(0, repacked.getDeadBytes());
    }

    @Test
    void objectsOfOtherManifestsAreKept() throws Exception {
        byte[] shared = TestFiles.randomBytes(random, 1000);
        byte[] onlyOther = TestFiles.randomBytes(random, 1000);
        byte[] onlyThis = TestFiles.randomBytes(random, 1000);

        // Another modpack built into the same folder
        Build other = new Build().file("mods/shared.jar", shared).file("mods/other.jar", onlyOther);
        PackResult otherResult = other.pack("other-1");

        // This modpack uses the shared file at first, then drops it
        otherManifests.add(other.manifest);
        new Build().file("mods/shared.jar", shared).file("mods/mine.jar", onlyThis).pack("mine-1");
        PackResult result = new Build().file("mods/mine.jar", onlyThis).pack("mine-2");

        assertEquals(0, result.getRemovedObjectCount());
        assertTrue(readIndex().keySet().containsAll(Arrays.asList(
                TestFiles.sha1(shared), TestFiles.sha1(onlyOther), TestFiles.sha1(onlyThis))));
        assertFalse(result.getUnusedPacks().contains(otherResult.getPackFile().getName()));
    }

    @Test
    void withoutTheOtherManifestItsObjectsWouldBeRemoved() throws Exception {
        // The counterpart of objectsOfOtherManifestsAreKept, to show the other manifest is what keeps them
        Build other = new Build().file("mods/other.jar", TestFiles.randomBytes(random, 1000));
        PackResult otherResult = other.pack("other-1");

        PackResult result = new Build().file("mods/mine.jar", TestFiles.randomBytes(random, 1000)).pack("mine-1");

        assertEquals(1, result.getRemovedObjectCount());
        assertTrue(result.getUnusedPacks().contains(otherResult.getPackFile().getName()));
    }

    @Test
    void repackKeepsTheObjectsOfOtherManifests() throws Exception {
        byte[] onlyOther = TestFiles.randomBytes(random, 1000);
        Build other = new Build().file("mods/other.jar", onlyOther);
        PackResult otherResult = other.pack("other-1");

        otherManifests.add(other.manifest);
        PackResult result = new Build().file("mods/mine.jar", TestFiles.randomBytes(random, 1000)).pack("mine-1", true);

        assertEquals(otherResult.getPackFile().getName(), readIndex().get(TestFiles.sha1(onlyOther)).getPack());
        assertFalse(result.getUnusedPacks().contains(otherResult.getPackFile().getName()));
        assertEquals(Collections.singleton(result.getPackFile().getName()), result.getPacksUsed());
    }

    @Test
    void packNamesAreSafeFileNames() {
        assertEquals("My_Pack-1.2.3", ObjectPacker.sanitize("My Pack-1.2.3"));
        assertEquals("a_.._b", ObjectPacker.sanitize("a/../b"));
        assertEquals("x", ObjectPacker.sanitize("..x"));
    }
}
