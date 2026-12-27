/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder;

import com.beust.jcommander.JCommander;
import com.beust.jcommander.ParameterException;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.google.common.collect.Iterables;
import com.google.common.collect.Lists;
import com.google.common.hash.Hashing;
import com.google.common.io.ByteStreams;
import com.google.common.io.Closer;
import com.google.common.io.Files;
import com.skcraft.launcher.Launcher;
import com.skcraft.launcher.LauncherUtils;
import com.skcraft.launcher.builder.loaders.*;
import com.skcraft.launcher.builder.packing.ObjectPacker;
import com.skcraft.launcher.builder.packing.PackResult;
import com.google.common.base.Strings;
import com.skcraft.launcher.model.loader.BasicInstallProfile;
import com.skcraft.launcher.model.minecraft.Library;
import com.skcraft.launcher.model.minecraft.ReleaseList;
import com.skcraft.launcher.model.minecraft.Version;
import com.skcraft.launcher.model.minecraft.VersionManifest;
import com.skcraft.launcher.model.modpack.Manifest;
import com.skcraft.launcher.util.HttpRequest;
import com.skcraft.launcher.util.SimpleLogFormatter;
import lombok.Getter;
import lombok.NonNull;
import lombok.Setter;
import lombok.extern.java.Log;

import java.io.*;
import java.net.URL;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.jar.JarFile;
import java.util.logging.Level;
import java.util.zip.ZipEntry;

import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Strings.emptyToNull;
import static com.skcraft.launcher.util.HttpRequest.url;

/**
 * Builds packages for the launcher.
 */
@Log
public class PackageBuilder {
    private final Properties properties;
    private final ObjectMapper mapper;
    private ObjectWriter writer;
    private final Manifest manifest;
    private final PropertiesApplicator applicator;
    @Getter
    private boolean prettyPrint = false;

    @Getter @Setter
    private File baseDir;
    /** Where loose objects are written, which is a staging directory when packing. */
    @Getter @Setter
    private File objectsDir;

    /** Where downloaded libraries are kept between builds, or null to download them each time. */
    @Getter @Setter
    private File librariesCacheDir;
    /** Where each file of the modpack is, by hash, or null to copy them to the objects directory. */
    private Map<String, File> sources;
    /** The files that are only placeholders, because they are published already. */
    @Getter @Setter
    private PublishedFiles publishedFiles = new PublishedFiles();

    private List<Library> loaderLibraries = Lists.newArrayList();
    private List<Library> installerLibraries = Lists.newArrayList();
    private List<String> mavenRepos;
    private List<URL> jarMavens = Lists.newArrayList();

    /**
     * Create a new package builder.
     *
     * @param mapper the mapper
     * @param manifest the manifest
     */
    public PackageBuilder(@NonNull ObjectMapper mapper, @NonNull Manifest manifest) throws IOException {
        this.properties = LauncherUtils.loadProperties(Launcher.class,
                "launcher.properties", "com.skcraft.launcher.propertiesFile");

        this.mapper = mapper;
        this.manifest = manifest;
        this.applicator = new PropertiesApplicator(manifest);
        setPrettyPrint(false); // Set writer

        Closer closer = Closer.create();
        try {
            mavenRepos = mapper.readValue(closer.register(Launcher.class.getResourceAsStream("maven_repos.json")), new TypeReference<List<String>>() {
            });
        } finally {
            closer.close();
        }
    }

    public void setPrettyPrint(boolean prettyPrint) {
        if (prettyPrint) {
            writer = mapper.writerWithDefaultPrettyPrinter();
        } else {
            writer = mapper.writer();
        }
        this.prettyPrint = prettyPrint;
    }

    public void scan(File dir) throws IOException {
        logSection("Scanning for .info.json files...");

        FileInfoScanner infoScanner = new FileInfoScanner(mapper);
        infoScanner.walk(dir);
        for (FeaturePattern pattern : infoScanner.getPatterns()) {
            applicator.register(pattern);
        }

        logSection("Scanning for .url.txt files...");
        FileUrlScanner urlScanner = new FileUrlScanner();
        urlScanner.walk(dir);
    }

    public void addFiles(File dir, File destDir) throws IOException {
        logSection("Adding files to modpack...");

        collect(new ClientFileCollector(this.manifest, applicator, destDir), dir);
    }

    private void collect(ClientFileCollector collector, File dir) throws IOException {
        collector.setSources(sources);
        collector.setPublished(publishedFiles, dir);
        collector.walk(dir);
    }

    /**
     * Read the modpack's files from where they are when they are packed, instead of
     * copying them to the objects directory first. Most files of a build are packed
     * already, so nearly all of those copies are never read.
     */
    public void readFilesInPlace() {
        this.sources = new HashMap<String, File>();
    }

    /**
     * Add the files a dedicated server needs. URL override files are downloaded,
     * but features (.info.json files) are not read: a server installs every file.
     */
    public void addServerFiles(File dir, File destDir) throws IOException {
        logSection("Scanning for .url.txt files...");
        new FileUrlScanner().walk(dir);

        logSection("Adding server files to modpack...");
        collect(new ServerFileCollector(this.manifest, applicator, destDir), dir);
    }

    public void addLoaders(File dir, File librariesDir) {
        logSection("Checking for mod loaders to install...");

        VersionManifest version = manifest.getVersionManifest();
	    LinkedHashSet<Library> collected = new LinkedHashSet<>();

        File[] files = dir.listFiles(new JarFileFilter());
        if (files != null) {
            for (File file : files) {
                try {
                    processLoader(collected, file, librariesDir);
                } catch (IOException e) {
                    log.log(Level.WARNING, "Failed to add the loader at " + file.getAbsolutePath(), e);
                }
            }
        }

        this.loaderLibraries.addAll(collected);

        collected.addAll(version.getLibraries());
        version.setLibraries(collected);
    }

    private void processLoader(LinkedHashSet<Library> loaderLibraries, File file, File librariesDir) throws IOException {
        log.info("Installing " + file.getName() + "...");

        JarFile jarFile = new JarFile(file);
        Closer closer = Closer.create();
        ILoaderProcessor processor = null;

        try {
            ZipEntry profileEntry = BuilderUtils.getZipEntry(jarFile, "install_profile.json");

            if (profileEntry != null) {
                InputStream stream = jarFile.getInputStream(profileEntry);
                InputStreamReader reader = closer.register(new InputStreamReader(stream));

                BasicInstallProfile basicProfile = mapper.readValue(BuilderUtils.readStringFromStream(reader),
                        BasicInstallProfile.class);

                if (basicProfile.isLegacy()) {
                    processor = new OldForgeLoaderProcessor();
                } else {
                    processor = new ModernForgeLoaderProcessor(objectsDir != null ? objectsDir
                            : new File(baseDir, manifest.getObjectsLocation()));
                }
            } else if (BuilderUtils.getZipEntry(jarFile, "fabric-installer.json") != null) {
            	processor = new FabricLoaderProcessor(FabricLoaderProcessor.Variant.FABRIC);
            } else if (BuilderUtils.getZipEntry(jarFile, "quilt_installer.json") != null) {
                processor = new FabricLoaderProcessor(FabricLoaderProcessor.Variant.QUILT);
            }
        } finally {
            closer.close();
            jarFile.close();
        }

        if (processor != null) {
            LoaderResult result = processor.process(file, manifest, mapper, baseDir);

            if (result == null) {
                log.warning("Loader " + file.getName() + " failed to process.");
                return;
            }

            loaderLibraries.addAll(result.getLoaderLibraries());
            installerLibraries.addAll(result.getProcessorLibraries());
            jarMavens.addAll(result.getJarMavens());
        } else {
            log.warning("Loader " + file.getName() + " was skipped due to missing metadata. " +
                    "Is it really a loader JAR?");
        }
    }

    public void downloadLibraries(File librariesDir) throws IOException, InterruptedException {
        logSection("Downloading libraries...");

        for (Library library : Iterables.concat(loaderLibraries, installerLibraries)) {
            library.ensureDownloadsExist();

            for (Library.Artifact artifact : library.getDownloads().getAllArtifacts()) {
                File outputPath = new File(librariesDir, artifact.getPath());

                if (!outputPath.exists() && !copyCachedLibrary(artifact, outputPath)) {
                    Files.createParentDirs(outputPath);
                    boolean found = false;
                    boolean urlEmpty = artifact.getUrl().isEmpty();

                    // If URL doesn't end with a /, it might be the direct file
                    if (!urlEmpty && !artifact.getUrl().endsWith("/")) {
                        found = tryDownloadLibrary(library, artifact, artifact.getUrl(), outputPath);
                    }

                    // Look inside the loader JARs
                    if (!found) {
                        for (URL base : jarMavens) {
                            found = tryFetchLibrary(library, new URL(base, artifact.getPath()), outputPath);
                            if (found) break;
                        }
                    }

                    // Assume artifact URL is a maven repository URL and try that
                    if (!found && !urlEmpty) {
                        URL url = LauncherUtils.concat(url(artifact.getUrl()), artifact.getPath());
                        found = tryDownloadLibrary(library, artifact, url.toString(), outputPath);
                    }

                    // Try each repository if not found yet
                    if (!found) {
                        for (String baseUrl : mavenRepos) {
                            found = tryDownloadLibrary(library, artifact, baseUrl + artifact.getPath(),
                                    outputPath);
                            if (found) break;
                        }
                    }

                    if (!found) {
                        log.warning("!! Failed to download the library " + library.getName() +
                                " -- this means your copy of the libraries will lack this file");
                    } else {
                        cacheLibrary(artifact, outputPath);
                    }
                }
            }
        }
    }

    /**
     * @return true if the library was in the cache and has the right hash, so it doesn't have to be downloaded
     */
    private boolean copyCachedLibrary(Library.Artifact artifact, File outputPath) throws IOException {
        if (librariesCacheDir == null) return false;
        File cached = new File(librariesCacheDir, artifact.getPath());
        if (!hasHash(cached, artifact)) return false;

        Files.createParentDirs(outputPath);
        Files.copy(cached, outputPath);
        return true;
    }

    /** Keep a downloaded library, if its hash is known and right. */
    private void cacheLibrary(Library.Artifact artifact, File file) throws IOException {
        if (librariesCacheDir == null || !hasHash(file, artifact)) return;
        File cached = new File(librariesCacheDir, artifact.getPath());
        Files.createParentDirs(cached);
        Files.copy(file, cached);
    }

    private static boolean hasHash(File file, Library.Artifact artifact) throws IOException {
        return file.isFile() && !Strings.isNullOrEmpty(artifact.getSha1()) &&
                Files.hash(file, Hashing.sha1()).toString().equalsIgnoreCase(artifact.getSha1());
    }

    private boolean tryDownloadLibrary(Library library, Library.Artifact artifact, String baseUrl, File outputPath)
            throws IOException, InterruptedException {
        URL url = new URL(baseUrl);

        if (url.getPath().isEmpty() || url.getPath().equals("/")) {
            // empty path, this is probably the first "is this a full URL" try.
            return false;
        }

        // Some repositories compress their files
        List<Compressor> compressors = BuilderUtils.getCompressors(baseUrl);
        for (Compressor compressor : Lists.reverse(compressors)) {
            url = new URL(compressor.transformPathname(url.toString()));
        }

        File tempFile = File.createTempFile("launcherlib", null);

        try {
            log.info("Downloading library " + library.getName() + " from " + url + "...");
            HttpRequest.get(url).execute().expectResponseCode(200)
                    .expectContentType("application/java-archive", "application/octet-stream", "application/zip")
                    .saveContent(tempFile);
        } catch (IOException e) {
            log.info("Could not get file from " + url + ": " + e.getMessage());
            return false;
        }

        writeLibraryToFile(outputPath, tempFile, compressors);
        return true;
    }

    private boolean tryFetchLibrary(Library library, URL url, File outputPath)
            throws IOException {
        File tempFile = File.createTempFile("launcherlib", null);

        Closer closer = Closer.create();
        try {
            log.info("Reading library " + library.getName() + " from " + url.toString());
            InputStream stream = closer.register(url.openStream());
            stream = closer.register(new BufferedInputStream(stream));

            ByteStreams.copy(stream, closer.register(new FileOutputStream(tempFile)));
        } catch (IOException e) {
            log.info("Could not get file from " + url + ": " + e.getMessage());
            return false;
        } finally {
            closer.close();
        }

        writeLibraryToFile(outputPath, tempFile, Collections.<Compressor>emptyList());
        return true;
    }

    private void writeLibraryToFile(File outputPath, File inputFile, List<Compressor> compressors) throws IOException {
        // Decompress (if needed) and write to file
        Closer closer = Closer.create();
        InputStream inputStream = closer.register(new FileInputStream(inputFile));
        inputStream = closer.register(new BufferedInputStream(inputStream));
        for (Compressor compressor : compressors) {
            inputStream = closer.register(compressor.createInputStream(inputStream));
        }
        ByteStreams.copy(inputStream, closer.register(new FileOutputStream(outputPath)));

        inputFile.delete();
        closer.close();
    }

    public void validateManifest() {
        checkNotNull(emptyToNull(manifest.getName()), "Package name is not defined");
        checkNotNull(emptyToNull(manifest.getGameVersion()), "Game version is not defined");
    }

    public void readConfig(File path) throws IOException {
        if (path != null) {
            BuilderConfig config = read(path, BuilderConfig.class);
            config.update(manifest);
            config.registerProperties(applicator);
        }
    }

    /**
     * Read the configuration for a server manifest: no launch flags and no features,
     * and the server's own list of user files.
     */
    public void readServerConfig(File path) throws IOException {
        BuilderConfig config = path != null ? read(path, BuilderConfig.class) : new BuilderConfig();
        config.update(manifest);
        manifest.setLaunchModifier(null);
        config.registerServerProperties(applicator);
    }

    public void readVersionManifest(File path) throws IOException, InterruptedException {
        logSection("Reading version manifest...");

        if (path.exists()) {
            VersionManifest versionManifest = read(path, VersionManifest.class);
            manifest.setVersionManifest(versionManifest);

            log.info("Loaded version manifest from " + path.getAbsolutePath());
        } else {
            URL url = url(properties.getProperty("versionManifestUrl"));

            log.info("Fetching version manifest from " + url + "...");

            ReleaseList releases = HttpRequest.get(url)
                    .execute()
                    .expectResponseCode(200)
                    .returnContent()
                    .asJson(ReleaseList.class);

            Version version = releases.find(manifest.getGameVersion());
            VersionManifest versionManifest = HttpRequest.get(url(version.getUrl()))
                .execute()
                .expectResponseCode(200)
                .returnContent()
                .asJson(VersionManifest.class);

            manifest.setVersionManifest(versionManifest);
        }
    }

    public void writeManifest(@NonNull File path) throws IOException {
        logSection("Writing manifest...");

        manifest.setFeatures(applicator.getFeaturesInUse());
        VersionManifest versionManifest = manifest.getVersionManifest();
        if (versionManifest != null) {
            versionManifest.setId(manifest.getGameVersion());
        }
        validateManifest();
        path.getAbsoluteFile().getParentFile().mkdirs();
        writer.writeValue(path, manifest);

        log.info("Wrote manifest to " + path.getAbsolutePath());
    }

    private static BuilderOptions parseArgs(String[] args) {
        BuilderOptions options = new BuilderOptions();
        new JCommander(options).parse(args);
        options.choosePaths();
        return options;
    }

    private <V> V read(File path, Class<V> clazz) throws IOException {
        try {
            if (path == null) {
                return clazz.newInstance();
            } else {
                return mapper.readValue(path, clazz);
            }
        } catch (InstantiationException e) {
            throw new IOException("Failed to create " + clazz.getCanonicalName(), e);
        } catch (IllegalAccessException e) {
            throw new IOException("Failed to create " + clazz.getCanonicalName(), e);
        }
    }

    /**
     * Build a package given the arguments.
     *
     * @param args arguments
     * @throws IOException thrown on I/O error
     * @throws InterruptedException on interruption
     */
    public static void main(String[] args) throws IOException, InterruptedException {
        try {
            build(args);
        } catch (ParameterException e) {
            new JCommander().usage();
            System.err.println("error: " + e.getMessage());
            System.exit(1);
        }
    }

    /**
     * Build a package given the arguments.
     *
     * @param args arguments
     * @return what was packed, or null if the package was built with loose objects
     * @throws ParameterException if the arguments are invalid
     * @throws IOException thrown on I/O error
     * @throws InterruptedException on interruption
     */
    public static PackResult build(String[] args) throws IOException, InterruptedException {
        BuilderOptions options = parseArgs(args);
        long started = System.nanoTime();

        // Initialize
        SimpleLogFormatter.configureGlobalLogger();
        ObjectMapper mapper = new ObjectMapper();
        mapper.setSerializationInclusion(JsonInclude.Include.NON_ABSENT);

        Manifest manifest = new Manifest();
        manifest.setMinimumVersion(Manifest.MIN_PROTOCOL_VERSION);
        PackageBuilder builder = new PackageBuilder(mapper, manifest);
        builder.setPrettyPrint(options.isPrettyPrinting());

        // A server manifest only lists files: the server installs its own game and loader
        boolean server = options.isServerSide();

        // From config
        if (server) {
            builder.readServerConfig(options.getConfigPath());
        } else {
            builder.readConfig(options.getConfigPath());
            builder.readVersionManifest(options.getVersionManifestPath());
        }
        builder.setBaseDir(options.getOutputPath());

        // From options
        manifest.updateName(options.getName());
        manifest.updateTitle(options.getTitle());
        manifest.updateGameVersion(options.getGameVersion());
        manifest.setVersion(options.getVersion());
        if (!server) {
            manifest.setLibrariesLocation(options.getLibrariesLocation());
        }
        manifest.setObjectsLocation(options.getObjectsLocation());

        // The published manifest this build replaces, read before it is overwritten
        Manifest previousManifest = readPackedManifest(options.getManifestPath());

        boolean packing = !options.isLooseObjects();
        File objectsDir = options.getObjectsDir();
        File stagingDir = null;
        if (packing) {
            manifest.setPacksLocation(options.getPacksLocation());
            if (objectsDir == null) {
                stagingDir = Files.createTempDir();
                objectsDir = stagingDir;
                builder.readFilesInPlace();
            }
        }
        builder.setObjectsDir(objectsDir);
        builder.setLibrariesCacheDir(options.getLibrariesCacheDir());
        builder.setPublishedFiles(PublishedFiles.load(options.getInputPath()));

        try {
            long filesRead;
            if (server) {
                builder.addServerFiles(options.getFilesDir(), objectsDir);
                filesRead = System.nanoTime();
            } else {
                builder.scan(options.getFilesDir());
                builder.addFiles(options.getFilesDir(), objectsDir);
                filesRead = System.nanoTime();
                builder.addLoaders(options.getLoadersDir(), options.getLibrariesDir());
                builder.downloadLibraries(options.getLibrariesDir());
            }

            long librariesRead = System.nanoTime();

            PackResult packResult = null;
            if (packing) {
                packResult = builder.packObjects(options.getPacksDir(), objectsDir, options.isRepack(),
                        findOtherManifests(options.getManifestPath()), previousManifest,
                        server ? "-server" : "");
            }

            long packed = System.nanoTime();

            builder.writeManifest(options.getManifestPath());

            logSection("Done");
            log.info(String.format("The build took %.1f s: %.1f s to read the files, %.1f s for the loader and " +
                            "its libraries, %.1f s to pack.", seconds(started, System.nanoTime()),
                    seconds(started, filesRead), seconds(filesRead, librariesRead), seconds(librariesRead, packed)));

            if (packResult != null) {
                logUploadInstructions(options, packResult);
            } else {
                log.info("Now upload the contents of " + options.getOutputPath() + " to your web server or CDN!");
            }

            return packResult;
        } finally {
            if (stagingDir != null) {
                deleteRecursively(stagingDir);
            }
        }
    }

    /**
     * Store the manifest's objects in pack files.
     *
     * @param packsDir the directory of pack files and the pack index
     * @param objectsDir the directory the loose objects were written to
     * @param repack true to put every object in one new pack
     * @return what was packed
     * @throws IOException on I/O error
     */
    public PackResult packObjects(File packsDir, File objectsDir, boolean repack,
                                  Collection<Manifest> otherManifests) throws IOException {
        return packObjects(packsDir, objectsDir, repack, otherManifests, null, "");
    }

    /**
     * Store the manifest's objects in pack files.
     *
     * @param packsDir the directory of pack files and the pack index
     * @param objectsDir the directory the loose objects were written to
     * @param repack true to put every object in one new pack
     * @param otherManifests the other published manifests that share the pack files
     * @param previousManifest the published manifest this build replaces, or null
     * @param nameSuffix added to the modpack name in the name of a new pack file
     * @return what was packed
     * @throws IOException on I/O error
     */
    public PackResult packObjects(File packsDir, File objectsDir, boolean repack,
                                  Collection<Manifest> otherManifests, Manifest previousManifest,
                                  String nameSuffix) throws IOException {
        logSection("Packing objects...");

        ObjectPacker packer = new ObjectPacker(packsDir, mapper);
        packer.setRepack(repack);
        packer.setOtherManifests(otherManifests);
        packer.setPreviousManifest(previousManifest);
        packer.setPublishedObjects(publishedFiles.getObjects());
        if (sources != null) {
            packer.setSources(sources);
        }
        packer.loadIndex();

        String packName = Strings.nullToEmpty(manifest.getName()) + Strings.nullToEmpty(nameSuffix);
        if (manifest.getVersion() != null) {
            packName += "-" + manifest.getVersion();
        }

        return packer.pack(manifest, objectsDir, packName);
    }

    /**
     * Read the other packed manifests next to the one being built. They usually share
     * the pack files (every modpack of a creator-tools workspace builds into the same
     * folder), so their objects must not be dropped from the pack index.
     *
     * @param manifestPath the manifest being built, which is left out
     * @return the other manifests that use pack files
     */
    static List<Manifest> findOtherManifests(File manifestPath) {
        List<Manifest> manifests = Lists.newArrayList();
        File dir = manifestPath.getAbsoluteFile().getParentFile();
        File[] files = dir != null ? dir.listFiles() : null;
        if (files == null) return manifests;

        for (File file : files) {
            if (!file.isFile() || !file.getName().endsWith(".json")) continue;
            if (file.getAbsoluteFile().equals(manifestPath.getAbsoluteFile())) continue;

            Manifest other = readPackedManifest(file);
            if (other != null) {
                log.info("Keeping the objects used by " + file.getName() + " in the pack index");
                manifests.add(other);
            }
        }

        return manifests;
    }

    /**
     * Read a manifest that uses pack files.
     *
     * @param file the file
     * @return the manifest, or null if the file is missing, is not a manifest (such as
     *         packages.json) or has no packed objects
     */
    static Manifest readPackedManifest(File file) {
        if (file == null || !file.isFile()) return null;

        ObjectMapper reader = new ObjectMapper()
                .configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

        try {
            Manifest manifest = reader.readValue(file, Manifest.class);
            if (manifest != null && manifest.getObjectIndex() != null && !manifest.getObjectIndex().isEmpty()) {
                return manifest;
            }
        } catch (Exception e) {
            // Not a manifest
        }

        return null;
    }

    private static void logUploadInstructions(BuilderOptions options, PackResult result) {
        log.info("This version uses " + result.getObjectCount() + " object(s) from " +
                result.getPacksUsed().size() + " pack file(s).");
        log.info("Upload these files to your web server or CDN, in this order:");
        if (result.getPackFile() != null) {
            log.info("  1. " + result.getPackFile().getAbsolutePath() + " (new pack, " +
                    result.getNewObjectCount() + " object(s), " + result.getNewBytes() + " bytes)");
        } else {
            log.info("  1. (no new pack file: every object was already packed)");
        }
        log.info("  2. " + options.getManifestPath().getAbsolutePath());
        log.info("  3. your package listing (packages.json), if it changed");
        log.info("Pack files must keep their names, next to the manifest in '" + options.getPacksLocation() +
                "/'. Keep older pack files published: this version still uses " + result.getPacksUsed());
        if (!result.getUnusedPacks().isEmpty()) {
            log.info("No manifest uses these pack files anymore. Delete them from the CDN (after uploading " +
                    "the new manifest) and from the packs folder: " + result.getUnusedPacks());
        }
    }

    private static void deleteRecursively(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        if (!file.delete() && file.exists()) {
            log.warning("Could not delete " + file.getAbsolutePath());
        }
    }

    private static double seconds(long from, long to) {
        return (to - from) / 1e9;
    }

    private static void logSection(String name) {
        log.info("");
        log.info("--- " + name + " ---");
    }

}
