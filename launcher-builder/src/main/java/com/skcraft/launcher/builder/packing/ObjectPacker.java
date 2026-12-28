/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.google.common.collect.ImmutableSet;
import com.google.common.hash.Hasher;
import com.google.common.hash.Hashing;
import com.google.common.io.ByteStreams;
import com.google.common.io.Files;
import com.skcraft.launcher.model.loader.LoaderManifest;
import com.skcraft.launcher.model.modpack.*;
import lombok.Getter;
import lombok.NonNull;
import lombok.Setter;
import lombok.extern.java.Log;
import org.apache.commons.io.FilenameUtils;

import java.io.*;
import java.util.*;
import java.util.logging.Level;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

/**
 * Stores a manifest's objects in pack files instead of one file per object.
 *
 * <p>Pack files are append-only: each build writes one new pack holding only the
 * objects that no earlier pack has, and {@code index.json} in the packs directory
 * records where every object ever packed lives. The manifest gets the index entries
 * for the objects it uses, which is all the launcher needs to download them with
 * HTTP range requests.</p>
 *
 * <p>Pack files are never changed once written and are named after their contents,
 * so they can be cached forever. Old pack files must stay published while any
 * published manifest refers to them.</p>
 */
@Log
public class ObjectPacker {

    public static final String INDEX_FILENAME = "index.json";
    public static final String PACK_EXTENSION = ".pack";

    /** Objects must shrink by at least this much to be stored compressed. */
    public static final double MIN_COMPRESSION_SAVING = 0.10;
    /** Objects bigger than this are never compressed. */
    public static final long MAX_COMPRESS_SIZE = 64 * 1024 * 1024;

    private static final Set<String> COMPRESSED_EXTENSIONS = ImmutableSet.of(
            "jar", "zip", "litemod", "gz", "tgz", "xz", "lzma", "bz2", "7z", "rar", "zst",
            "png", "jpg", "jpeg", "gif", "webp", "ogg", "mp3", "mp4", "webm", "pack", "mca");

    private final File packsDir;
    private final ObjectMapper mapper;
    @Getter private PackIndex index = new PackIndex();
    /** Ignore the existing index and put every object the manifest uses in one new pack. */
    @Getter @Setter private boolean repack;
    /**
     * Other published manifests that share these pack files (such as the other modpacks
     * in the same output directory). Their objects stay in the index and their packs
     * are never reported as unused.
     */
    @Getter @Setter private Collection<Manifest> otherManifests = new ArrayList<Manifest>();
    /**
     * The published manifest that this build replaces, if there is one. When there is
     * no pack index (a build on a clean machine, such as a CI runner), the index is
     * rebuilt from this manifest and {@link #otherManifests}, so objects that are
     * already published are not packed again.
     */
    @Getter @Setter private Manifest previousManifest;
    /**
     * Where the files of the modpack are, by hash. An object that is not in here is
     * looked for in the objects directory.
     */
    @Getter @Setter private Map<String, File> sources = Collections.emptyMap();
    /**
     * Published objects whose files are not on this computer, by hash. They are used
     * when the index doesn't have the object, such as a mod that moved from the
     * players' files to the server's: the build of the players' files dropped it.
     */
    @Getter @Setter private Map<String, PackedObject> publishedObjects = Collections.emptyMap();

    public ObjectPacker(@NonNull File packsDir, @NonNull ObjectMapper mapper) {
        this.packsDir = packsDir;
        this.mapper = mapper.copy().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    }

    public File getIndexFile() {
        return new File(packsDir, INDEX_FILENAME);
    }

    /**
     * Load the index of objects packed by earlier builds.
     *
     * <p>If there is no index file, the index is rebuilt from the published manifests
     * given with {@link #setPreviousManifest} and {@link #setOtherManifests}. With no
     * index and no manifests, or an unreadable index, every object gets packed again.</p>
     */
    public void loadIndex() {
        File file = getIndexFile();
        index = new PackIndex();

        if (!file.exists()) {
            int manifests = seedIndexFromManifests();
            if (manifests > 0) {
                log.info("No pack index at " + file.getAbsolutePath() + ", using the " +
                        index.getObjects().size() + " object(s) listed by " + manifests +
                        " published manifest(s)");
            } else {
                log.info("No pack index at " + file.getAbsolutePath() + ", every object will be packed");
            }
            return;
        }

        try {
            PackIndex loaded = mapper.readValue(file, PackIndex.class);
            if (loaded != null && loaded.getObjects() != null) {
                index = loaded;
            }
        } catch (IOException e) {
            log.log(Level.WARNING, "Could not read the pack index at " + file.getAbsolutePath() +
                    ", every object will be packed again", e);
        }
    }

    /**
     * Fill the index with the objects that published manifests say are packed.
     *
     * @return how many manifests had packed objects
     */
    private int seedIndexFromManifests() {
        List<Manifest> manifests = new ArrayList<Manifest>(otherManifests);
        if (previousManifest != null) {
            manifests.add(previousManifest);
        }

        int used = 0;
        for (Manifest manifest : manifests) {
            Map<String, PackedObject> objects = manifest.getObjectIndex();
            if (objects == null || objects.isEmpty()) continue;

            for (Map.Entry<String, PackedObject> entry : objects.entrySet()) {
                if (entry.getValue() != null && entry.getValue().getPack() != null) {
                    index.getObjects().put(entry.getKey().toLowerCase(), entry.getValue().copy());
                }
            }
            used++;
        }
        return used;
    }

    /**
     * Pack the objects that the manifest uses and fill in its object index.
     *
     * @param manifest the manifest, with every task and loader added
     * @param objectsDir the directory the builder wrote the loose objects to
     * @param packName the base name for a new pack file, such as the pack name and version
     * @return what was packed
     * @throws IOException on I/O error, or if an object is missing from the objects directory
     */
    public PackResult pack(@NonNull Manifest manifest, @NonNull File objectsDir, @NonNull String packName)
            throws IOException {
        Map<String, ObjectSource> needed = collectObjects(manifest, objectsDir, sources);

        // Objects still used by the other manifests sharing these packs
        Map<String, PackedObject> otherLive = new HashMap<String, PackedObject>();
        for (Manifest other : otherManifests) {
            if (other.getObjectIndex() == null) continue;
            for (Map.Entry<String, PackedObject> entry : other.getObjectIndex().entrySet()) {
                otherLive.put(entry.getKey().toLowerCase(), entry.getValue());
            }
        }

        // Start from the index without the objects nothing uses anymore. When repacking,
        // this manifest's objects are left out too, so they all go into the new pack.
        PackIndex baseIndex = new PackIndex();
        int removed = 0;
        for (Map.Entry<String, PackedObject> entry : index.getObjects().entrySet()) {
            String hash = entry.getKey();
            boolean usedHere = needed.containsKey(hash);
            boolean usedElsewhere = otherLive.containsKey(hash);

            if (!usedHere && !usedElsewhere) {
                removed++;
            } else if (!repack || usedElsewhere && !usedHere) {
                baseIndex.getObjects().put(hash, entry.getValue());
            }
        }

        List<ObjectSource> missing = new ArrayList<ObjectSource>();
        for (ObjectSource source : needed.values()) {
            PackedObject published = publishedObjects.get(source.hash);
            if (!repack && published != null && !baseIndex.getObjects().containsKey(source.hash)) {
                baseIndex.getObjects().put(source.hash, published.copy());
            }
            if (!baseIndex.getObjects().containsKey(source.hash)) {
                if (!source.file.isFile()) {
                    throw new IOException("Object " + source.hash + " (" + source.sortKey + ") is missing from " +
                            source.file.getAbsolutePath());
                }
                missing.add(source);
            }
        }

        Collections.sort(missing);

        PackResult result = new PackResult();
        result.setObjectCount(needed.size());
        result.setRemovedObjectCount(removed);
        if (removed > 0) {
            log.info(removed + " object(s) no longer used by any manifest were removed from the pack index");
        }

        PackIndex newIndex = new PackIndex();
        newIndex.getObjects().putAll(baseIndex.getObjects());

        if (!missing.isEmpty()) {
            File packFile = writePack(sanitize(packName), missing, newIndex);
            long bytes = packFile.length();

            result.setPackFile(packFile);
            result.setNewObjectCount(missing.size());
            result.setNewBytes(bytes);
            log.info(String.format("Packed %d new object(s) (%d bytes) into %s",
                    missing.size(), bytes, packFile.getAbsolutePath()));
        } else {
            log.info("Every object is already packed, no new pack file is needed");
        }

        // The manifest only gets the entries it uses
        Map<String, PackedObject> manifestIndex = new TreeMap<String, PackedObject>();
        Set<String> packs = new TreeSet<String>();
        for (String hash : needed.keySet()) {
            PackedObject object = newIndex.getObjects().get(hash).copy();
            manifestIndex.put(hash, object);
            packs.add(object.getPack());
        }
        manifest.setObjectIndex(manifestIndex);
        result.setPacksUsed(packs);

        index = newIndex;
        saveIndex();

        reportPackUsage(result, manifestIndex.values(), otherLive.values());

        return result;
    }

    /**
     * Work out which pack files no manifest uses anymore, and how much of the used
     * packs is data that no manifest uses.
     */
    private void reportPackUsage(PackResult result, Collection<PackedObject> current,
                                 Collection<PackedObject> others) {
        // Live bytes per pack, counting each stored object once
        Map<String, Set<Long>> seenOffsets = new HashMap<String, Set<Long>>();
        Map<String, Long> liveBytes = new TreeMap<String, Long>();
        for (Collection<PackedObject> objects : Arrays.asList(current, others)) {
            for (PackedObject object : objects) {
                Set<Long> seen = seenOffsets.get(object.getPack());
                if (seen == null) {
                    seen = new HashSet<Long>();
                    seenOffsets.put(object.getPack(), seen);
                }
                Long previous = liveBytes.get(object.getPack());
                if (previous == null) previous = 0L;
                if (seen.add(object.getOffset())) {
                    previous += object.getLength();
                }
                liveBytes.put(object.getPack(), previous);
            }
        }

        Set<String> unused = new TreeSet<String>();
        long totalBytes = 0;
        long deadBytes = 0;
        String[] names = packsDir.list();
        if (names != null) {
            for (String name : names) {
                if (!name.endsWith(PACK_EXTENSION)) continue;
                long size = new File(packsDir, name).length();
                Long live = liveBytes.get(name);
                if (live == null) {
                    unused.add(name);
                } else {
                    totalBytes += size;
                    deadBytes += Math.max(0, size - live);
                }
            }
        }

        result.setUnusedPacks(unused);
        result.setUsedPackBytes(totalBytes);
        result.setDeadBytes(deadBytes);

        if (!unused.isEmpty()) {
            log.info("These pack files are no longer used by any manifest and can be deleted " +
                    "from the CDN and from " + packsDir.getAbsolutePath() + ": " + unused);
        }
        if (result.isRepackSuggested()) {
            log.info(String.format("%d%% of the pack data in use is no longer needed by any manifest; " +
                    "consider building with --repack", Math.round(100.0 * deadBytes / totalBytes)));
        }
    }

    private void saveIndex() throws IOException {
        packsDir.mkdirs();
        File file = getIndexFile();
        File temp = new File(packsDir, INDEX_FILENAME + ".tmp");
        mapper.writerWithDefaultPrettyPrinter().writeValue(temp, index);
        file.delete();
        if (!temp.renameTo(file)) {
            throw new IOException("Failed to rename " + temp + " to " + file);
        }
    }

    /**
     * Find every object the manifest downloads from the objects directory.
     */
    static Map<String, ObjectSource> collectObjects(Manifest manifest, File objectsDir,
                                                    Map<String, File> sources) throws IOException {
        Map<String, ObjectSource> needed = new TreeMap<String, ObjectSource>();

        for (ManifestEntry entry : manifest.getTasks()) {
            if (entry instanceof FileInstall) {
                FileInstall file = (FileInstall) entry;
                addObject(needed, objectsDir, sources, file.getHash(), file.getLocation(), file.getTargetPath());
            }
        }

        if (manifest.getLoaders() != null) {
            for (Map.Entry<String, LoaderManifest> loader : manifest.getLoaders().entrySet()) {
                List<DownloadableFile> files = loader.getValue().getDownloadableFiles();
                if (files == null) continue;

                for (DownloadableFile file : files) {
                    addObject(needed, objectsDir, sources, file.getHash(), file.getLocation(),
                            "~loaders/" + file.getName());
                }
            }
        }

        return needed;
    }

    private static void addObject(Map<String, ObjectSource> needed, File objectsDir,
                                  Map<String, File> sources, String hash, String location, String sortKey) throws IOException {
        if (hash == null || location == null || isExternal(location)) {
            return; // Downloaded from its own URL (.url.txt)
        }

        hash = hash.toLowerCase();
        ObjectSource existing = needed.get(hash);
        if (existing != null) {
            if (sortKey.compareTo(existing.sortKey) < 0) {
                existing.sortKey = sortKey;
            }
            return;
        }

        File source = sources.get(hash);
        File file = source != null ? source : new File(objectsDir, location);
        needed.put(hash, new ObjectSource(hash, file, sortKey));
    }

    static boolean isExternal(String location) {
        return location.contains("://");
    }

    static String sanitize(String name) {
        return name.replaceAll("[^A-Za-z0-9._-]+", "_").replaceAll("^[._]+", "");
    }

    /**
     * Write a new pack file. It is named after the SHA-1 of its contents, so a pack
     * name always means the same bytes.
     *
     * @return the pack file
     */
    private File writePack(String baseName, List<ObjectSource> objects, PackIndex target) throws IOException {
        packsDir.mkdirs();
        File temp = File.createTempFile("pack-", ".tmp", packsDir);
        Hasher hasher = Hashing.sha1().newHasher();
        List<PackedObject> written = new ArrayList<PackedObject>();
        long offset = 0;

        try {
            OutputStream out = new HashingStream(
                    new BufferedOutputStream(new FileOutputStream(temp), 256 * 1024), hasher);
            try {
                for (ObjectSource source : objects) {
                    long size = source.file.length();
                    byte[] compressed = shouldTryCompressing(source, size) ? deflate(source.file) : null;

                    PackedObject object = new PackedObject();
                    object.setOffset(offset);
                    object.setSize(size);

                    if (compressed != null && compressed.length <= size * (1 - MIN_COMPRESSION_SAVING)) {
                        out.write(compressed);
                        object.setLength(compressed.length);
                        object.setCompression(PackedObject.COMPRESSION_DEFLATE);
                    } else {
                        InputStream in = new FileInputStream(source.file);
                        try {
                            long copied = ByteStreams.copy(in, out);
                            if (copied != size) {
                                throw new IOException(source.file + " changed size while being packed");
                            }
                        } finally {
                            in.close();
                        }
                        object.setLength(size);
                        object.setCompression(PackedObject.COMPRESSION_NONE);
                    }

                    offset += object.getLength();
                    target.getObjects().put(source.hash, object);
                    written.add(object);
                }
            } finally {
                out.close();
            }

            String fileName = (baseName.isEmpty() ? "" : baseName + "-") +
                    hasher.hash().toString().substring(0, 12) + PACK_EXTENSION;
            for (PackedObject object : written) {
                object.setPack(fileName);
            }

            File packFile = new File(packsDir, fileName);
            packFile.delete();
            if (!temp.renameTo(packFile)) {
                throw new IOException("Failed to rename " + temp + " to " + packFile);
            }
            return packFile;
        } finally {
            temp.delete();
        }
    }

    private static boolean shouldTryCompressing(ObjectSource source, long size) {
        if (size == 0 || size > MAX_COMPRESS_SIZE) {
            return false;
        }
        String extension = FilenameUtils.getExtension(source.sortKey).toLowerCase();
        return !COMPRESSED_EXTENSIONS.contains(extension);
    }

    static byte[] deflate(File file) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION);
        try {
            DeflaterOutputStream out = new DeflaterOutputStream(bytes, deflater);
            Files.copy(file, out);
            out.finish();
            out.close();
        } finally {
            deflater.end();
        }
        return bytes.toByteArray();
    }

    private static class HashingStream extends FilterOutputStream {
        private final Hasher hasher;

        HashingStream(OutputStream out, Hasher hasher) {
            super(out);
            this.hasher = hasher;
        }

        @Override
        public void write(int b) throws IOException {
            out.write(b);
            hasher.putByte((byte) b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
            hasher.putBytes(b, off, len);
        }
    }

    /**
     * An object to pack, sorted by where it is installed so related files end up
     * next to each other in the pack.
     */
    static class ObjectSource implements Comparable<ObjectSource> {
        final String hash;
        final File file;
        String sortKey;

        ObjectSource(String hash, File file, String sortKey) {
            this.hash = hash;
            this.file = file;
            this.sortKey = sortKey;
        }

        @Override
        public int compareTo(ObjectSource o) {
            int c = sortKey.compareTo(o.sortKey);
            return c != 0 ? c : hash.compareTo(o.hash);
        }
    }

}
