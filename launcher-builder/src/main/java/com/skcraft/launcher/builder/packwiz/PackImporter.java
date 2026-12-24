/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import com.beust.jcommander.JCommander;
import com.beust.jcommander.ParameterException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.toml.TomlMapper;
import com.google.common.base.Charsets;
import com.google.common.base.Strings;
import com.google.common.collect.ImmutableSet;
import com.google.common.hash.Hashing;
import com.google.common.io.Files;
import com.skcraft.launcher.util.HttpRequest;
import com.skcraft.launcher.util.SimpleLogFormatter;
import lombok.Data;
import lombok.Getter;
import lombok.NonNull;
import lombok.Setter;
import lombok.extern.java.Log;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import static com.skcraft.launcher.builder.packwiz.PackwizMod.SIDE_BOTH;
import static com.skcraft.launcher.builder.packwiz.PackwizMod.SIDE_CLIENT;
import static com.skcraft.launcher.builder.packwiz.PackwizMod.SIDE_SERVER;

/**
 * Turns a modpack that is a folder of jars into a packwiz pack, which has a small
 * {@code .pw.toml} file in place of each jar. It is used once per modpack.
 *
 * <p>The input is a modpack folder of this launcher ({@code modpack.json} and
 * {@code src}) or the folder of a client instance. Which mods are for one side only
 * comes from the {@code _CLIENT} and {@code _SERVER} folders, from the server pack
 * that ServerPackCreator made of the instance, or from a
 * {@code serverpackcreator.conf}.</p>
 *
 * <p>Each jar is looked up on Modrinth by its hash. A jar that Modrinth doesn't
 * know is copied as it is, to be found by {@code packwiz curseforge detect} or
 * uploaded to the vendored files. Those jars are listed in
 * {@value #PENDING_FILENAME} with their sides, for two reasons: that command
 * forgets sides, which {@link #applySides(File)} puts back, and a jar is not stored
 * in git, so {@link #checkPending(File)} lets no pack be built that lost one.</p>
 */
@Log
public class PackImporter {

    public static final String MODRINTH_API_URL = "https://api.modrinth.com";
    /** Lists the jars that Modrinth didn't know, with their sides, until each one has a .pw.toml. */
    public static final String PENDING_FILENAME = "import-pending.json";

    private static final String CLIENT_DIR = "_CLIENT";
    private static final String SERVER_DIR = "_SERVER";
    private static final int LOOKUP_BATCH = 100;
    private static final long LARGE_FILE = 1024 * 1024;

    /** Folders of a client instance that belong to the player or the launcher, not to the modpack. */
    private static final Set<String> INSTANCE_DIRS = ImmutableSet.of(
            "saves", "logs", "crash-reports", "screenshots", "libraries", "versions", "backups", "local",
            "downloads", "server-resource-packs", "natives", "bin", "cache", "assets");
    private static final Set<String> INSTANCE_FILES = ImmutableSet.of(
            "usercache.json", "usernamecache.json", "launcher_profiles.json", "launcher_accounts.json",
            "manifest.json", "modlist.html", "minecraftinstance.json", "modrinth.index.json", "instance.cfg",
            "mmc-pack.json", "serverpackcreator.conf", "realms_persistence.json", "command_history.txt",
            "servers.dat_old");
    /** Files of a ServerPackCreator server pack that start the server. */
    private static final Pattern SERVER_PACK_FILES = Pattern.compile(
            "(?i)start\\.(sh|bat|ps1)|install_java\\.(sh|bat|ps1)|variables\\.txt|server\\.properties|" +
                    "server-icon\\.png|user_jvm_args\\.txt");
    private static final Pattern SECRET = Pattern.compile(
            "(?m)^\\s*(rcon\\.password|management-server-secret)\\s*=\\s*\\S+");

    private final ObjectMapper json = new ObjectMapper();
    private final File inputDir;
    private final File outputDir;

    /** The unzipped server pack that ServerPackCreator made of the input, or null. */
    @Getter @Setter private File serverPackDir;
    /** A serverpackcreator.conf, or null to use the one in the input folder if there is one. */
    @Getter @Setter private File spcConfig;
    /** Whether a mod is made client-only or server-only on Modrinth's word. */
    @Getter @Setter private boolean modrinthSides;
    @Getter @Setter private String name;
    @Getter @Setter private String version = "1.0.0";
    @Getter @Setter private String gameVersion;
    @Getter @Setter private LoaderType loaderType;
    @Getter @Setter private String loaderVersion;
    @Getter @Setter private String modrinthApiUrl = MODRINTH_API_URL;

    private Result result;
    private final List<Candidate> candidates = new ArrayList<Candidate>();

    public PackImporter(@NonNull File inputDir, @NonNull File outputDir) {
        this.inputDir = inputDir;
        this.outputDir = outputDir;
    }

    /**
     * What an import did.
     */
    @Data
    public static class Result {
        private String name;
        private String gameVersion;
        private LoaderType loaderType;
        private String loaderVersion;
        /** The .pw.toml files that were written, with the side of each. */
        private Map<String, String> resolved = new TreeMap<String, String>();
        /** The files that Modrinth doesn't know and were copied as they are, with the side of each. */
        private Map<String, String> unresolved = new TreeMap<String, String>();
        /** The names of the files that only players get. */
        private Set<String> clientOnly = new TreeSet<String>();
        /** The names of the files that only the server gets. */
        private Set<String> serverOnly = new TreeSet<String>();
        /** Files for both sides that Modrinth says don't work on the server. */
        private Set<String> modrinthClientOnly = new TreeSet<String>();
        /** Files for both sides that Modrinth says don't work on the client. */
        private Set<String> modrinthServerOnly = new TreeSet<String>();
        /** How many other files, such as configs, were copied. */
        private int copiedCount;
        /** What was left out of the input folder. */
        private Set<String> skipped = new TreeSet<String>();
        /** Copied files that are large for a git repository. */
        private Set<String> largeFiles = new TreeSet<String>();
        private List<String> warnings = new ArrayList<String>();
    }

    /** A file that may have a page on a mod site. */
    private static class Candidate {
        File file;
        /** The folder in the pack, without a side folder. */
        String dir;
        String name;
        String side;
        String sha1;
    }

    public Result run() throws IOException, InterruptedException {
        result = new Result();
        candidates.clear();

        if (!inputDir.isDirectory()) {
            throw new IOException(inputDir.getAbsolutePath() + " is not a folder");
        }
        checkOutputDir();

        boolean launcherPack = new File(inputDir, "modpack.json").isFile() && new File(inputDir, "src").isDirectory();
        if (!launcherPack && !new File(inputDir, "mods").isDirectory()) {
            if (new File(inputDir, "overrides").isDirectory() || new File(inputDir, "manifest.json").isFile()
                    || new File(inputDir, "modrinth.index.json").isFile()) {
                throw new IOException(inputDir.getAbsolutePath() + " is an exported modpack, which lists its mods " +
                        "instead of holding them. Import a CurseForge export with 'packwiz curseforge import', " +
                        "or install the modpack with a launcher and import its instance folder.");
            }
            throw new IOException(inputDir.getAbsolutePath() + " has no mods folder, and is not a modpack folder " +
                    "of this launcher either (modpack.json and src)");
        }

        File configFile = spcConfig != null ? spcConfig : new File(inputDir, "serverpackcreator.conf");
        SpcConfig spc = null;
        if (configFile.isFile()) {
            spc = new SpcConfig(Files.toString(configFile, Charsets.UTF_8));
        } else if (spcConfig != null) {
            throw new IOException(spcConfig.getAbsolutePath() + " is not a file");
        }

        Set<String> serverMods = null;
        if (serverPackDir != null) {
            File modsDir = new File(serverPackDir, "mods");
            if (!modsDir.isDirectory()) {
                throw new IOException(serverPackDir.getAbsolutePath() + " has no mods folder, so it is not a server pack");
            }
            serverMods = new HashSet<String>();
            for (File file : sorted(modsDir.listFiles())) {
                if (file.isFile()) serverMods.add(file.getName());
            }
        }

        detectVersions(launcherPack, spc);
        result.setGameVersion(gameVersion);
        result.setLoaderType(loaderType);
        result.setLoaderVersion(loaderVersion);

        outputDir.mkdirs();
        walk(launcherPack ? new File(inputDir, "src") : inputDir, "", launcherPack, spc, serverMods);
        if (serverPackDir != null) {
            addServerPack();
        }

        Map<String, JsonNode> versions = new HashMap<String, JsonNode>();
        Map<String, JsonNode> projects = new HashMap<String, JsonNode>();
        lookUp(versions, projects);

        writeMods(versions, projects);
        writePack(launcherPack);
        return result;
    }

    private void checkOutputDir() throws IOException {
        String[] existing = outputDir.list();
        if (outputDir.exists() && (existing == null || existing.length > 0)) {
            throw new IOException(outputDir.getAbsolutePath() + " is not an empty folder. Import to a new folder.");
        }

        String input = inputDir.getCanonicalPath() + File.separator;
        String output = outputDir.getCanonicalPath() + File.separator;
        if (output.startsWith(input) || input.startsWith(output)) {
            throw new IOException("The new pack folder can't be inside the folder that is imported, or hold it");
        }
    }

    // ------------------------------------------------------------------------
    // Versions
    // ------------------------------------------------------------------------

    private void detectVersions(boolean launcherPack, SpcConfig spc) throws IOException {
        if (launcherPack) {
            JsonNode config = json.readTree(new File(inputDir, "modpack.json"));
            fillGame(config.path("gameVersion").asText(null));
            if (name == null) {
                name = Strings.emptyToNull(config.path("title").asText(""));
            }
            if (name == null) {
                name = Strings.emptyToNull(config.path("name").asText(""));
            }
            File[] loaders = new File(inputDir, "loaders").listFiles();
            if (loaders != null) {
                for (File loader : sorted(loaders)) {
                    fillLoaderFromJar(loader.getName());
                }
            }
        }

        if (spc != null) {
            fillGame(spc.get("minecraftVersion"));
            fillLoader(LoaderType.fromName(spc.get("modLoader")), spc.get("modLoaderVersion"));
        }

        if (serverPackDir != null) {
            File variables = new File(serverPackDir, "variables.txt");
            if (variables.isFile()) {
                String text = Files.toString(variables, Charsets.UTF_8);
                fillGame(variable(text, "MINECRAFT_VERSION"));
                fillLoader(LoaderType.fromName(variable(text, "MODLOADER")), variable(text, "MODLOADER_VERSION"));
            }
        }

        if (!launcherPack) {
            readInstanceFiles(inputDir);
            // MultiMC and Prism keep the game folder inside the instance folder
            File parent = inputDir.getAbsoluteFile().getParentFile();
            if (parent != null) {
                readInstanceFiles(parent);
            }
        }

        if (name == null) {
            name = inputDir.getAbsoluteFile().getName();
        }
        result.setName(name);

        List<String> missing = new ArrayList<String>();
        if (gameVersion == null) missing.add("--mc-version");
        if (loaderType == null) missing.add("--loader");
        if (loaderVersion == null) missing.add("--loader-version");
        if (!missing.isEmpty()) {
            throw new IOException("The input doesn't say which Minecraft or mod loader version it is for. " +
                    "Give it with " + missing);
        }
    }

    /** Read the files that launchers keep in an instance folder to describe it. */
    private void readInstanceFiles(File dir) throws IOException {
        // A CurseForge profile, or what is left of its export
        JsonNode manifest = readJson(new File(dir, "manifest.json"));
        fillGame(manifest.path("minecraft").path("version").asText(null));
        for (JsonNode loader : manifest.path("minecraft").path("modLoaders")) {
            fillLoaderFromId(loader.path("id").asText(""));
        }

        JsonNode instance = readJson(new File(dir, "minecraftinstance.json"));
        fillGame(instance.path("baseModLoader").path("minecraftVersion").asText(null));
        fillGame(instance.path("gameVersion").asText(null));
        fillLoaderFromId(instance.path("baseModLoader").path("name").asText(""));

        JsonNode modrinth = readJson(new File(dir, "modrinth.index.json")).path("dependencies");
        fillGame(modrinth.path("minecraft").asText(null));
        fillLoader(LoaderType.FORGE, modrinth.path("forge").asText(null));
        fillLoader(LoaderType.NEOFORGE, modrinth.path("neoforge").asText(null));
        fillLoader(LoaderType.FABRIC, modrinth.path("fabric-loader").asText(null));
        fillLoader(LoaderType.QUILT, modrinth.path("quilt-loader").asText(null));

        // MultiMC and Prism
        for (JsonNode component : readJson(new File(dir, "mmc-pack.json")).path("components")) {
            String uid = component.path("uid").asText("");
            String componentVersion = component.path("version").asText(null);
            if (uid.equals("net.minecraft")) fillGame(componentVersion);
            if (uid.equals("net.minecraftforge")) fillLoader(LoaderType.FORGE, componentVersion);
            if (uid.equals("net.neoforged")) fillLoader(LoaderType.NEOFORGE, componentVersion);
            if (uid.equals("net.fabricmc.fabric-loader")) fillLoader(LoaderType.FABRIC, componentVersion);
            if (uid.equals("org.quiltmc.quilt-loader")) fillLoader(LoaderType.QUILT, componentVersion);
        }
    }

    private JsonNode readJson(File file) {
        if (file.isFile()) {
            try {
                return json.readTree(file);
            } catch (IOException e) {
                log.warning("Could not read " + file.getAbsolutePath() + ": " + e.getMessage());
            }
        }
        return json.createObjectNode();
    }

    private void fillGame(String value) {
        if (gameVersion == null && !Strings.isNullOrEmpty(value)) {
            gameVersion = value.trim();
        }
    }

    private void fillLoader(LoaderType type, String value) {
        if (type == null || Strings.isNullOrEmpty(value)) return;

        if (loaderType == null) {
            loaderType = type;
        }
        if (loaderType == type && loaderVersion == null) {
            loaderVersion = value.trim();
        }
    }

    /** Read a loader as launchers name it, such as "forge-47.2.0". */
    private void fillLoaderFromId(String id) {
        int dash = id.indexOf('-');
        if (dash > 0) {
            fillLoader(LoaderType.fromName(id.substring(0, dash)), id.substring(dash + 1));
        }
    }

    /** Read a loader from the name of the jar in the loaders folder of a modpack of this launcher. */
    private void fillLoaderFromJar(String filename) {
        Matcher forge = Pattern.compile("(?i)forge-([\\d.]+)-(.+?)(-installer)?\\.jar").matcher(filename);
        Matcher other = Pattern.compile("(?i)(neoforge|fabric-loader|quilt-loader)-(.+?)(-installer)?\\.jar")
                .matcher(filename);

        if (other.matches()) {
            fillLoader(LoaderType.fromName(other.group(1).toLowerCase().replace("-loader", "")), other.group(2));
        } else if (forge.matches()) {
            String loader = forge.group(2);
            // Old Forge versions name the Minecraft version twice
            if (loader.endsWith("-" + forge.group(1))) {
                loader = loader.substring(0, loader.length() - forge.group(1).length() - 1);
            }
            fillLoader(LoaderType.FORGE, loader);
        }
    }

    static String variable(String text, String key) {
        Matcher m = Pattern.compile("(?m)^\\s*" + Pattern.quote(key) + "\\s*=\\s*\"?([^\"\\r\\n]*?)\"?\\s*$")
                .matcher(text);
        return m.find() ? Strings.emptyToNull(m.group(1).trim()) : null;
    }

    // ------------------------------------------------------------------------
    // Files
    // ------------------------------------------------------------------------

    private void walk(File dir, String basePath, boolean launcherPack, SpcConfig spc, Set<String> serverMods)
            throws IOException {
        for (File file : sorted(dir.listFiles())) {
            String filename = file.getName();
            String path = basePath.isEmpty() ? filename : basePath + "/" + filename;
            boolean top = basePath.isEmpty();

            if (file.isDirectory()) {
                boolean instanceDir = !launcherPack && top && INSTANCE_DIRS.contains(filename.toLowerCase());
                if (filename.startsWith(".") || instanceDir) {
                    result.getSkipped().add(path + "/");
                    continue;
                }
                walk(file, path, launcherPack, spc, serverMods);
            } else {
                boolean instanceFile = !launcherPack && top && (INSTANCE_FILES.contains(filename.toLowerCase())
                        || filename.toLowerCase().endsWith(".log") || filename.startsWith("hs_err_pid"));
                if ((top && filename.startsWith(".")) || instanceFile) {
                    result.getSkipped().add(path);
                    continue;
                }
                add(file, path, spc, serverMods);
            }
        }
    }

    private void add(File file, String path, SpcConfig spc, Set<String> serverMods) throws IOException {
        // The folders the file is in, of which a side folder gives the side
        String side = SIDE_BOTH;
        List<String> folders = new ArrayList<String>(Arrays.asList(path.split("/")));
        folders.remove(folders.size() - 1);
        for (Iterator<String> it = folders.iterator(); it.hasNext() && side.equals(SIDE_BOTH); ) {
            String folder = it.next();
            if (folder.equals(CLIENT_DIR) || folder.equals(SERVER_DIR)) {
                side = folder.equals(CLIENT_DIR) ? SIDE_CLIENT : SIDE_SERVER;
                it.remove();
            }
        }
        String filename = file.getName();
        String dir = join(folders);

        String lower = filename.toLowerCase();
        boolean lookedUp = lower.endsWith(".jar") || (lower.endsWith(".zip")
                && (dir.equals("resourcepacks") || dir.equals("shaderpacks")));
        if (!lookedUp) {
            copy(file, new File(outputDir, path));
            result.setCopiedCount(result.getCopiedCount() + 1);
            if (file.length() > LARGE_FILE) {
                result.getLargeFiles().add(path);
            }
            return;
        }

        // ServerPackCreator only ever leaves out mods that are right in the mods folder
        if (side.equals(SIDE_BOTH) && dir.equals("mods") && lower.endsWith(".jar")) {
            if (serverMods != null) {
                if (!serverMods.contains(filename)) side = SIDE_CLIENT;
            } else if (spc != null && spc.isClientMod(filename)) {
                side = SIDE_CLIENT;
            }
        }

        Candidate candidate = new Candidate();
        candidate.file = file;
        candidate.dir = dir;
        candidate.name = filename;
        candidate.side = side;
        candidates.add(candidate);
    }

    /** Add what only the server pack has: its own mods, and the files that start the server. */
    private void addServerPack() throws IOException {
        Set<String> known = new HashSet<String>();
        for (Candidate candidate : candidates) {
            if (candidate.dir.equals("mods")) known.add(candidate.name);
        }

        for (File file : sorted(new File(serverPackDir, "mods").listFiles())) {
            if (file.isFile() && file.getName().toLowerCase().endsWith(".jar") && !known.contains(file.getName())) {
                Candidate candidate = new Candidate();
                candidate.file = file;
                candidate.dir = "mods";
                candidate.name = file.getName();
                candidate.side = SIDE_SERVER;
                candidates.add(candidate);
            }
        }

        for (File file : sorted(serverPackDir.listFiles())) {
            if (!file.isFile() || !SERVER_PACK_FILES.matcher(file.getName()).matches()) continue;

            if (file.getName().equalsIgnoreCase("server.properties")
                    && SECRET.matcher(Files.toString(file, Charsets.ISO_8859_1)).find()) {
                result.getWarnings().add("server.properties of the server pack was not imported because it " +
                        "has a password in it. Everything in a pack can be downloaded by anyone, so that file " +
                        "has to stay on the server.");
                continue;
            }

            File dest = new File(outputDir, SERVER_DIR + "/" + file.getName());
            if (!dest.exists()) {
                copy(file, dest);
                result.setCopiedCount(result.getCopiedCount() + 1);
            }
        }
    }

    // ------------------------------------------------------------------------
    // Modrinth
    // ------------------------------------------------------------------------

    /**
     * Ask Modrinth which of the files it has.
     *
     * @param versions filled with the Modrinth version of each file it knows, by the file's SHA-1
     * @param projects filled with the Modrinth projects of those versions, by ID
     */
    private void lookUp(Map<String, JsonNode> versions, Map<String, JsonNode> projects)
            throws IOException, InterruptedException {
        List<String> hashes = new ArrayList<String>();
        for (Candidate candidate : candidates) {
            candidate.sha1 = Files.hash(candidate.file, Hashing.sha1()).toString();
            if (!hashes.contains(candidate.sha1)) hashes.add(candidate.sha1);
        }
        if (hashes.isEmpty()) return;

        String api = modrinthApiUrl + (modrinthApiUrl.endsWith("/") ? "" : "/");
        log.info("Asking Modrinth about " + hashes.size() + " file(s)...");

        try {
            for (int i = 0; i < hashes.size(); i += LOOKUP_BATCH) {
                Map<String, Object> body = new LinkedHashMap<String, Object>();
                body.put("hashes", hashes.subList(i, Math.min(hashes.size(), i + LOOKUP_BATCH)));
                body.put("algorithm", "sha1");

                JsonNode response = HttpRequest.post(new URL(api + "v2/version_files"))
                        .bodyJson(body)
                        .execute()
                        .expectResponseCode(200)
                        .returnContent()
                        .asJson(JsonNode.class);

                Iterator<Map.Entry<String, JsonNode>> it = response.fields();
                while (it.hasNext()) {
                    Map.Entry<String, JsonNode> entry = it.next();
                    versions.put(entry.getKey().toLowerCase(), entry.getValue());
                }
            }

            List<String> ids = new ArrayList<String>();
            for (JsonNode version : versions.values()) {
                String id = version.path("project_id").asText("");
                if (!id.isEmpty() && !ids.contains(id)) ids.add(id);
            }
            for (int i = 0; i < ids.size(); i += LOOKUP_BATCH) {
                String batch = json.writeValueAsString(ids.subList(i, Math.min(ids.size(), i + LOOKUP_BATCH)));
                JsonNode response = HttpRequest.get(new URL(api + "v2/projects?ids=" + URLEncoder.encode(batch, "UTF-8")))
                        .execute()
                        .expectResponseCode(200)
                        .returnContent()
                        .asJson(JsonNode.class);

                for (JsonNode project : response) {
                    projects.put(project.path("id").asText(), project);
                }
            }
        } catch (IOException e) {
            throw new IOException("Could not ask Modrinth about the mods (" + api + "): " + e.getMessage(), e);
        }
    }

    private void writeMods(Map<String, JsonNode> versions, Map<String, JsonNode> projects) throws IOException {
        ArrayNode pending = json.createArrayNode();

        for (Candidate candidate : candidates) {
            JsonNode version = versions.get(candidate.sha1);
            String url = version != null ? findUrl(version, candidate.sha1) : null;
            String side = candidate.side;

            if (url != null) {
                JsonNode project = projects.get(version.path("project_id").asText());
                if (project == null) project = json.createObjectNode();

                // What Modrinth says about sides is the mod author's word, and is often not filled in right
                if (side.equals(SIDE_BOTH)) {
                    String hint = "unsupported".equals(project.path("server_side").asText()) ? SIDE_CLIENT
                            : "unsupported".equals(project.path("client_side").asText()) ? SIDE_SERVER : null;
                    if (hint != null && modrinthSides) {
                        side = hint;
                    } else if (hint != null) {
                        (hint.equals(SIDE_CLIENT) ? result.getModrinthClientOnly() : result.getModrinthServerOnly())
                                .add(candidate.name);
                    }
                }

                String title = project.path("title").asText("");
                if (title.isEmpty()) title = Files.getNameWithoutExtension(candidate.name);
                String slug = project.path("slug").asText("");
                if (slug.isEmpty()) slug = slugify(title);

                String path = (candidate.dir.isEmpty() ? "" : candidate.dir + "/") + slug;
                for (int n = 2; result.getResolved().containsKey(path + PackwizMod.FILE_SUFFIX); n++) {
                    path = (candidate.dir.isEmpty() ? "" : candidate.dir + "/") + slug + "-" + n;
                }
                path += PackwizMod.FILE_SUFFIX;

                StringBuilder toml = new StringBuilder();
                toml.append("name = ").append(quote(title)).append("\n");
                toml.append("filename = ").append(quote(candidate.name)).append("\n");
                toml.append("side = ").append(quote(side)).append("\n\n");
                toml.append("[download]\n");
                toml.append("url = ").append(quote(url)).append("\n");
                toml.append("hash-format = \"sha512\"\n");
                toml.append("hash = ").append(quote(Files.hash(candidate.file, Hashing.sha512()).toString())).append("\n\n");
                toml.append("[update]\n[update.modrinth]\n");
                toml.append("mod-id = ").append(quote(version.path("project_id").asText())).append("\n");
                toml.append("version = ").append(quote(version.path("id").asText())).append("\n");

                write(new File(outputDir, path), toml.toString());
                result.getResolved().put(path, side);
            } else {
                // A file for one side goes in that side's folder, where it also is for one side without a .pw.toml
                String path = (candidate.dir.isEmpty() ? "" : candidate.dir + "/")
                        + (side.equals(SIDE_CLIENT) ? CLIENT_DIR + "/" : side.equals(SIDE_SERVER) ? SERVER_DIR + "/" : "")
                        + candidate.name;
                copy(candidate.file, new File(outputDir, path));
                result.getUnresolved().put(path, side);

                // Other files are stored in git as they are. Jars are not, so each one still needs a .pw.toml.
                if (candidate.name.toLowerCase().endsWith(".jar")) {
                    ObjectNode entry = pending.addObject();
                    entry.put("path", path);
                    entry.put("filename", candidate.name);
                    entry.put("sha1", candidate.sha1);
                    entry.put("side", side);
                }
            }

            if (side.equals(SIDE_CLIENT)) result.getClientOnly().add(candidate.name);
            if (side.equals(SIDE_SERVER)) result.getServerOnly().add(candidate.name);
        }

        if (pending.size() > 0) {
            ObjectNode root = json.createObjectNode();
            root.set("files", pending);
            json.writerWithDefaultPrettyPrinter().writeValue(new File(outputDir, PackImporter.PENDING_FILENAME), root);
        }
    }

    /** Find the URL of the file with a hash among the files of a Modrinth version. */
    private static String findUrl(JsonNode version, String sha1) {
        for (JsonNode file : version.path("files")) {
            if (sha1.equalsIgnoreCase(file.path("hashes").path("sha1").asText())) {
                return Strings.emptyToNull(file.path("url").asText(""));
            }
        }
        return null;
    }

    // ------------------------------------------------------------------------
    // The pack's own files
    // ------------------------------------------------------------------------

    private void writePack(boolean launcherPack) throws IOException {
        StringBuilder toml = new StringBuilder();
        toml.append("name = ").append(quote(name)).append("\n");
        toml.append("version = ").append(quote(version)).append("\n");
        toml.append("pack-format = \"packwiz:1.1.0\"\n\n");
        toml.append("[index]\nfile = ").append(quote(PackwizPack.INDEX_FILENAME)).append("\n");
        toml.append("hash-format = \"sha256\"\nhash = \"\"\n\n");
        toml.append("[versions]\n");
        toml.append(PackwizPack.MINECRAFT).append(" = ").append(quote(gameVersion)).append("\n");
        toml.append(loaderType.getKey()).append(" = ").append(quote(loaderVersion)).append("\n\n");
        // Without hashes of the pack's own files, two people changing the pack don't conflict in index.toml
        toml.append("[options]\nno-internal-hashes = true\n");
        write(new File(outputDir, PackwizPack.FILENAME), toml.toString());

        // packwiz fills this in the first time it is run
        write(new File(outputDir, PackwizPack.INDEX_FILENAME), "hash-format = \"sha256\"\n");

        ObjectNode config;
        if (launcherPack) {
            config = (ObjectNode) json.readTree(new File(inputDir, "modpack.json"));
            // pack.toml says which version of the game the pack is for
            config.remove("gameVersion");
        } else {
            config = json.createObjectNode();
            config.put("name", slugify(name));
            config.put("title", name);
            ObjectNode userFiles = config.putObject("userFiles");
            userFiles.putArray("include").add("options.txt").add("optionsshaders.txt");
            userFiles.putArray("exclude");
        }
        json.writerWithDefaultPrettyPrinter().writeValue(new File(outputDir, "modpack.json"), config);
    }

    // ------------------------------------------------------------------------
    // The jars that an import could not find
    // ------------------------------------------------------------------------

    /**
     * What {@link #applySides(File)} did.
     */
    @Data
    public static class SidesResult {
        /** The .pw.toml files that were given a side, with that side. */
        private Map<String, String> changed = new TreeMap<String, String>();
        /** The files that still have no .pw.toml, with the side of each. */
        private Map<String, String> remaining = new TreeMap<String, String>();
        /** Files that are gone and that no .pw.toml is for. */
        private Set<String> missing = new TreeSet<String>();
    }

    /** A jar on the pending list, and what has become of it. */
    private static class Pending {
        String path;
        String filename;
        String side;
        boolean jarPresent;
        /** The .pw.toml that is for this jar now, as a path from the pack folder, or null. */
        String modPath;
        /** The side that the .pw.toml gives the jar, which a side folder decides if it is in one. */
        String modSide;
    }

    private static List<Pending> readPending(File packDir) throws IOException {
        List<Pending> pending = new ArrayList<Pending>();
        File pendingFile = new File(packDir, PENDING_FILENAME);
        if (!pendingFile.isFile()) return pending;

        Map<File, PackwizMod> mods = new LinkedHashMap<File, PackwizMod>();
        collectMods(packDir, new TomlMapper(), mods);

        for (JsonNode entry : new ObjectMapper().readTree(pendingFile).path("files")) {
            Pending item = new Pending();
            item.path = entry.path("path").asText();
            item.filename = entry.path("filename").asText();
            item.side = entry.path("side").asText(SIDE_BOTH);
            item.jarPresent = new File(packDir, item.path).isFile();
            String sha1 = entry.path("sha1").asText();

            for (Map.Entry<File, PackwizMod> mod : mods.entrySet()) {
                PackwizMod.Download download = mod.getValue().getDownload();
                boolean sameHash = "sha1".equalsIgnoreCase(download.getHashFormat())
                        && sha1.equalsIgnoreCase(download.getHash());
                if (!sameHash && !item.filename.equals(mod.getValue().getFilename())) continue;

                item.modPath = packDir.toURI().relativize(mod.getKey().toURI()).getPath();
                List<String> folders = Arrays.asList(item.modPath.split("/"));
                item.modSide = folders.contains(CLIENT_DIR) ? SIDE_CLIENT
                        : folders.contains(SERVER_DIR) ? SIDE_SERVER : mod.getValue().getSide();
                break;
            }
            pending.add(item);
        }
        return pending;
    }

    /**
     * Give the {@code .pw.toml} files that were made after an import, by
     * {@code packwiz curseforge detect} or by hand, the side that their file had
     * when it was imported. The pending list is deleted once every jar on it has
     * a {@code .pw.toml}.
     *
     * @param packDir the packwiz pack folder that {@link #run()} made
     */
    public static SidesResult applySides(@NonNull File packDir) throws IOException {
        File pendingFile = new File(packDir, PENDING_FILENAME);
        if (!pendingFile.isFile()) {
            throw new IOException(packDir.getAbsolutePath() + " has no " + PENDING_FILENAME +
                    ", so nothing of an import is left to do");
        }

        SidesResult result = new SidesResult();
        for (Pending item : readPending(packDir)) {
            if (item.modPath != null) {
                if (!item.side.equals(item.modSide)) {
                    File file = new File(packDir, item.modPath);
                    Files.write(setSide(Files.toString(file, Charsets.UTF_8), item.side), file, Charsets.UTF_8);
                    result.getChanged().put(item.modPath, item.side);
                }
            } else if (item.jarPresent) {
                result.getRemaining().put(item.path, item.side);
            } else {
                result.getMissing().add(item.path);
            }
        }

        if (result.getRemaining().isEmpty() && result.getMissing().isEmpty()) {
            pendingFile.delete();
        }
        return result;
    }

    /**
     * Check that an imported pack did not lose a jar on the way. Jars are not stored
     * in git, so a jar that was left in the pack folder for later is simply missing
     * on the next computer, and the pack would be built without that mod.
     *
     * @param packDir a packwiz pack folder
     * @throws IOException if a jar on the pending list is gone and has no .pw.toml, or got a different side
     */
    public static void checkPending(@NonNull File packDir) throws IOException {
        StringBuilder problems = new StringBuilder();
        for (Pending item : readPending(packDir)) {
            if (item.modPath == null && !item.jarPresent) {
                problems.append("\n  - ").append(item.path).append(" is not here, and no .pw.toml downloads it");
            } else if (item.modPath != null && !item.side.equals(item.modSide)) {
                problems.append("\n  - ").append(item.filename).append(" was imported for ").append(sideText(item.side))
                        .append(", but ").append(item.modPath).append(" is for ").append(sideText(item.modSide));
            }
        }

        if (problems.length() > 0) {
            throw new IOException("The import of this pack is not finished (" + PENDING_FILENAME + "):" + problems +
                    "\nJars are not stored in git. Find them with 'packwiz curseforge detect' or upload them to " +
                    "the vendored files, then run PackImporter --apply-sides on the pack folder.");
        }
    }

    private static String sideText(String side) {
        return SIDE_CLIENT.equals(side) ? "players only" : SIDE_SERVER.equals(side) ? "the server only" : "both sides";
    }

    private static void collectMods(File dir, TomlMapper tomlMapper, Map<File, PackwizMod> mods) throws IOException {
        for (File file : sorted(dir.listFiles())) {
            if (file.isDirectory()) {
                if (!file.getName().startsWith(".")) collectMods(file, tomlMapper, mods);
            } else if (file.getName().endsWith(PackwizMod.FILE_SUFFIX)) {
                try {
                    mods.put(file, tomlMapper.readValue(file, PackwizMod.class));
                } catch (IOException e) {
                    throw new IOException("Could not read " + file.getAbsolutePath() + ": " + e.getMessage(), e);
                }
            }
        }
    }

    /** Set the side in the text of a .pw.toml, keeping the rest of the file as it is. */
    static String setSide(String content, String side) {
        String line = "side = " + quote(side);
        Matcher table = Pattern.compile("(?m)^\\s*\\[").matcher(content);
        int end = table.find() ? table.start() : content.length();

        Matcher existing = Pattern.compile("(?m)^side[ \\t]*=.*$").matcher(content);
        if (existing.find() && existing.start() < end) {
            return content.substring(0, existing.start()) + line + content.substring(existing.end());
        }

        Matcher filename = Pattern.compile("(?m)^filename[ \\t]*=.*$").matcher(content);
        if (filename.find() && filename.start() < end) {
            return content.substring(0, filename.end()) + "\n" + line + content.substring(filename.end());
        }
        return line + "\n" + content;
    }

    // ------------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------------

    /**
     * The settings of ServerPackCreator that say which mods are client-only. The
     * file is read loosely, as its format changed between versions.
     */
    static class SpcConfig {
        private final String text;
        private final List<String> clientMods;
        private final List<String> whitelist;

        SpcConfig(String text) {
            this.text = text;
            this.clientMods = list("clientMods");
            this.whitelist = list("whitelist");
        }

        String get(String key) {
            Matcher m = Pattern.compile("(?m)^\\s*" + Pattern.quote(key) + "\\s*=\\s*").matcher(text);
            if (!m.find()) return null;
            List<String> values = new ArrayList<String>();
            readString(m.end(), values);
            return values.isEmpty() ? null : Strings.emptyToNull(values.get(0));
        }

        List<String> list(String key) {
            List<String> values = new ArrayList<String>();
            Matcher m = Pattern.compile("(?m)^\\s*" + Pattern.quote(key) + "\\s*=\\s*\\[").matcher(text);
            if (!m.find()) return values;

            int i = m.end();
            while (i < text.length() && text.charAt(i) != ']') {
                char c = text.charAt(i);
                i = (c == '"' || c == '\'') ? readString(i, values) : i + 1;
            }
            return values;
        }

        /** Read the string that starts at a position, and return the position after it. */
        private int readString(int start, List<String> values) {
            if (start >= text.length()) return start;
            char quote = text.charAt(start);
            if (quote != '"' && quote != '\'') return start;

            StringBuilder value = new StringBuilder();
            int i = start + 1;
            while (i < text.length() && text.charAt(i) != quote) {
                char c = text.charAt(i);
                if (c == '\\' && quote == '"' && i + 1 < text.length()) {
                    value.append(text.charAt(++i));
                } else {
                    value.append(c);
                }
                i++;
            }
            values.add(value.toString());
            return i + 1;
        }

        /** The entries are the starts of file names, or regular expressions. */
        private static boolean matches(List<String> entries, String filename) {
            for (String entry : entries) {
                if (entry.isEmpty()) continue;
                if (filename.startsWith(entry)) return true;
                try {
                    if (Pattern.compile(entry).matcher(filename).matches()) return true;
                } catch (PatternSyntaxException ignored) {
                }
            }
            return false;
        }

        boolean isClientMod(String filename) {
            return matches(clientMods, filename) && !matches(whitelist, filename);
        }
    }

    /** Make the file name of a .pw.toml out of a mod's name, the way packwiz does. */
    static String slugify(String text) {
        String slug = text.toLowerCase()
                .replaceAll("\\(.*\\)", "")
                .replaceAll(" - .+", "")
                .replaceAll("[^a-z\\d]", "-")
                .replaceAll("-+", "-")
                .replaceAll("^-|-$", "");
        return slug.isEmpty() ? "pack" : slug;
    }

    /** Write a string the way TOML wants it. */
    static String quote(String value) {
        StringBuilder quoted = new StringBuilder("\"");
        for (char c : value.toCharArray()) {
            if (c == '\\' || c == '"') {
                quoted.append('\\').append(c);
            } else if (c < 0x20 || c == 0x7f) {
                quoted.append(String.format("\\u%04X", (int) c));
            } else {
                quoted.append(c);
            }
        }
        return quoted.append('"').toString();
    }

    private static String join(List<String> segments) {
        StringBuilder joined = new StringBuilder();
        for (String segment : segments) {
            if (joined.length() > 0) joined.append('/');
            joined.append(segment);
        }
        return joined.toString();
    }

    private static File[] sorted(File[] files) {
        if (files == null) return new File[0];
        Arrays.sort(files, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());
            }
        });
        return files;
    }

    private static void copy(File from, File to) throws IOException {
        Files.createParentDirs(to);
        Files.copy(from, to);
    }

    private static void write(File file, String content) throws IOException {
        Files.createParentDirs(file);
        Files.write(content, file, Charsets.UTF_8);
    }

    // ------------------------------------------------------------------------
    // Command line
    // ------------------------------------------------------------------------

    private static void printList(String title, Iterable<String> items) {
        Iterator<String> it = items.iterator();
        if (!it.hasNext()) return;
        System.out.println(title);
        while (it.hasNext()) {
            System.out.println("    " + it.next());
        }
    }

    private static List<String> withSides(Map<String, String> files) {
        List<String> lines = new ArrayList<String>();
        for (Map.Entry<String, String> entry : files.entrySet()) {
            lines.add(entry.getKey() + (entry.getValue().equals(SIDE_BOTH) ? "" : "  (" + entry.getValue() + " only)"));
        }
        return lines;
    }

    private static void report(Result result, File outputDir) {
        System.out.println();
        System.out.println("Imported " + result.getName() + " (Minecraft " + result.getGameVersion() + ", " +
                result.getLoaderType().getServerPackCreatorName() + " " + result.getLoaderVersion() + ") to " +
                outputDir.getAbsolutePath());
        System.out.println("  " + result.getResolved().size() + " file(s) found on Modrinth");
        System.out.println("  " + result.getUnresolved().size() + " file(s) not found on Modrinth");
        System.out.println("  " + result.getCopiedCount() + " other file(s) copied");

        printList("Client-only (" + result.getClientOnly().size() + "):", result.getClientOnly());
        printList("Server-only (" + result.getServerOnly().size() + "):", result.getServerOnly());
        printList("For both sides, but Modrinth says these don't work on a server. Check them, or import again " +
                "with --modrinth-sides:", result.getModrinthClientOnly());
        printList("For both sides, but Modrinth says these only work on a server:", result.getModrinthServerOnly());
        printList("Left out of the input folder:", result.getSkipped());
        printList("Large files that will be stored in git as they are:", result.getLargeFiles());
        printList("Not found on Modrinth, and copied as they are:", withSides(result.getUnresolved()));
        for (String warning : result.getWarnings()) {
            System.out.println("WARNING: " + warning);
        }

        System.out.println();
        System.out.println("Next, in " + outputDir.getAbsolutePath() + ":");
        if (result.getUnresolved().isEmpty()) {
            System.out.println("  packwiz refresh");
        } else {
            System.out.println("  1. packwiz curseforge detect    (finds the mods that are on CurseForge)");
            System.out.println("  2. upload the jars that are left to the vendored files, as the pack repository's " +
                    "README says");
            System.out.println("  3. run this again with --apply-sides " + outputDir.getPath() +
                    "    (packwiz forgets which mods were for one side)");
            System.out.println("  4. packwiz refresh");
            System.out.println("Jars are not stored in git, and the pack is not built while one of them has no " +
                    ".pw.toml (" + PENDING_FILENAME + ").");
        }
    }

    private static void report(SidesResult result) {
        printList("Given a side:", withSides(result.getChanged()));
        printList("Still without a .pw.toml. Upload these to the vendored files:", withSides(result.getRemaining()));
        printList("Gone, and no .pw.toml is for them. Check that these mods are still in the pack:",
                result.getMissing());
        if (result.getRemaining().isEmpty() && result.getMissing().isEmpty()) {
            System.out.println("Every imported jar has a .pw.toml with its side now. " + PENDING_FILENAME +
                    " was deleted.");
        }
    }

    public static void main(String[] args) throws InterruptedException {
        SimpleLogFormatter.configureGlobalLogger();

        ImportOptions options = new ImportOptions();
        JCommander commander = new JCommander(options);
        commander.setProgramName("PackImporter");
        try {
            commander.parse(args);
            if (!options.isHelp() && options.getApplySidesDir() == null
                    && (options.getInputDir() == null || options.getOutputDir() == null)) {
                throw new ParameterException("--input and --output are required");
            }
            if (options.getLoader() != null && LoaderType.fromName(options.getLoader()) == null) {
                throw new ParameterException("--loader must be forge, neoforge, fabric or quilt");
            }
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

        try {
            if (options.getApplySidesDir() != null) {
                report(applySides(options.getApplySidesDir()));
                return;
            }

            PackImporter importer = new PackImporter(options.getInputDir(), options.getOutputDir());
            importer.setServerPackDir(options.getServerPackDir());
            importer.setSpcConfig(options.getSpcConfig());
            importer.setModrinthSides(options.isModrinthSides());
            importer.setName(options.getName());
            importer.setVersion(options.getVersion());
            importer.setGameVersion(options.getGameVersion());
            importer.setLoaderType(LoaderType.fromName(options.getLoader()));
            importer.setLoaderVersion(options.getLoaderVersion());
            importer.setModrinthApiUrl(options.getModrinthApiUrl());
            report(importer.run(), options.getOutputDir());
        } catch (IOException e) {
            System.err.println("error: " + e.getMessage());
            System.exit(1);
        }
    }

}
