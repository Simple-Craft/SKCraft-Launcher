/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.base.Strings;
import com.skcraft.launcher.util.HttpRequest;
import lombok.NonNull;

import java.io.IOException;
import java.net.URL;
import java.net.URLEncoder;
import java.util.*;

/**
 * Asks Modrinth about files and projects. Nothing here needs an account.
 */
public class ModrinthClient {

    public static final String API_URL = "https://api.modrinth.com";

    /** How many files or projects to ask about at once. */
    private static final int BATCH = 200;

    private final ObjectMapper json = new ObjectMapper();
    private final String api;

    public ModrinthClient(@NonNull String apiUrl) {
        this.api = apiUrl + (apiUrl.endsWith("/") ? "" : "/") + "v2/";
    }

    /**
     * Find the versions that files belong to.
     *
     * @param sha1s the SHA-1 of each file
     * @return the version of each file that Modrinth has, by the file's SHA-1
     */
    public Map<String, JsonNode> findVersions(@NonNull Collection<String> sha1s)
            throws IOException, InterruptedException {
        Map<String, JsonNode> versions = new LinkedHashMap<String, JsonNode>();
        for (List<String> batch : batches(sha1s)) {
            Map<String, Object> body = new LinkedHashMap<String, Object>();
            body.put("hashes", batch);
            body.put("algorithm", "sha1");

            JsonNode response = read(HttpRequest.post(new URL(api + "version_files")).bodyJson(body));
            Iterator<Map.Entry<String, JsonNode>> it = response.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> entry = it.next();
                versions.put(entry.getKey().toLowerCase(), entry.getValue());
            }
        }
        return versions;
    }

    /**
     * @param idsOrSlugs project IDs, or the names that projects have in URLs
     * @return the projects that exist
     */
    public List<JsonNode> findProjects(@NonNull Collection<String> idsOrSlugs)
            throws IOException, InterruptedException {
        List<JsonNode> projects = new ArrayList<JsonNode>();
        for (List<String> batch : batches(idsOrSlugs)) {
            for (JsonNode project : get("projects?ids=" + encode(json.writeValueAsString(batch)))) {
                projects.add(project);
            }
        }
        return projects;
    }

    /**
     * @return the versions of a project, newest first
     */
    public List<JsonNode> getVersions(@NonNull String project, @NonNull String gameVersion, String loader)
            throws IOException, InterruptedException {
        String query = "?game_versions=" + encode(json.writeValueAsString(Collections.singletonList(gameVersion)));
        if (loader != null) {
            query += "&loaders=" + encode(json.writeValueAsString(Collections.singletonList(loader)));
        }
        List<JsonNode> versions = new ArrayList<JsonNode>();
        for (JsonNode version : get("project/" + encode(project) + "/version" + query)) {
            versions.add(version);
        }
        Collections.sort(versions, new Comparator<JsonNode>() {
            @Override
            public int compare(JsonNode a, JsonNode b) {
                return b.path("date_published").asText().compareTo(a.path("date_published").asText());
            }
        });
        return versions;
    }

    /** Get one version by its ID. */
    public JsonNode getVersion(@NonNull String id) throws IOException, InterruptedException {
        return get("version/" + encode(id));
    }

    /** Get versions by their IDs. */
    public List<JsonNode> findVersionsById(@NonNull Collection<String> ids) throws IOException, InterruptedException {
        List<JsonNode> versions = new ArrayList<JsonNode>();
        for (List<String> batch : batches(ids)) {
            for (JsonNode version : get("versions?ids=" + encode(json.writeValueAsString(batch)))) {
                versions.add(version);
            }
        }
        return versions;
    }

    /**
     * Search projects by name, for one Minecraft version.
     *
     * @return the best matches, each with a project_id, slug and title
     */
    public List<JsonNode> search(@NonNull String text, @NonNull String gameVersion)
            throws IOException, InterruptedException {
        return search(text, gameVersion, null, null);
    }

    /**
     * Search projects by name.
     *
     * @param type the kind of project, such as mod, resourcepack or shader, or null for any
     * @param loader the mod loader it has to work with, or null for any
     */
    public List<JsonNode> search(@NonNull String text, @NonNull String gameVersion, String type, String loader)
            throws IOException, InterruptedException {
        List<List<String>> facets = new ArrayList<List<String>>();
        facets.add(Collections.singletonList("versions:" + gameVersion));
        if (type != null) facets.add(Collections.singletonList("project_type:" + type));
        if (loader != null) facets.add(Collections.singletonList("categories:" + loader));
        List<JsonNode> hits = new ArrayList<JsonNode>();
        for (JsonNode hit : get("search?limit=20&query=" + encode(text) + "&facets=" +
                encode(json.writeValueAsString(facets))).path("hits")) {
            hits.add(hit);
        }
        return hits;
    }

    /** Find the file with a hash among the files of a version, or null. */
    static JsonNode findFile(@NonNull JsonNode version, @NonNull String sha1) {
        for (JsonNode file : version.path("files")) {
            if (sha1.equalsIgnoreCase(file.path("hashes").path("sha1").asText())
                    && !Strings.isNullOrEmpty(file.path("url").asText(""))) {
                return file;
            }
        }
        return null;
    }

    /** The file of a version that is the mod itself, or null. */
    static JsonNode primaryFile(@NonNull JsonNode version) {
        for (JsonNode file : version.path("files")) {
            if (file.path("primary").asBoolean()) return file;
        }
        return version.path("files").get(0);
    }

    private JsonNode get(String path) throws IOException, InterruptedException {
        return read(HttpRequest.get(new URL(api + path)));
    }

    private JsonNode read(HttpRequest request) throws IOException, InterruptedException {
        try {
            return request.execute().expectResponseCode(200).returnContent().asJson(JsonNode.class);
        } catch (IOException e) {
            throw new IOException("Could not ask Modrinth about the mods (" + api + "): " + e.getMessage(), e);
        }
    }

    private static String encode(String value) throws IOException {
        return URLEncoder.encode(value, "UTF-8");
    }

    private static List<List<String>> batches(Collection<String> values) {
        List<String> unique = new ArrayList<String>(new LinkedHashSet<String>(values));
        List<List<String>> batches = new ArrayList<List<String>>();
        for (int i = 0; i < unique.size(); i += BATCH) {
            batches.add(unique.subList(i, Math.min(unique.size(), i + BATCH)));
        }
        return batches;
    }

}
