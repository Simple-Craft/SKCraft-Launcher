/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.creator.controller;

import com.google.common.util.concurrent.ListeningExecutorService;
import com.skcraft.concurrency.Deferred;
import com.skcraft.concurrency.Deferreds;
import com.skcraft.concurrency.ProgressObservable;
import com.skcraft.concurrency.SettableProgress;
import com.skcraft.launcher.builder.packwiz.ModrinthClient;
import com.skcraft.launcher.builder.packwiz.PackEditor;
import com.skcraft.launcher.builder.packwiz.PackwizCommand;
import com.skcraft.launcher.builder.packwiz.PackwizMod;
import com.skcraft.launcher.builder.packwiz.PackwizPack;
import com.skcraft.launcher.creator.dialog.AddModDialog;
import com.skcraft.launcher.creator.dialog.PackChangeDialog;
import com.skcraft.launcher.creator.dialog.PackModsDialog;
import com.skcraft.launcher.creator.model.creator.Pack;
import com.skcraft.launcher.creator.model.swing.PackModTableModel;
import com.skcraft.launcher.creator.util.PackwizTool;
import com.skcraft.launcher.dialog.ProgressDialog;
import com.skcraft.launcher.swing.SwingHelper;
import com.skcraft.launcher.util.SwingExecutor;

import javax.swing.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Adds, updates and removes the mods of a packwiz pack.
 */
public class PackModsController {

    private final PackModsDialog dialog;
    private final Pack pack;
    private final PackwizTool tool;
    private final ListeningExecutorService executor;
    private final ModrinthClient modrinth = new ModrinthClient(ModrinthClient.API_URL);
    private PackEditor editor;
    private PackModTableModel model;

    /** Says what can take so long, when something does. */
    private static class WaitProgress implements ProgressObservable {
        private static final long LONG_WAIT = 20 * 1000;
        private final long started = System.currentTimeMillis();
        private final String status;

        private WaitProgress(String status) {
            this.status = status;
        }

        @Override
        public double getProgress() {
            return -1;
        }

        @Override
        public String getStatus() {
            // Seen with a virus scanner: a few minutes, only the first time that a new packwiz goes online
            return System.currentTimeMillis() - started < LONG_WAIT ? status : status + "\n\nStill working. The " +
                    "first time packwiz is used, a virus scanner can hold it up for a few minutes.";
        }
    }

    private interface Edit {
        PackEditor.Change run(PackEditor editor) throws Exception;
    }

    public PackModsController(PackModsDialog dialog, Pack pack, PackwizTool tool, ListeningExecutorService executor) {
        this.dialog = dialog;
        this.pack = pack;
        this.tool = tool;
        this.executor = executor;
    }

    /** Get packwiz and read the mods, then show the window. */
    public void show(JFrame parent) {
        SettableProgress progress = new SettableProgress("Reading the mods...", -1);
        Deferred<?> deferred = Deferreds.makeDeferred(executor.submit(() -> {
            editor = new PackEditor(pack.getDirectory(), new PackwizCommand(tool.get()), modrinth);
            return editor.list();
        }), executor).handleAsync(entries -> {
            initListeners();
            showEntries(entries);
            dialog.setVisible(true);
        }, ex -> {}, SwingExecutor.INSTANCE);
        ProgressDialog.showProgress(parent, deferred, progress, "Mods", "Reading the mods...");
        SwingHelper.addErrorDialogCallback(parent, deferred);
    }

    private void showEntries(List<PackEditor.Entry> entries) {
        List<? extends RowSorter.SortKey> sorting = dialog.getModsTable().getRowSorter() != null && model != null
                ? dialog.getModsTable().getRowSorter().getSortKeys() : null;
        model = new PackModTableModel(entries);
        dialog.getModsTable().setModel(model);
        dialog.sizeColumns();
        if (sorting != null) {
            dialog.getModsTable().getRowSorter().setSortKeys(sorting);
        } else {
            dialog.getModsTable().getRowSorter().toggleSortOrder(0);
        }
        dialog.getCountLabel().setText(entries.size() + " files. Type in the list to search it.");
        updateButtons();
    }

    private List<PackEditor.Entry> getSelected() {
        List<PackEditor.Entry> selected = new ArrayList<PackEditor.Entry>();
        for (int row : dialog.getModsTable().getSelectedRows()) {
            selected.add(model.getEntry(dialog.getModsTable().convertRowIndexToModel(row)));
        }
        return selected;
    }

    private void updateButtons() {
        int count = dialog.getModsTable().getSelectedRowCount();
        dialog.getUpdateButton().setEnabled(count == 1);
        for (JButton button : new JButton[]{dialog.getRemoveButton(), dialog.getSideButton(),
                dialog.getPinButton(), dialog.getUnpinButton()}) {
            button.setEnabled(count > 0);
        }
    }

    private void initListeners() {
        dialog.getModsTable().getSelectionModel().addListSelectionListener(e -> updateButtons());
        dialog.getAddButton().addActionListener(e -> add());
        dialog.getUpdateButton().addActionListener(e -> {
            PackEditor.Entry entry = getSelected().get(0);
            if (entry.getMod().isPin()) {
                SwingHelper.showErrorDialog(dialog, entry.getTitle() + " is pinned. Unpin it first.", "Pinned");
                return;
            }
            edit("Updating " + entry.getTitle() + "...", editor -> editor.update(entry), true);
        });
        dialog.getUpdateAllButton().addActionListener(e ->
                edit("Looking for updates of every mod. This can take a minute...", editor -> editor.update(null), true));
        dialog.getRemoveButton().addActionListener(e -> {
            List<PackEditor.Entry> selected = getSelected();
            String what = selected.size() == 1 ? selected.get(0).getTitle() : selected.size() + " mods";
            if (SwingHelper.confirmDialog(dialog, "Remove " + what + " from the pack? Mods that need it " +
                    "will not be removed.", "Remove")) {
                edit("Removing...", editor -> editor.remove(selected), true);
            }
        });
        dialog.getSideButton().addActionListener(e -> {
            List<PackEditor.Entry> selected = getSelected();
            String side = (String) dialog.getSideCombo().getSelectedItem();
            edit("Changing the side...", editor -> editor.setSide(selected, side), false);
        });
        dialog.getPinButton().addActionListener(e -> {
            List<PackEditor.Entry> selected = getSelected();
            edit("Pinning...", editor -> editor.setPinned(selected, true), false);
        });
        dialog.getUnpinButton().addActionListener(e -> {
            List<PackEditor.Entry> selected = getSelected();
            edit("Unpinning...", editor -> editor.setPinned(selected, false), false);
        });
    }

    private void add() {
        PackwizPack settings;
        Set<String> present = new HashSet<String>();
        try {
            settings = editor.readPack();
        } catch (IOException e) {
            SwingHelper.showErrorDialog(dialog, "The pack.toml of this pack can't be read.", "Error", e);
            return;
        }
        for (int i = 0; i < model.getRowCount(); i++) {
            PackwizMod.Update update = model.getEntry(i).getMod().getUpdate();
            if (update != null && update.getModrinth() != null) present.add(update.getModrinth().getModId());
        }

        String versions = "Minecraft " + settings.getMinecraftVersion() +
                (settings.getLoaderType() != null ? " and " + settings.getLoaderType() : "");
        AddModController controller = new AddModController(
                new AddModDialog(dialog, versions), executor, modrinth, settings, present);
        AddModController.Choice choice = controller.show();
        if (choice == null) return;
        if (choice.getCurseforgeUrl() != null) {
            edit("Adding from CurseForge...", editor -> editor.addFromCurseforge(choice.getCurseforgeUrl()), true);
        } else {
            edit("Adding " + choice.getProject().path("title").asText() + " and what it needs...",
                    editor -> editor.addFromModrinth(choice.getProject(), choice.getVersionId()), true);
        }
    }

    /**
     * @param report whether to show what changed, for changes that can do more than was asked
     */
    private void edit(String status, Edit edit, boolean report) {
        Deferred<PackEditor.Change> deferred = Deferreds.makeDeferred(executor.submit(() -> edit.run(editor)), executor)
                .handleAsync(change -> {
                    reload();
                    if (report && PackChangeDialog.showChange(dialog, describe(change))) {
                        try {
                            change.undo();
                        } catch (IOException e) {
                            SwingHelper.showErrorDialog(dialog, "Not everything could be put back. Look at the changes " +
                                    "in GitHub Desktop.", "Error", e);
                        }
                        reload();
                    }
                }, ex -> {}, SwingExecutor.INSTANCE);
        ProgressDialog.showProgress(dialog, deferred, new WaitProgress(status), "Changing the pack...", status);
        SwingHelper.addErrorDialogCallback(dialog, deferred);
    }

    private void reload() {
        try {
            showEntries(editor.list());
        } catch (IOException e) {
            SwingHelper.showErrorDialog(dialog, "The mods of this pack can't be read.", "Error", e);
        }
    }

    static String describe(PackEditor.Change change) {
        StringBuilder text = new StringBuilder();
        if (change.isEmpty()) text.append("Nothing changed: everything is up to date.\n");
        if (!change.getAdded().isEmpty()) {
            text.append("Added:\n");
            for (PackEditor.Entry entry : change.getAdded()) {
                text.append("  \u2022 ").append(entry.getTitle()).append(" (").append(entry.getMod().getFilename())
                        .append("), side: ").append(entry.getMod().getSide()).append("\n");
            }
        }
        if (!change.getRemoved().isEmpty()) {
            text.append("Removed:\n");
            for (PackEditor.Entry entry : change.getRemoved()) {
                text.append("  \u2022 ").append(entry.getTitle()).append("\n");
            }
        }
        if (!change.getChanged().isEmpty()) {
            text.append("Updated:\n");
            for (PackEditor.Entry entry : change.getChanged()) {
                text.append("  \u2022 ").append(entry.getTitle()).append(": ")
                        .append(change.getPrevious().get(entry.getPath()).getMod().getFilename())
                        .append(" \u2192 ").append(entry.getMod().getFilename()).append("\n");
            }
        }
        if (!change.getNotes().isEmpty()) {
            text.append("\nPlease check:\n");
            for (String note : change.getNotes()) text.append("  \u2022 ").append(note).append("\n");
        }
        if (!change.isEmpty()) {
            text.append("\nTest the pack, then commit the changes in GitHub Desktop.");
        }
        return text.toString();
    }

}
