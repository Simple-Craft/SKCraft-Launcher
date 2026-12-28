/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import com.beust.jcommander.JCommander;
import com.beust.jcommander.ParameterException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.toml.TomlMapper;
import com.google.common.base.Charsets;
import com.google.common.base.Strings;
import com.google.common.collect.Lists;
import com.google.common.io.Files;
import com.skcraft.concurrency.ProgressObservable;
import com.skcraft.launcher.builder.BuilderConfig;
import com.skcraft.launcher.builder.BuilderOptions;
import com.skcraft.launcher.builder.FeaturePattern;
import com.skcraft.launcher.builder.FnPatternList;
import com.skcraft.launcher.builder.PublishedFiles;
import com.skcraft.launcher.model.modpack.Feature;
import com.skcraft.launcher.model.modpack.PackedObject;
import com.skcraft.launcher.persistence.Persistence;
import com.skcraft.launcher.util.SimpleLogFormatter;
import lombok.Data;
import lombok.Getter;
import lombok.NonNull;
import lombok.Setter;
import lombok.extern.java.Log;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a packwiz pack folder into the modpack project folder that
 * {@link com.skcraft.launcher.builder.PackageBuilder} and the creator tools use.
 *
 * <p>A packwiz pack holds a small {@code .pw.toml} file in place of each mod, so it
 * can be kept in Git. This downloads the file each one describes and puts it where
 * the builder expects it:</p>
 *
 * <ul>
 *     <li>{@code side = "both"}: next to where the .pw.toml was, such as {@code src/mods/}</li>
 *     <li>{@code side = "client"}: in a {@code _CLIENT} folder there, so servers don't get it</li>
 *     <li>{@code side = "server"}: in a {@code _SERVER} folder there, so players don't get it</li>
 * </ul>
 *
 * <p>Every other file of the pack (configs and so on) is copied as it is. The mod
 * loader named in {@code pack.toml} is downloaded into {@code loaders/}, and
 * {@code modpack.json} gets the game version from {@code pack.toml}.</p>
 */
@Log
public class PackwizMaterializer implements ProgressObservable {

    private static final String CLIENT_DIR = "_CLIENT";
    private static final String SERVER_DIR = "_SERVER";
    private static final String OPTIONAL_DIR = "_OPTIONAL";
    /** A ServerPackCreator file that tells its start scripts which loader to install. */
    static final String VARIABLES_PATH = SERVER_DIR + "/variables.txt";

    private static final TomlMapper toml = new TomlMapper();
    private static final ObjectMapper json = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private final File packDir;
    private final File outputDir;
    @Getter private final ModFetcher modFetcher;
    @Getter private final LoaderFetcher loaderFetcher;

    private File srcDir;
    private PackwizIgnore ignore;
    private Result result;
    /** What wrote each file in src/, by where the file is installed, to catch two mods with one file name. */
    private final Map<String, String> writtenBy = new HashMap<String, String>();
    private final List<FeaturePattern> features = new ArrayList<FeaturePattern>();
    /** The mods that no source had. The run goes on without them, to list them all at the end. */
    private final List<ModFetcher.MissingFileException> missing = new ArrayList<ModFetcher.MissingFileException>();

    /** Where the published pack files have each object, by SHA-1. Mods that are in here are not downloaded. */
    @Setter private Map<String, PackedObject> publishedObjects = Collections.emptyMap();
    /** The SHA-1 of mods whose .pw.toml has another hash. */
    @Setter private KnownHashes hashes = new KnownHashes(null);
    private PublishedFiles published;

    /** For {@link #getProgress()}, which another thread asks. */
    private volatile int modCount;
    private volatile int modsDone;
    private volatile String currentMod;

    public PackwizMaterializer(@NonNull File packDir, @NonNull File outputDir, @NonNull File cacheDir) {
        this.packDir = packDir;
        this.outputDir = outputDir;
        this.modFetcher = createFetcher(cacheDir);
        this.loaderFetcher = new LoaderFetcher(cacheDir);
    }

    /** Get single mods, with the cache that a run uses. */
    public static ModFetcher createFetcher(@NonNull File cacheDir) {
        return new ModFetcher(new File(cacheDir, "files"));
    }

    /**
     * What a run did.
     */
    @Data
    public static class Result {
        private String gameVersion;
        private LoaderType loaderType;
        private String loaderVersion;
        private int bothCount;
        private int clientCount;
        private int serverCount;
        private int plainFileCount;
        private int optionalCount;
        /** How many mods got a placeholder because they are published. */
        private int publishedCount;
    }

    public Result materialize() throws IOException, InterruptedException {
        File packFile = new File(packDir, PackwizPack.FILENAME);
        if (!packFile.isFile()) {
            throw new IOException(packDir.getAbsolutePath() + " is not a packwiz pack: it has no " +
                    PackwizPack.FILENAME);
        }

        PackwizPack pack = toml.readValue(packFile, PackwizPack.class);
        String gameVersion = pack.getMinecraftVersion();
        if (Strings.isNullOrEmpty(gameVersion)) {
            throw new IOException(packFile + " has no Minecraft version under [versions]");
        }

        checkOutputDir();
        // A jar that an import left for later is not in git, and must not go missing without a word
        PackImporter.checkPending(packDir);

        srcDir = new File(outputDir, BuilderOptions.DEFAULT_SRC_DIRNAME);
        File loadersDir = new File(outputDir, BuilderOptions.DEFAULT_LOADERS_DIRNAME);
        deleteRecursively(srcDir);
        deleteRecursively(loadersDir);
        srcDir.mkdirs();
        loadersDir.mkdirs();

        ignore = PackwizIgnore.load(packDir);
        result = new Result();
        result.setGameVersion(gameVersion);
        writtenBy.clear();
        features.clear();
        missing.clear();
        published = new PublishedFiles();
        // From an earlier run into the same folder
        File publishedFile = new File(outputDir, PublishedFiles.FILENAME);
        if (publishedFile.exists() && !publishedFile.delete()) {
            throw new IOException("Could not delete " + publishedFile.getAbsolutePath());
        }

        modsDone = 0;
        modCount = countMods(packDir, "");
        log.info("Reading " + packDir.getAbsolutePath());
        try {
            walk(packDir, "");
        } finally {
            currentMod = null;
            hashes.save();
        }
        if (!missing.isEmpty()) {
            throw new MissingFilesException(new ArrayList<ModFetcher.MissingFileException>(missing), describeMissing(missing));
        }

        if (!published.isEmpty()) {
            published.write(outputDir);
        }

        LoaderType loaderType = pack.getLoaderType();
        if (loaderType != null) {
            File loader = loaderFetcher.fetch(loaderType, gameVersion, pack.getLoaderVersion());
            Files.copy(loader, new File(loadersDir, loader.getName()));
            result.setLoaderType(loaderType);
            result.setLoaderVersion(pack.getLoaderVersion());
            log.info("Mod loader: " + loader.getName());
        } else {
            log.warning(packFile + " names no mod loader under [versions], so the modpack will have none");
        }

        stampVariables(new File(srcDir, VARIABLES_PATH), gameVersion, loaderType, pack.getLoaderVersion());
        writeConfig(pack);

        log.info(String.format("Wrote %d file(s) to %s: %d for both sides, %d client-only and %d server-only " +
                        "from .pw.toml files (%d downloaded now, the rest were cached), and %d other file(s).",
                result.getBothCount() + result.getClientCount() + result.getServerCount() + result.getPlainFileCount(),
                srcDir.getAbsolutePath(), result.getBothCount(), result.getClientCount(), result.getServerCount(),
                modFetcher.getDownloadCount(), result.getPlainFileCount()));
        if (result.getPublishedCount() > 0) {
            log.info(result.getPublishedCount() + " of the mods are published already, so only a placeholder was " +
                    "written for them. This folder can be built, but not played.");
        }

        return result;
    }

    /**
     * The output's src/ and loaders/ folders are deleted first, so make sure they
     * can't be part of the pack.
     */
    private void checkOutputDir() throws IOException {
        String pack = packDir.getCanonicalPath();
        String output = outputDir.getCanonicalPath();
        if (pack.equals(output) || pack.startsWith(output + File.separator)) {
            throw new IOException("The output folder " + output + " holds the pack folder. Choose another one, " +
                    "as its src and loaders folders are replaced.");
        }
    }

    @Override
    public double getProgress() {
        return modCount > 0 ? Math.min(1, modsDone / (double) modCount) : -1;
    }

    @Override
    public String getStatus() {
        String mod = currentMod;
        return mod != null ? "Getting mod " + Math.min(modsDone + 1, modCount) + " of " + modCount + ": " + mod
                : "Preparing the files of the pack...";
    }

    private int countMods(File dir, String basePath) throws IOException {
        int count = 0;
        File[] files = dir.listFiles();
        if (files == null) return 0;
        for (File file : files) {
            String path = basePath + file.getName();
            if (file.isDirectory()) {
                if (!file.getCanonicalPath().equals(outputDir.getCanonicalPath()) && !ignore.isIgnored(path, true)) {
                    count += countMods(file, path + "/");
                }
            } else if (file.getName().endsWith(PackwizMod.FILE_SUFFIX) && !ignore.isIgnored(path, false)) {
                count++;
            }
        }
        return count;
    }

    private void walk(File dir, String basePath) throws IOException, InterruptedException {
        File[] files = dir.listFiles();
        if (files == null) return;

        Arrays.sort(files, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());
            }
        });

        for (File file : files) {
            String path = basePath + file.getName();
            if (Thread.interrupted()) throw new InterruptedException();

            if (file.isDirectory()) {
                // The output folder may be inside the pack folder, such as build/
                if (file.getCanonicalPath().equals(outputDir.getCanonicalPath())) continue;
                if (ignore.isIgnored(path, true)) continue;
                walk(file, path + "/");
            } else if (!ignore.isIgnored(path, false)) {
                if (file.getName().endsWith(PackwizMod.FILE_SUFFIX)) {
                    currentMod = file.getName().substring(0, file.getName().length() - PackwizMod.FILE_SUFFIX.length());
                    addMod(file, basePath, path);
                    modsDone++;
                } else {
                    write(file, path, path);
                    result.setPlainFileCount(result.getPlainFileCount() + 1);
                }
            }
        }
    }

    private void addMod(File file, String basePath, String path) throws IOException, InterruptedException {
        PackwizMod mod;
        try {
            mod = toml.readValue(file, PackwizMod.class);
        } catch (IOException e) {
            throw new IOException("Could not read " + path + ": " + e.getMessage(), e);
        }

        String filename = mod.getFilename();
        if (Strings.isNullOrEmpty(filename)) {
            throw new IOException(path + " has no filename");
        }
        filename = filename.replace('\\', '/');
        if (filename.startsWith("/") || filename.contains(":") || ("/" + filename + "/").contains("/../")) {
            throw new IOException(path + " has a filename that leaves its folder: " + filename);
        }

        String side = mod.getSide();
        if (!PackwizMod.SIDE_BOTH.equals(side) && !PackwizMod.SIDE_CLIENT.equals(side)
                && !PackwizMod.SIDE_SERVER.equals(side)) {
            throw new IOException(path + " has the side '" + side + "'. It must be both, client or server.");
        }

        // A .pw.toml that is already in a _CLIENT or _SERVER folder stays there, whatever its side says
        String sideDir = "";
        if (hasSegment(basePath, CLIENT_DIR)) {
            side = PackwizMod.SIDE_CLIENT;
        } else if (hasSegment(basePath, SERVER_DIR)) {
            side = PackwizMod.SIDE_SERVER;
        } else if (PackwizMod.SIDE_CLIENT.equals(side)) {
            sideDir = CLIENT_DIR + "/";
        } else if (PackwizMod.SIDE_SERVER.equals(side)) {
            sideDir = SERVER_DIR + "/";
        }

        String sha1 = hashes.findSha1(mod);
        PackedObject object = sha1 != null ? publishedObjects.get(sha1) : null;
        File downloaded = null;
        try {
            if (object == null) {
                downloaded = modFetcher.fetch(mod, path);
                hashes.add(mod, downloaded);
            }
        } catch (ModFetcher.MissingFileException e) {
            // Every other mod is still downloaded, so that one run finds all the mods that need a person
            log.warning(e.getMessage());
            missing.add(e);
            return;
        }

        if (PackwizMod.SIDE_CLIENT.equals(side)) {
            result.setClientCount(result.getClientCount() + 1);
        } else if (PackwizMod.SIDE_SERVER.equals(side)) {
            result.setServerCount(result.getServerCount() + 1);
        } else {
            result.setBothCount(result.getBothCount() + 1);
        }
        String target = basePath + sideDir + filename;
        write(downloaded, target, path);
        if (object != null) {
            published.add(target, sha1, object);
            result.setPublishedCount(result.getPublishedCount() + 1);
        }

        if (mod.isOptional()) {
            features.add(createFeature(mod, installPath(target)));
            result.setOptionalCount(result.getOptionalCount() + 1);
        }
    }

    /** The list of every mod that has to be downloaded by hand, and what to do with each. */
    static String describeMissing(List<ModFetcher.MissingFileException> missing) {
        StringBuilder text = new StringBuilder();
        text.append(missing.size()).append(" mod(s) could not be downloaded by a program, so the pack was not ")
                .append("built. Download each one by hand and upload it to the vendored files at the path given ")
                .append("(in the modpack repository: python3 scripts/packs.py vendor <the jar> <that path>), ")
                .append("or select it in the Mods window of Creator Tools and press Upload:\n");
        int number = 0;
        for (ModFetcher.MissingFileException e : missing) {
            text.append("\n  ").append(++number).append(". ").append(e.getFilename())
                    .append("   (").append(e.getSource()).append(")\n");
            if (e.getPage() != null) {
                text.append("     Download from: ").append(e.getPage()).append("\n");
            }
            text.append("     Upload as:     ").append(e.getVendorPath()).append("\n");
            for (String problem : e.getProblems()) {
                text.append("     - ").append(problem).append("\n");
            }
        }
        return text.toString();
    }

    /**
     * Copy a file into src/.
     *
     * @param file the file, or null to write an empty placeholder
     * @param target the path in src/
     * @param source the pack file this comes from, for messages
     */
    private void write(File file, String target, String source) throws IOException {
        // Two files may not be installed to the same place on the same side
        String installed = installPath(target).toLowerCase();
        List<String> keys = new ArrayList<String>();
        if (!hasSegment(target, SERVER_DIR)) keys.add("client:" + installed);
        if (!hasSegment(target, CLIENT_DIR)) keys.add("server:" + installed);
        for (String key : keys) {
            String other = writtenBy.put(key, source);
            if (other != null && !other.equals(source)) {
                throw new IOException(source + " and " + other + " both install " + installPath(target) +
                        ". Remove one of them.");
            }
        }

        File dest = new File(srcDir, target);
        dest.getParentFile().mkdirs();
        if (file != null) {
            Files.copy(file, dest);
        } else {
            Files.write(new byte[0], dest);
        }
    }

    private static boolean hasSegment(String path, String segment) {
        return ("/" + path).contains("/" + segment + "/");
    }

    /** Where a file in src/ ends up in an instance: without the folders that only sort files by side. */
    static String installPath(String target) {
        StringBuilder path = new StringBuilder();
        for (String part : target.split("/")) {
            if (part.equals(CLIENT_DIR) || part.equals(SERVER_DIR) || part.equals(OPTIONAL_DIR)) continue;
            if (path.length() > 0) path.append('/');
            path.append(part);
        }
        return path.toString();
    }

    /** An optional mod becomes a feature that players can turn on or off in the launcher. */
    private static FeaturePattern createFeature(PackwizMod mod, String installPath) {
        PackwizMod.Option option = mod.getOption();

        Feature feature = new Feature();
        feature.setName(!Strings.isNullOrEmpty(mod.getName()) ? mod.getName() : mod.getFilename());
        feature.setDescription(Strings.nullToEmpty(option.getDescription()));
        feature.setSelected(option.isSelectedByDefault());

        FnPatternList files = new FnPatternList();
        files.setInclude(Lists.newArrayList(escapePattern(installPath)));

        FeaturePattern pattern = new FeaturePattern();
        pattern.setFeature(feature);
        pattern.setFilePatterns(files);
        return pattern;
    }

    /** Make a path match only itself as a file pattern. */
    static String escapePattern(String path) {
        return path.replaceAll("([\\\\*?\\[\\]])", "\\\\$1");
    }

    /**
     * Read the settings of a packwiz pack: its modpack.json, with the game version of its
     * pack.toml, and the name of the pack where modpack.json has none.
     *
     * @param packDir the folder with pack.toml
     * @return the settings, without the features that optional mods become
     */
    public static BuilderConfig readConfig(@NonNull File packDir) throws IOException {
        PackwizPack pack = toml.readValue(new File(packDir, PackwizPack.FILENAME), PackwizPack.class);
        return readConfig(packDir, pack);
    }

    private static BuilderConfig readConfig(File packDir, PackwizPack pack) throws IOException {
        File source = new File(packDir, BuilderOptions.DEFAULT_CONFIG_FILENAME);
        String gameVersion = pack.getMinecraftVersion();
        BuilderConfig config;

        if (source.isFile()) {
            config = json.readValue(source, BuilderConfig.class);
        } else {
            config = new BuilderConfig();
            FnPatternList userFiles = new FnPatternList();
            userFiles.setInclude(Lists.newArrayList("options.txt", "optionsshaders.txt"));
            config.setUserFiles(userFiles);
        }

        String name = !Strings.isNullOrEmpty(pack.getName()) ? pack.getName() : packDir.getName();
        if (Strings.isNullOrEmpty(config.getName())) config.setName(name);
        if (Strings.isNullOrEmpty(config.getTitle())) config.setTitle(name);

        if (!Strings.isNullOrEmpty(config.getGameVersion()) && !config.getGameVersion().equals(gameVersion)) {
            log.warning(source.getName() + " says the game version is " + config.getGameVersion() + ", but " +
                    PackwizPack.FILENAME + " says " + gameVersion + ". Using " + gameVersion + ".");
        }
        config.setGameVersion(gameVersion);
        return config;
    }

    /**
     * Write modpack.json: the pack's own settings, with the game version and the
     * optional mods of the packwiz pack.
     */
    private void writeConfig(PackwizPack pack) throws IOException {
        BuilderConfig config = readConfig(packDir, pack);

        // Feature names are unique: an optional mod named like an existing feature joins it
        for (FeaturePattern added : features) {
            FeaturePattern existing = null;
            for (FeaturePattern candidate : config.getFeatures()) {
                if (candidate.getFeature() != null &&
                        added.getFeature().getName().equals(candidate.getFeature().getName())) {
                    existing = candidate;
                    break;
                }
            }

            if (existing == null) {
                config.getFeatures().add(added);
            } else {
                if (existing.getFilePatterns() == null) existing.setFilePatterns(new FnPatternList());
                existing.getFilePatterns().getInclude().addAll(added.getFilePatterns().getInclude());
            }
        }

        Persistence.write(new File(outputDir, BuilderOptions.DEFAULT_CONFIG_FILENAME), config,
                Persistence.L2F_LIST_PRETTY_PRINTER);
    }

    /**
     * If the pack has a ServerPackCreator variables.txt for its server, set the
     * versions in it to those of the pack, so they are only kept in pack.toml.
     */
    private void stampVariables(File file, String gameVersion, LoaderType loaderType, String loaderVersion)
            throws IOException {
        if (!file.isFile()) return;

        String content = Files.toString(file, Charsets.UTF_8);
        String stamped = setVariable(content, "MINECRAFT_VERSION", gameVersion);
        if (loaderType != null) {
            stamped = setVariable(stamped, "MODLOADER", loaderType.getServerPackCreatorName());
            stamped = setVariable(stamped, "MODLOADER_VERSION", loaderVersion);
        }

        if (!stamped.equals(content)) {
            Files.write(stamped, file, Charsets.UTF_8);
            log.info("Set the game and loader versions in " + VARIABLES_PATH);
        }
    }

    /** Change the value of a KEY=value line, keeping the quotes if the value had them. */
    static String setVariable(String content, String key, String value) {
        Matcher matcher = Pattern.compile("(?m)^([ \\t]*" + Pattern.quote(key) + "=)(\"?)[^\"\\r\\n]*(\"?)[ \\t]*$")
                .matcher(content);
        return matcher.replaceAll("$1$2" + Matcher.quoteReplacement(value) + "$3");
    }

    private static void deleteRecursively(File file) throws IOException {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        if (file.exists() && !file.delete()) {
            throw new IOException("Could not delete " + file.getAbsolutePath());
        }
    }

    public static void main(String[] args) throws InterruptedException {
        SimpleLogFormatter.configureGlobalLogger();

        MaterializeOptions options = new MaterializeOptions();
        JCommander commander = new JCommander(options);
        commander.setProgramName("PackwizMaterializer");
        try {
            commander.parse(args);
        } catch (ParameterException e) {
            commander.usage();
            System.err.println("error: " + e.getMessage());
            System.exit(1);
            return;
        }
        if (options.isHelp()) {
            commander.usage();
            return;
        }

        PackwizMaterializer materializer = new PackwizMaterializer(
                options.getPackDir(), options.getOutputDir(), options.getCacheDir());
        materializer.getModFetcher().setVendorUrl(Strings.emptyToNull(options.getVendorUrl()));

        try {
            if (options.getPublishedDir() != null) {
                materializer.setPublishedObjects(PublishedFiles.readManifests(options.getPublishedDir()));
            }
            if (options.getHashesFile() != null) {
                materializer.setHashes(KnownHashes.load(options.getHashesFile()));
            }
            materializer.materialize();
        } catch (IOException e) {
            System.err.println("error: " + e.getMessage());
            System.exit(1);
        }
    }

}
