/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import com.beust.jcommander.JCommander;
import com.beust.jcommander.Parameter;
import com.beust.jcommander.ParameterException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.dataformat.toml.TomlMapper;
import com.google.common.base.Charsets;
import com.google.common.base.Strings;
import com.google.common.io.Files;
import com.skcraft.launcher.util.SimpleLogFormatter;
import lombok.Data;
import lombok.NonNull;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the CurseForge mods of a packwiz pack that Modrinth has too, and moves them there.
 *
 * <p>A mod whose exact file is on Modrinth can be moved without anyone noticing. For
 * the others this lists the projects that look like the same mod, for a person to
 * decide: the name can belong to another mod, and moving replaces the file.</p>
 */
public class ModrinthCheck {

    private static final Pattern TABLE = Pattern.compile("(?m)^[ \\t]*\\[+[ \\t]*([^\\]\\r\\n]+?)[ \\t]*\\]+.*$");

    private final File packDir;
    private final ModrinthClient modrinth;
    private final TomlMapper toml = new TomlMapper();
    private final String gameVersion;
    private final String loader;

    public ModrinthCheck(@NonNull File packDir, @NonNull ModrinthClient modrinth) throws IOException {
        this.packDir = packDir;
        this.modrinth = modrinth;

        File packFile = new File(packDir, PackwizPack.FILENAME);
        if (!packFile.isFile()) {
            throw new IOException(packDir.getAbsolutePath() + " is not a packwiz pack: it has no " +
                    PackwizPack.FILENAME);
        }
        PackwizPack pack = toml.readValue(packFile, PackwizPack.class);
        this.gameVersion = pack.getMinecraftVersion();
        this.loader = pack.getLoaderType() != null ? pack.getLoaderType().name().toLowerCase() : null;
        if (Strings.isNullOrEmpty(gameVersion)) {
            throw new IOException(packFile + " has no Minecraft version under [versions]");
        }
    }

    /**
     * A CurseForge mod, and what Modrinth has of it.
     */
    @Data
    public static class Match {
        /** The .pw.toml. */
        private final File file;
        private final PackwizMod mod;
        /** The Modrinth version. When it isn't exact: the one with the same file name, or else the newest. */
        private JsonNode version;
        /** The name and URL name of the Modrinth project, for a match that isn't exact. */
        private String title;
        private String slug;
        /** The version has exactly the file that the pack uses. */
        private boolean exact;
        /** The version has a file with the same name, but other content. */
        private boolean sameFilename;

        /** The name to give to {@code --switch}. */
        public String getId() {
            String name = file.getName();
            return name.substring(0, name.length() - PackwizMod.FILE_SUFFIX.length());
        }
    }

    /**
     * Look every CurseForge mod up. This changes nothing.
     *
     * @return every CurseForge mod, by path. Those with no version are only on CurseForge, as far as can be told.
     */
    public List<Match> check() throws IOException, InterruptedException {
        List<Match> matches = new ArrayList<Match>();
        collect(packDir, matches);

        Set<String> hashes = new LinkedHashSet<String>();
        for (Match match : matches) {
            String sha1 = sha1(match.getMod());
            if (sha1 != null) hashes.add(sha1);
        }
        Map<String, JsonNode> versions = modrinth.findVersions(hashes);

        List<String> slugs = new ArrayList<String>();
        for (Match match : matches) {
            String sha1 = sha1(match.getMod());
            JsonNode version = sha1 != null ? versions.get(sha1) : null;
            if (version != null && ModrinthClient.findFile(version, sha1) != null) {
                match.setVersion(version);
                match.setExact(true);
            } else {
                slugs.add(match.getId());
            }
        }

        Map<String, JsonNode> projects = new HashMap<String, JsonNode>();
        for (JsonNode project : modrinth.findProjects(slugs)) {
            projects.put(project.path("slug").asText().toLowerCase(), project);
        }

        for (Match match : matches) {
            if (match.isExact()) continue;
            JsonNode project = projects.get(match.getId().toLowerCase());
            if (project == null || !choose(match, project, project.path("id").asText())) {
                for (JsonNode hit : modrinth.search(cleanName(match.getMod().getName()), gameVersion)) {
                    if (sameName(hit.path("title").asText(), match.getMod().getName())
                            && choose(match, hit, hit.path("project_id").asText())) {
                        break;
                    }
                }
            }
        }
        return matches;
    }

    /** Offer a project for a mod, if it has a version for this pack. */
    private boolean choose(Match match, JsonNode project, String id) throws IOException, InterruptedException {
        boolean needsLoader = match.getMod().getFilename() != null &&
                match.getMod().getFilename().toLowerCase().endsWith(".jar");
        List<JsonNode> versions = modrinth.getVersions(id, gameVersion, needsLoader ? loader : null);
        if (versions.isEmpty()) return false;

        match.setVersion(versions.get(0));
        match.setTitle(project.path("title").asText());
        match.setSlug(project.path("slug").asText());
        for (JsonNode version : versions) {
            for (JsonNode file : version.path("files")) {
                if (file.path("filename").asText().equalsIgnoreCase(match.getMod().getFilename())) {
                    match.setVersion(version);
                    match.setSameFilename(true);
                    return true;
                }
            }
        }
        return true;
    }

    /**
     * Make a mod come from Modrinth. Its side, options and the rest of its .pw.toml stay.
     * With an exact match its file name stays too, so nothing changes for players.
     */
    public void apply(@NonNull Match match) throws IOException {
        JsonNode version = match.getVersion();
        JsonNode file = match.isExact() ? ModrinthClient.findFile(version, sha1(match.getMod()))
                : ModrinthClient.primaryFile(version);
        String url = file != null ? file.path("url").asText("") : "";
        String sha512 = file != null ? file.path("hashes").path("sha512").asText("") : "";
        if (url.isEmpty() || sha512.isEmpty()) {
            throw new IOException("Modrinth gave no URL or no SHA-512 for " + match.getId());
        }

        String content = Files.toString(match.getFile(), Charsets.UTF_8);
        String newline = content.contains("\r\n") ? "\r\n" : "\n";
        content = withoutSource(content.replace("\r\n", "\n"));
        if (!match.isExact()) {
            content = content.replaceFirst("(?m)^filename[ \\t]*=.*$",
                    Matcher.quoteReplacement("filename = " + PackImporter.quote(file.path("filename").asText())));
        }
        content = content.trim() + "\n\n[download]\n" +
                "url = " + PackImporter.quote(url) + "\n" +
                "hash-format = \"sha512\"\n" +
                "hash = " + PackImporter.quote(sha512.toLowerCase()) + "\n\n" +
                "[update]\n[update.modrinth]\n" +
                "mod-id = " + PackImporter.quote(version.path("project_id").asText()) + "\n" +
                "version = " + PackImporter.quote(version.path("id").asText()) + "\n";

        toml.readValue(content, PackwizMod.class); // Never write a file that can't be read
        Files.write(content.replace("\n", newline), match.getFile(), Charsets.UTF_8);
    }

    /**
     * Use a certain Modrinth version for a mod.
     *
     * @param match the mod
     * @param versionId the ID of the version, or null for the one that was found
     */
    public void switchTo(@NonNull Match match, String versionId) throws IOException, InterruptedException {
        if (versionId != null && (match.getVersion() == null ||
                !versionId.equals(match.getVersion().path("id").asText()))) {
            match.setVersion(modrinth.getVersion(versionId));
            match.setExact(ModrinthClient.findFile(match.getVersion(),
                    Strings.nullToEmpty(sha1(match.getMod()))) != null);
        }
        if (match.getVersion() == null) {
            throw new IOException("No Modrinth project was found for " + match.getId() +
                    ". Give the version to use: --switch " + match.getId() + "=<version ID>");
        }
        apply(match);
    }

    /** Take the [download] and [update] tables out of a .pw.toml. */
    private static String withoutSource(String content) {
        StringBuilder kept = new StringBuilder();
        Matcher matcher = TABLE.matcher(content);
        int start = 0;
        boolean keep = true;
        while (matcher.find()) {
            if (keep) kept.append(content, start, matcher.start());
            String table = matcher.group(1);
            keep = !table.equals("download") && !table.equals("update") && !table.startsWith("update.");
            start = matcher.start();
        }
        if (keep) kept.append(content, start, content.length());
        return kept.toString();
    }

    private void collect(File dir, List<Match> matches) throws IOException {
        File[] files = dir.listFiles();
        if (files == null) return;
        Arrays.sort(files);
        for (File file : files) {
            if (file.isDirectory()) {
                if (!file.getName().startsWith(".")) collect(file, matches);
            } else if (file.getName().endsWith(PackwizMod.FILE_SUFFIX)) {
                PackwizMod mod = toml.readValue(file, PackwizMod.class);
                if (mod.getCurseforge() != null) matches.add(new Match(file, mod));
            }
        }
    }

    private static String sha1(PackwizMod mod) {
        return "sha1".equalsIgnoreCase(mod.getDownload().getHashFormat())
                ? Strings.emptyToNull(Strings.nullToEmpty(mod.getDownload().getHash()).toLowerCase()) : null;
    }

    /** A mod's name without what authors add to it, such as "[NeoForge]" or "(1.21)". */
    static String cleanName(String name) {
        return Strings.nullToEmpty(name).replaceAll("\\[.*?\\]|\\(.*?\\)", " ").replaceAll("\\s+", " ").trim();
    }

    static boolean sameName(String a, String b) {
        String first = cleanName(a).toLowerCase().replaceAll("[^\\p{L}\\p{N}]", "");
        return !first.isEmpty() && first.equals(cleanName(b).toLowerCase().replaceAll("[^\\p{L}\\p{N}]", ""));
    }

    /** The result as Markdown, so that it can go in an issue or a pull request. */
    static String report(List<Match> matches) {
        StringBuilder exact = new StringBuilder();
        StringBuilder possible = new StringBuilder();
        int exactCount = 0;
        int possibleCount = 0;

        for (Match match : matches) {
            if (match.isExact()) {
                exactCount++;
                exact.append("- ").append(match.getId()).append("\n");
            } else if (match.getVersion() != null) {
                possibleCount++;
                JsonNode file = ModrinthClient.primaryFile(match.getVersion());
                possible.append("| ").append(match.getId())
                        .append(" | [").append(cell(match.getMod().getName())).append("](https://www.curseforge.com/projects/")
                        .append(match.getMod().getCurseforge().getProjectId()).append(")")
                        .append(" | [").append(cell(match.getTitle())).append("](https://modrinth.com/project/")
                        .append(match.getSlug()).append(")")
                        .append(" | `").append(match.getMod().getFilename()).append("`")
                        .append(" | ").append(match.isSameFilename() ? "same file name" :
                                "`" + (file != null ? file.path("filename").asText() : "?") + "`")
                        .append(" | ").append(match.getVersion().path("id").asText()).append(" |\n");
            }
        }

        StringBuilder text = new StringBuilder();
        text.append(matches.size()).append(" mod(s) come from CurseForge. ").append(exactCount)
                .append(" have the same file on Modrinth, ").append(possibleCount)
                .append(" may be there with another file, and ").append(matches.size() - exactCount - possibleCount)
                .append(" were not found.\n");
        if (exactCount > 0) text.append("\nThe same file:\n\n").append(exact);
        if (possibleCount > 0) {
            text.append("\nPossible matches. Check that it is the same mod before switching:\n\n")
                    .append("| Name | CurseForge | Modrinth | File now | File on Modrinth | Version ID |\n")
                    .append("|---|---|---|---|---|---|\n").append(possible);
        }
        return text.toString();
    }

    private static String cell(String text) {
        return Strings.nullToEmpty(text).replace("|", "\\|").replace("[", "\\[").replace("]", "\\]");
    }

    @Data
    static class Options {
        @Parameter(names = {"--pack", "-p"}, required = true, description = "The packwiz pack folder")
        private File packDir;
        @Parameter(names = "--apply", description = "Move the mods whose exact file is on Modrinth")
        private boolean apply;
        @Parameter(names = "--switch", description = "Move this mod to Modrinth, though its file is another one: " +
                "its name in the list, or <name>=<version ID>. Can be given more than once.")
        private List<String> switches = new ArrayList<String>();
        @Parameter(names = {"--help", "-h"}, help = true)
        private boolean help;
    }

    public static void main(String[] args) throws InterruptedException {
        SimpleLogFormatter.configureGlobalLogger();
        Options options = new Options();
        JCommander commander = new JCommander(options);
        commander.setProgramName("ModrinthCheck");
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

        try {
            ModrinthCheck check = new ModrinthCheck(options.getPackDir(), new ModrinthClient(ModrinthClient.API_URL));
            System.out.println(run(check, options.isApply(), options.getSwitches()));
        } catch (IOException e) {
            System.err.println("error: " + e.getMessage());
            System.exit(1);
        }
    }

    static String run(ModrinthCheck check, boolean apply, List<String> switches)
            throws IOException, InterruptedException {
        List<Match> matches = check.check();

        // Every name is checked before the first file changes
        Map<Match, String> chosen = new LinkedHashMap<Match, String>();
        for (String value : switches) {
            int equals = value.indexOf('=');
            String name = equals < 0 ? value : value.substring(0, equals);
            Match found = null;
            for (Match match : matches) {
                if (match.getId().equals(name)) found = match;
            }
            if (found == null) throw new IOException(name + " is not a CurseForge mod of this pack");
            chosen.put(found, equals < 0 ? null : value.substring(equals + 1));
        }

        StringBuilder text = new StringBuilder(report(matches));
        int changed = 0;
        for (Match match : matches) {
            if (chosen.containsKey(match)) {
                check.switchTo(match, chosen.get(match));
            } else if (apply && match.isExact()) {
                check.apply(match);
            } else {
                continue;
            }
            text.append(changed++ == 0 ? "\nMoved to Modrinth:\n\n" : "").append("- ").append(match.getId()).append("\n");
        }
        if (changed > 0) text.append("\nNow run 'packwiz refresh' in the pack folder.\n");
        return text.toString();
    }

}
