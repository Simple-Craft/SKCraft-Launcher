/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.creator.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.util.concurrent.ListeningExecutorService;
import com.skcraft.concurrency.Deferred;
import com.skcraft.concurrency.Deferreds;
import com.skcraft.launcher.builder.packwiz.ModrinthClient;
import com.skcraft.launcher.builder.packwiz.PackwizPack;
import com.skcraft.launcher.creator.dialog.AddModDialog;
import com.skcraft.launcher.swing.SwingHelper;
import com.skcraft.launcher.util.SwingExecutor;
import lombok.Data;

import javax.swing.table.DefaultTableModel;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lets a person choose a mod to add, from Modrinth when it is there.
 */
public class AddModController {

    private static final Pattern CURSEFORGE_URL =
            Pattern.compile("^https?://(?:www\\.)?curseforge\\.com/minecraft/[^/]+/([^/?#]+).*$");
    private static final Pattern MODRINTH_URL = Pattern.compile("^https?://modrinth\\.com/[^/]+/([^/?#]+).*$");
    private static final String[] TYPES = {"mod", "resourcepack", "shader"};

    private final AddModDialog dialog;
    private final ListeningExecutorService executor;
    private final ModrinthClient modrinth;
    private final String gameVersion;
    private final String loader;
    private final Set<String> present;

    private List<JsonNode> results = Collections.emptyList();
    private String curseforgeUrl;
    private Choice choice;

    /** What to add: a version of a Modrinth project, or a CurseForge page. */
    @Data
    static class Choice {
        private final JsonNode project;
        private final String versionId;
        private final String curseforgeUrl;
    }

    @Data
    private static class Version {
        private final String id;
        private final String text;

        @Override
        public String toString() {
            return text;
        }
    }

    /** What a search found. */
    @Data
    static class Found {
        private final List<JsonNode> projects;
        private final String message;
        private final String curseforgeUrl;
    }

    /**
     * @param present the IDs of the Modrinth projects in the pack
     */
    AddModController(AddModDialog dialog, ListeningExecutorService executor, ModrinthClient modrinth,
                     PackwizPack pack, Set<String> present) {
        this.dialog = dialog;
        this.executor = executor;
        this.modrinth = modrinth;
        this.gameVersion = pack.getMinecraftVersion();
        this.loader = pack.getLoaderType() != null ? pack.getLoaderType().name().toLowerCase() : null;
        this.present = present;
    }

    /**
     * @return what the person chose, or null
     */
    Choice show() {
        dialog.getSearchButton().addActionListener(e -> search());
        dialog.getResultsTable().getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) loadVersions();
        });
        dialog.getAddButton().addActionListener(e -> {
            JsonNode project = getSelected();
            Object version = dialog.getVersionCombo().getSelectedItem();
            if (project == null || !(version instanceof Version)) return;
            choice = new Choice(project, ((Version) version).getId(), null);
            dialog.dispose();
        });
        dialog.getCurseforgeButton().addActionListener(e -> {
            choice = new Choice(null, null, curseforgeUrl);
            dialog.dispose();
        });
        showResults(new Found(Collections.<JsonNode>emptyList(), dialog.getMessageLabel().getText(), null));
        dialog.setVisible(true);
        return choice;
    }

    private JsonNode getSelected() {
        int row = dialog.getResultsTable().getSelectedRow();
        return row >= 0 && row < results.size() ? results.get(row) : null;
    }

    private void search() {
        String text = dialog.getSearchText().getText().trim();
        if (text.isEmpty()) return;
        String type = TYPES[dialog.getTypeCombo().getSelectedIndex()];

        dialog.getSearchButton().setEnabled(false);
        dialog.getMessageLabel().setText("Searching Modrinth...");
        Deferred<?> deferred = Deferreds.makeDeferred(executor.submit(() -> find(text, type)), executor)
                .handleAsync(found -> {
                    dialog.getSearchButton().setEnabled(true);
                    showResults(found);
                }, ex -> {
                    dialog.getSearchButton().setEnabled(true);
                    dialog.getMessageLabel().setText("The search did not work.");
                }, SwingExecutor.INSTANCE);
        SwingHelper.addErrorDialogCallback(dialog, deferred);
    }

    /** Search by name, or look the project of a link up. */
    Found find(String text, String type) throws Exception {
        Matcher curseforge = CURSEFORGE_URL.matcher(text);
        if (curseforge.matches()) {
            String slug = curseforge.group(1);
            List<JsonNode> projects = findBySlug(slug);
            if (projects.isEmpty()) {
                for (JsonNode hit : modrinth.search(slug.replace('-', ' '), gameVersion, null, null)) {
                    if (plain(hit.path("title").asText()).equals(plain(slug)) && !versions(hit).isEmpty()) {
                        projects.add(hit);
                    }
                }
            }
            return new Found(projects, projects.isEmpty()
                    ? "Modrinth doesn't seem to have this mod for " + gameVersion + ", so add it from CurseForge."
                    : "This looks like the same mod on Modrinth. Add it from there if it is.", text);
        }

        Matcher link = MODRINTH_URL.matcher(text);
        if (link.matches()) {
            List<JsonNode> projects = findBySlug(link.group(1));
            return new Found(projects, projects.isEmpty() ? "This project has no version for " + gameVersion +
                    (loader != null ? " and " + loader : "") + "." : "Choose a version and press Add.", null);
        }

        List<JsonNode> hits = modrinth.search(text, gameVersion, type, type.equals("mod") ? loader : null);
        return new Found(hits, hits.isEmpty() ? "Nothing found for " + gameVersion + ". If the mod is only on " +
                "CurseForge, paste the link of its page." : hits.size() + " found. Select one.", null);
    }

    private static String plain(String name) {
        return name.toLowerCase().replaceAll("[^\\p{L}\\p{N}]", "");
    }

    private List<JsonNode> findBySlug(String slug) throws Exception {
        List<JsonNode> projects = new ArrayList<JsonNode>();
        for (JsonNode project : modrinth.findProjects(Collections.singletonList(slug))) {
            if (!versions(project).isEmpty()) projects.add(project);
        }
        return projects;
    }

    private static String id(JsonNode project) {
        return project.path("project_id").asText(project.path("id").asText());
    }

    private List<JsonNode> versions(JsonNode project) throws Exception {
        boolean mod = "mod".equals(project.path("project_type").asText());
        return modrinth.getVersions(id(project), gameVersion, mod ? loader : null);
    }

    private void showResults(Found found) {
        results = found.getProjects();
        curseforgeUrl = found.getCurseforgeUrl();
        dialog.getMessageLabel().setText(found.getMessage());
        dialog.getCurseforgeButton().setVisible(curseforgeUrl != null);

        DefaultTableModel model = new DefaultTableModel(new String[]{"Name", "By", "Downloads", "In pack", "Description"}, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        for (JsonNode project : results) {
            model.addRow(new Object[]{project.path("title").asText(), project.path("author").asText(""),
                    String.format("%,d", project.path("downloads").asLong()),
                    present.contains(id(project)) ? "yes" : "", project.path("description").asText()});
        }
        dialog.getResultsTable().setModel(model);
        int[] widths = {190, 100, 80, 50, 380};
        for (int i = 0; i < widths.length; i++) {
            dialog.getResultsTable().getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        }
        if (results.size() == 1) {
            dialog.getResultsTable().setRowSelectionInterval(0, 0);
        } else {
            loadVersions();
        }
    }

    private void loadVersions() {
        dialog.getVersionCombo().removeAllItems();
        dialog.getAddButton().setEnabled(false);
        JsonNode project = getSelected();
        if (project == null || present.contains(id(project))) return;

        dialog.getVersionCombo().addItem("Loading...");
        Deferred<?> deferred = Deferreds.makeDeferred(executor.submit(() -> versions(project)), executor)
                .handleAsync(versions -> {
                    if (getSelected() != project) return; // Another one was selected meanwhile
                    dialog.getVersionCombo().removeAllItems();
                    int release = -1;
                    for (JsonNode version : versions) {
                        String type = version.path("version_type").asText();
                        if (release < 0 && type.equals("release")) release = dialog.getVersionCombo().getItemCount();
                        dialog.getVersionCombo().addItem(new Version(version.path("id").asText(),
                                version.path("version_number").asText() + "  (" + type + ", " +
                                        version.path("date_published").asText().split("T")[0] + ")"));
                    }
                    if (versions.isEmpty()) return;
                    dialog.getVersionCombo().setSelectedIndex(Math.max(0, release));
                    dialog.getAddButton().setEnabled(true);
                }, ex -> {
                    if (getSelected() == project) dialog.getVersionCombo().removeAllItems();
                }, SwingExecutor.INSTANCE);
        SwingHelper.addErrorDialogCallback(dialog, deferred);
    }

}
