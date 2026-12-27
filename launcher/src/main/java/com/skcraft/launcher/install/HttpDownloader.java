/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.install;

import com.google.common.base.Charsets;
import com.google.common.base.Strings;
import com.google.common.hash.HashFunction;
import com.google.common.hash.Hashing;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.ListeningExecutorService;
import com.google.common.util.concurrent.MoreExecutors;
import com.skcraft.concurrency.ProgressObservable;
import com.skcraft.launcher.install.packed.*;
import com.skcraft.launcher.model.modpack.PackedObject;
import com.skcraft.launcher.util.HttpRequest;
import com.skcraft.launcher.util.SharedLocale;
import lombok.Getter;
import lombok.NonNull;
import lombok.Setter;
import lombok.extern.java.Log;

import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.skcraft.launcher.LauncherUtils.concat;
import static com.skcraft.launcher.util.SharedLocale.tr;

@Log
public class HttpDownloader implements Downloader {

    private static final Pattern CONTENT_RANGE = Pattern.compile("bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)");
    /** The Content-Range of a 416, which gives the length of the file. */
    private static final Pattern CONTENT_RANGE_UNSATISFIED = Pattern.compile("bytes\\s+\\*/(\\d+)");
    /** How many failed downloads the error of {@link #execute()} names. */
    private static final int LISTED_FAILURES = 5;

    private final Random random = new Random();
    private final HashFunction hf = Hashing.sha1();

    private final File tempDir;
    @Getter @Setter private int threadCount = 6;
    @Getter @Setter private int retryDelay = 2000;
    @Getter @Setter private int tryCount = 3;
    @Getter @Setter private RangePlanner rangePlanner = new RangePlanner();

    private List<HttpDownloadJob> queue = new ArrayList<HttpDownloadJob>();
    private final Set<String> usedKeys = new HashSet<String>();

    private final Map<String, PackedObjectHandle> packedHandles = new HashMap<String, PackedObjectHandle>();
    private final List<PackedSlice> packedSlices = new ArrayList<PackedSlice>();
    private List<DownloadJob> jobs = Collections.emptyList();

    private final List<DownloadJob> running = new ArrayList<DownloadJob>();
    private final List<DownloadJob> failed = new ArrayList<DownloadJob>();
    private long downloaded = 0;
    private long total = 0;
    private int left = 0;

    /**
     * Create a new downloader using the given executor.
     *
     * @param tempDir the temporary directory
     */
    public HttpDownloader(@NonNull File tempDir) {
        this.tempDir = tempDir;
    }

    /**
     * Make sure that we aren't re-using hash IDs.
     *
     * @param baseKey the key to make unique
     * @return a unique key
     */
    private String createUniqueKey(String baseKey) {
        String key = baseKey;
        int i = 0;
        while (usedKeys.contains(key)) {
            key = baseKey + "_" + (i++);
        }
        usedKeys.add(key);
        return key;
    }

    @Override
    public synchronized File download(@NonNull List<URL> urls, @NonNull String key, long size, String name) {
        if (urls.isEmpty()) {
            throw new IllegalArgumentException("Can't download empty list of URLs");
        }

        String hash = hf.hashString(Strings.nullToEmpty(key) + urls.get(0), Charsets.UTF_8).toString();
        hash = createUniqueKey(hash);
        File tempFile = new File(tempDir, hash.substring(0, 2) + "/" + hash);

        // If the file is already downloaded (such as from before), then don't re-download
        if (!tempFile.exists()) {
            total += size;
            left++;
            queue.add(new HttpDownloadJob(tempFile, urls, size, name != null ? name : tempFile.getName()));
        }

        return tempFile;
    }


    @Override
    public File download(URL url, String key, long size, String name) {
        List<URL> urls = new ArrayList<URL>();
        urls.add(url);
        return download(urls, key, size, name);
    }

    @Override
    public synchronized PackedObjectHandle downloadPacked(@NonNull URL packsUrl, @NonNull String hash,
                                                          @NonNull PackedObject object, String name) {
        String key = hash.toLowerCase();
        PackedObjectHandle handle = packedHandles.get(key);

        if (handle == null) {
            File file = new File(tempDir, "packed/" + key.substring(0, 2) + "/" + key);
            handle = new PackedObjectHandle(file, key);
            packedHandles.put(key, handle);

            // Files in the packed dir are only ever renamed into place once verified
            if (!file.exists()) {
                URL packUrl;
                try {
                    packUrl = concat(packsUrl, object.getPack());
                } catch (MalformedURLException e) {
                    throw new IllegalArgumentException("Bad pack name " + object.getPack(), e);
                }

                packedSlices.add(new PackedSlice(packUrl, key, object, file, name != null ? name : key));
                total += object.getLength();
            }
        }

        return handle.retain();
    }

    /**
     * Prevent further downloads from being queued and download queued files.
     *
     * @throws InterruptedException thrown on interruption
     * @throws IOException thrown on I/O error
     */
    public void execute() throws InterruptedException, IOException {
        synchronized (this) {
            queue = Collections.unmodifiableList(queue);

            List<DownloadJob> jobs = new ArrayList<DownloadJob>(queue);

            for (PackedSlice slice : packedSlices) {
                if (slice.getLength() == 0) {
                    PackSliceWriter.writeEmpty(slice);
                }
            }

            List<RangeRequest> requests = rangePlanner.plan(packedSlices);
            for (RangeRequest request : requests) {
                jobs.add(new RangeDownloadJob(request));
                left++;
            }

            if (!requests.isEmpty()) {
                log.info("Downloading " + packedSlices.size() + " packed object(s) using " +
                        requests.size() + " range request(s)");
            }

            this.jobs = Collections.unmodifiableList(jobs);
        }

        ListeningExecutorService executor = MoreExecutors.listeningDecorator(
                Executors.newFixedThreadPool(threadCount));

        try {
            List<ListenableFuture<?>> futures = new ArrayList<ListenableFuture<?>>();

            synchronized (this) {
                for (DownloadJob job : jobs) {
                    futures.add(executor.submit(job));
                }
            }

            try {
                Futures.allAsList(futures).get();
            } catch (ExecutionException e) {
                throw new IOException("Something went wrong", e);
            }

            synchronized (this) {
                if (failed.size() > 0) {
                    throw new IOException(describeFailures(failed));
                }
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Override
    public synchronized double getProgress() {
        if (total <= 0) {
            return -1;
        }

        long downloaded = this.downloaded;
        for (DownloadJob job : running) {
            downloaded += Math.max(0, job.getProgress() * job.getSize());
        }
        return downloaded / (double) total;
    }

    @Override
    public synchronized String getStatus() {
        String failMessage = tr("downloader.failedCount", failed.size());
        if (running.size() == 1) {
            return tr("downloader.downloadingItem", running.get(0).getName()) +
                    "\n" + running.get(0).getStatus() +
                    "\n" + failMessage;
        } else if (running.size() > 0) {
            StringBuilder builder = new StringBuilder();
            for (DownloadJob job : running) {
                builder.append("\n");
                builder.append(job.getStatus());
            }
            return tr("downloader.downloadingList", jobs.size(), left, failed.size()) +
                    builder.toString() +
                    "\n" + failMessage;
        } else {
            return SharedLocale.tr("downloader.noDownloads");
        }
    }

    private void sleepBeforeRetry() throws InterruptedException {
        Thread.sleep((long) (retryDelay / 2 + (random.nextDouble() * retryDelay)));
    }

    /**
     * A unit of work for the download thread pool.
     */
    public abstract class DownloadJob implements Runnable, ProgressObservable {
        @Getter protected final long size;
        @Getter protected final String name;

        private IOException failure;

        protected DownloadJob(long size, String name) {
            this.size = size;
            this.name = name;
        }

        @Override
        public void run() {
            try {
                synchronized (HttpDownloader.this) {
                    running.add(this);
                }

                download();

                synchronized (HttpDownloader.this) {
                    downloaded += size;
                }
            } catch (IOException e) {
                // The message says what went wrong. The stack trace only helps a developer.
                log.warning("Download of " + name + " failed: " + describe(e));
                log.log(Level.FINE, "Download of " + name + " failed", e);
                synchronized (HttpDownloader.this) {
                    failure = e;
                    failed.add(this);
                }
            } catch (InterruptedException e) {
                log.info("Download of " + name + " was interrupted");
            } finally {
                synchronized (HttpDownloader.this) {
                    left--;
                    running.remove(this);
                }
            }
        }

        protected abstract void download() throws IOException, InterruptedException;

        /** Why this download failed, or null. */
        IOException getFailure() {
            synchronized (HttpDownloader.this) {
                return failure;
            }
        }

        @Override
        public String getStatus() {
            double progress = getProgress();
            if (progress >= 0) {
                return tr("downloader.jobProgress", name, Math.round(progress * 100 * 100) / 100.0);
            } else {
                return tr("downloader.jobPending", name);
            }
        }
    }

    public class HttpDownloadJob extends DownloadJob {
        private final File destFile;
        private final List<URL> urls;
        private HttpRequest request;

        private HttpDownloadJob(File destFile, List<URL> urls, long size, String name) {
            super(size, name);
            this.destFile = destFile;
            this.urls = urls;
        }

        @Override
        protected void download() throws IOException, InterruptedException {
            log.log(Level.INFO, "Downloading " + destFile + " from " + urls);

            File destDir = destFile.getParentFile();
            File tempFile = new File(destDir, destFile.getName() + ".tmp");
            destDir.mkdirs();

            // Try to download
            download(tempFile);

            destFile.delete();
            if (!tempFile.renameTo(destFile)) {
                throw new IOException(String.format("Failed to rename %s to %s", tempFile, destFile));
            }
        }

        private void download(File file) throws IOException, InterruptedException {
            int trial = 0;
            boolean first = true;
            IOException lastException = null;

            do {
                for (URL url : urls) {
                    // Sleep between each trial
                    if (!first) {
                        sleepBeforeRetry();
                    }
                    first = false;

                    try {
                        tryDownloadFrom(url, file, null, 0);
                        return;
                    } catch (IOException e) {
                        lastException = e;
                    }
                }
            } while (++trial < tryCount);

            throw new IOException("Failed to download from " + urls, lastException);
        }

        private void tryDownloadFrom(URL url, File file, HttpRequest.PartialDownloadInfo retryDetails, int tries)
                throws InterruptedException, IOException {
            try {
                request = HttpRequest.get(url);
                request.setResumeInfo(retryDetails).execute().expectResponseCode(200).saveContent(file);
            } catch (IOException e) {
                log.log(Level.WARNING, "Failed to download " + url, e);

                // We only want to try to resume a partial download if the request succeeded before
                // throwing an exception halfway through. If it didn't succeed, just throw the error.
                if (tries >= tryCount || !request.isConnected() || !request.isSuccessCode()) {
                    throw e;
                }

                Optional<HttpRequest.PartialDownloadInfo> byteRangeSupport = request.canRetryPartial();
                if (byteRangeSupport.isPresent()) {
                    tryDownloadFrom(url, file, byteRangeSupport.get(), tries + 1);
                } else {
                    throw e;
                }
            }
        }

        @Override
        public double getProgress() {
            HttpRequest request = this.request;
            return request != null ? request.getProgress() : -1;
        }
    }

    /**
     * Downloads one byte range of a pack file and splits it into its objects.
     *
     * <p>On failure, only the objects not written yet are requested again.</p>
     */
    public class RangeDownloadJob extends DownloadJob {
        private final RangeRequest range;
        private volatile long attemptLength = -1;
        private volatile long attemptRead = 0;

        private RangeDownloadJob(RangeRequest range) {
            super(storedBytes(range), describe(range));
            this.range = range;
        }

        @Override
        protected void download() throws IOException, InterruptedException {
            IOException lastException = null;

            for (int trial = 0; trial < tryCount; trial++) {
                List<PackedSlice> remaining = new ArrayList<PackedSlice>();
                for (PackedSlice slice : range.getSlices()) {
                    if (!slice.getDestFile().exists()) {
                        remaining.add(slice);
                    }
                }

                if (remaining.isEmpty()) {
                    return;
                }

                if (trial > 0) {
                    sleepBeforeRetry();
                }

                long start = remaining.get(0).getOffset();
                long end = 0;
                for (PackedSlice slice : remaining) {
                    end = Math.max(end, slice.getEnd());
                }

                try {
                    fetch(start, end, remaining);
                    return;
                } catch (IncompleteFileException e) {
                    // Asking again gets the same answer until the file on the server is fixed
                    throw e;
                } catch (IOException e) {
                    boolean again = trial + 1 < tryCount;
                    log.warning("Failed to download bytes " + start + "-" + (end - 1) + " of " +
                            range.getPackUrl() + ": " + describe(e) + (again ? ". Trying again." : ""));
                    log.log(Level.FINE, "Failed to download bytes " + start + "-" + (end - 1), e);
                    lastException = e;
                }
            }

            throw new IOException("Failed to download " + range.getSlices().size() + " object(s) from " +
                    range.getPackUrl(), lastException);
        }

        private void fetch(long start, long end, List<PackedSlice> slices) throws IOException, InterruptedException {
            log.info("Downloading bytes " + start + "-" + (end - 1) + " (" + slices.size() + " object(s)) from " +
                    range.getPackUrl());

            attemptRead = 0;
            attemptLength = end - start;

            HttpRequest request = HttpRequest.get(range.getPackUrl())
                    .header("Range", "bytes=" + start + "-" + (end - 1));

            try {
                request.execute();
                int code = request.getResponseCode();
                long streamStart;

                if (code == 206) {
                    streamStart = parseContentRangeStart(request.getHeaderField("Content-Range"));
                    if (streamStart > start) {
                        throw new IOException("Server returned a range starting at " + streamStart +
                                " when " + start + " was asked for");
                    }
                } else if (code == 200) {
                    // The server ignored the Range header: read the whole file from the start
                    log.warning("Server ignored the range request for " + range.getPackUrl() +
                            ", reading the file from the start");
                    streamStart = 0;
                    attemptLength = end;
                } else if (code == 416) {
                    throw incompleteFile(request.getHeaderField("Content-Range"), end);
                } else {
                    throw new IOException("Did not get expected response code, got " + code + " for " +
                            range.getPackUrl());
                }

                PackSliceWriter.write(new ProgressStream(request.getInputStream()), streamStart, slices);
            } finally {
                request.close();
            }
        }

        /**
         * A 416 means the range starts past the end of the file. The pack file on the server is
         * shorter than the manifest says, which happens when an upload of it stopped partway.
         */
        private IOException incompleteFile(String contentRange, long end) {
            Matcher m = CONTENT_RANGE_UNSATISFIED.matcher(Strings.nullToEmpty(contentRange).trim());
            if (!m.matches()) {
                return new IOException("The server refused the byte range (HTTP 416) for " + range.getPackUrl());
            }
            return new IncompleteFileException(range.getPackUrl() + " is only " + m.group(1) + " bytes on the " +
                    "server, but the modpack needs its bytes up to " + end + ". The file on the server is " +
                    "incomplete: upload it again, then purge it from the CDN's cache.");
        }

        @Override
        public double getProgress() {
            long length = attemptLength;
            if (length <= 0) {
                return -1;
            }
            return Math.min(1, attemptRead / (double) length);
        }

        private class ProgressStream extends FilterInputStream {
            ProgressStream(InputStream in) {
                super(in);
            }

            @Override
            public int read() throws IOException {
                int b = super.read();
                if (b != -1) attemptRead++;
                return b;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                int n = super.read(b, off, len);
                if (n > 0) attemptRead += n;
                return n;
            }
        }
    }

    /**
     * The bytes of the range that belong to objects, which is what the total counts.
     */
    private static long storedBytes(RangeRequest range) {
        long bytes = 0;
        for (PackedSlice slice : range.getSlices()) {
            bytes += slice.getLength();
        }
        return bytes;
    }

    private static String describe(RangeRequest range) {
        if (range.getSlices().size() == 1) {
            String name = range.getSlices().get(0).getName();
            return name != null ? name : range.getSlices().get(0).getHash();
        }
        return tr("downloader.packedObjects", range.getSlices().size());
    }

    /**
     * A file on the server that is shorter than it should be. Retrying doesn't help.
     */
    static class IncompleteFileException extends IOException {
        IncompleteFileException(String message) {
            super(message);
        }
    }

    /** The message of an exception and of what caused it, without repeating a message. */
    static String describe(Throwable e) {
        StringBuilder text = new StringBuilder();
        String last = null;
        for (Throwable t = e; t != null; t = t.getCause()) {
            String message = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
            if (last != null && last.contains(message)) continue;
            if (text.length() > 0) text.append(": ");
            text.append(message);
            last = message;
        }
        return text.toString();
    }

    private static String describeFailures(List<DownloadJob> failed) {
        StringBuilder text = new StringBuilder(failed.size() + " download(s) could not be completed");
        int listed = 0;
        for (DownloadJob job : failed) {
            if (listed++ == LISTED_FAILURES) {
                text.append("\n  ... and ").append(failed.size() - LISTED_FAILURES).append(" more");
                break;
            }
            IOException failure = job.getFailure();
            text.append("\n  ").append(job.name);
            if (failure != null) {
                text.append(": ").append(describe(failure));
            }
        }
        return text.toString();
    }

    static long parseContentRangeStart(String header) throws IOException {
        if (header == null) {
            throw new IOException("Partial response is missing the Content-Range header");
        }

        Matcher m = CONTENT_RANGE.matcher(header.trim());
        if (!m.matches()) {
            throw new IOException("Can't understand Content-Range: " + header);
        }

        return Long.parseLong(m.group(1));
    }
}
