/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.install.packed;

import com.google.common.hash.Hasher;
import com.google.common.hash.Hashing;
import com.google.common.io.ByteStreams;
import lombok.extern.java.Log;

import java.io.*;
import java.util.List;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

import static com.skcraft.launcher.LauncherUtils.checkInterrupted;

/**
 * Splits a stream of bytes from a pack file into one file per object, checking
 * the SHA-1 and size of each.
 *
 * <p>Each file is written to a temporary file next to its destination first and
 * only renamed into place once it has been verified, so a destination file that
 * exists is always complete.</p>
 */
@Log
public final class PackSliceWriter {

    public static final String EMPTY_SHA1 = "da39a3ee5e6b4b0d3255bfef95601890afd80709";
    private static final int BUFFER_SIZE = 32 * 1024;

    private PackSliceWriter() {
    }

    /**
     * Read the given slices from a stream.
     *
     * <p>Slices whose destination file already exists are skipped over without
     * being written again.</p>
     *
     * @param in the stream, positioned at {@code streamStart} in the pack
     * @param streamStart the pack offset of the first byte in the stream
     * @param slices the slices, sorted by offset and not overlapping
     * @throws IOException on I/O error, if the stream ends early or if an object does not match its hash
     * @throws InterruptedException on interruption
     */
    public static void write(InputStream in, long streamStart, List<PackedSlice> slices)
            throws IOException, InterruptedException {
        long position = streamStart;

        for (PackedSlice slice : slices) {
            checkInterrupted();

            if (slice.getOffset() < position) {
                throw new IOException(String.format(
                        "Slice for %s at offset %d overlaps the previous one (stream is at %d)",
                        slice.getHash(), slice.getOffset(), position));
            }

            skipFully(in, slice.getOffset() - position);
            position = slice.getOffset();

            if (slice.getDestFile().exists()) {
                skipFully(in, slice.getLength());
            } else {
                writeSlice(in, slice);
            }

            position += slice.getLength();
        }
    }

    /**
     * Create the file for an empty object, which needs no download.
     *
     * @param slice the slice, which must have a length of 0
     * @throws IOException on I/O error or if the slice is not the empty object
     */
    public static void writeEmpty(PackedSlice slice) throws IOException {
        if (slice.getLength() != 0 || slice.getObject().getSize() != 0
                || !EMPTY_SHA1.equalsIgnoreCase(slice.getHash())) {
            throw new IOException("Object " + slice.getHash() + " has no stored bytes but is not empty");
        }

        File dest = slice.getDestFile();
        dest.getParentFile().mkdirs();
        if (!dest.exists() && !dest.createNewFile()) {
            throw new IOException("Failed to create " + dest);
        }
    }

    private static void writeSlice(InputStream in, PackedSlice slice) throws IOException, InterruptedException {
        File dest = slice.getDestFile();
        File tempFile = new File(dest.getParentFile(), dest.getName() + ".part");
        dest.getParentFile().mkdirs();

        InputStream limited = ByteStreams.limit(in, slice.getLength());
        CountingStream stored = new CountingStream(limited);
        Inflater inflater = slice.getObject().isDeflated() ? new Inflater() : null;
        InputStream source = inflater != null ? new InflaterInputStream(stored, inflater, BUFFER_SIZE) : stored;

        Hasher hasher = Hashing.sha1().newHasher();
        long size = 0;
        boolean success = false;

        try {
            OutputStream out = new BufferedOutputStream(new FileOutputStream(tempFile));
            try {
                byte[] buffer = new byte[BUFFER_SIZE];
                int len;
                while ((len = source.read(buffer)) != -1) {
                    out.write(buffer, 0, len);
                    hasher.putBytes(buffer, 0, len);
                    size += len;
                    checkInterrupted();
                }
            } finally {
                out.close();
            }

            // The inflater may stop before reading every stored byte (e.g. a trailer)
            long remaining = slice.getLength() - stored.count;
            skipFully(stored, remaining);

            if (stored.count != slice.getLength()) {
                throw new EOFException(String.format("Stream ended %d bytes early while reading %s",
                        slice.getLength() - stored.count, slice.getHash()));
            }

            if (size != slice.getObject().getSize()) {
                throw new IOException(String.format("Object %s is %d bytes, expected %d",
                        slice.getHash(), size, slice.getObject().getSize()));
            }

            String actual = hasher.hash().toString();
            if (!actual.equalsIgnoreCase(slice.getHash())) {
                throw new IOException(String.format("Object %s has the wrong hash (got %s)",
                        slice.getHash(), actual));
            }

            dest.delete();
            if (!tempFile.renameTo(dest)) {
                throw new IOException(String.format("Failed to rename %s to %s", tempFile, dest));
            }

            success = true;
        } finally {
            if (inflater != null) {
                inflater.end();
            }
            if (!success) {
                tempFile.delete();
            }
        }
    }

    private static void skipFully(InputStream in, long n) throws IOException {
        if (n <= 0) return;

        byte[] buffer = new byte[(int) Math.min(BUFFER_SIZE, n)];
        long left = n;
        while (left > 0) {
            int read = in.read(buffer, 0, (int) Math.min(buffer.length, left));
            if (read == -1) {
                throw new EOFException("Stream ended with " + left + " bytes left to skip");
            }
            left -= read;
        }
    }

    /**
     * Counts bytes without closing the stream underneath when closed.
     */
    private static class CountingStream extends FilterInputStream {
        private long count;

        CountingStream(InputStream in) {
            super(in);
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b != -1) count++;
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) count += n;
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            long skipped = super.skip(n);
            count += skipped;
            return skipped;
        }

        @Override
        public void close() {
        }
    }

}
