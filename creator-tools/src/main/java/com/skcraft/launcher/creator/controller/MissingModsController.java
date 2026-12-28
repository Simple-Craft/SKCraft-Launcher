/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.creator.controller;

import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.ListeningExecutorService;
import com.skcraft.launcher.builder.packwiz.MissingFilesException;
import com.skcraft.launcher.builder.packwiz.ModFetcher;
import com.skcraft.launcher.builder.packwiz.ModFetcher.MissingFileException;
import com.skcraft.launcher.creator.dialog.MissingModsDialog;
import com.skcraft.launcher.creator.model.creator.CreatorConfig;
import com.skcraft.launcher.creator.util.DownloadWatcher;
import com.skcraft.launcher.creator.util.UploadClient;
import com.skcraft.launcher.persistence.Persistence;
import com.skcraft.launcher.swing.SwingHelper;
import com.skcraft.launcher.util.SwingExecutor;
import lombok.extern.java.Log;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.function.DoubleConsumer;
import java.util.logging.Level;

/**
 * Lets a person download the mods that a program can't. Each one is put in the cache, where the
 * next try finds it, and is uploaded when it is certain that GitHub can't download it either.
 */
@Log
public class MissingModsController {

    private static final int STATUS_COLUMN = 2;
    private static final long SCAN_INTERVAL = 1000;

    private final MissingModsDialog dialog;
    private final List<MissingFileException> files;
    private final ModFetcher fetcher;
    private final CreatorConfig config;
    private final ListeningExecutorService executor;
    private final DefaultTableModel model = new DefaultTableModel(new String[]{"Mod", "File", "Status"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };

    private volatile File folder;
    private final boolean[] ready;
    private boolean finished;

    public MissingModsController(MissingModsDialog dialog, List<MissingFileException> files, ModFetcher fetcher,
                                 CreatorConfig config, ListeningExecutorService executor) {
        this.dialog = dialog;
        this.files = files;
        this.fetcher = fetcher;
        this.config = config;
        this.executor = executor;
        this.ready = new boolean[files.size()];
        this.folder = config.getDownloadsDir() != null ? new File(config.getDownloadsDir())
                : new File(System.getProperty("user.home"), "Downloads");
    }

    /**
     * Show an error, or let the person download the mods when that is what went wrong.
     *
     * @param retry does it again, once every mod is there
     */
    public static void handleErrors(Window parent, ListenableFuture<?> future, ModFetcher fetcher, CreatorConfig config,
                                    ListeningExecutorService executor, Runnable retry) {
        Futures.addCallback(future,
                new FutureCallback<Object>() {
                    @Override
                    public void onSuccess(Object result) {
                    }

                    @Override
                    public void onFailure(Throwable t) {
                        MissingFilesException missing = find(t);
                        if (missing == null) {
                            SwingHelper.addErrorDialogCallback(parent, future);
                        } else if (new MissingModsController(new MissingModsDialog(parent), missing.getFiles(), fetcher,
                                config, executor).show()) {
                            retry.run();
                        }
                    }
                }, SwingExecutor.INSTANCE);
    }

    /** The error to show this window for: without a mod page there is nothing to open. */
    private static MissingFilesException find(Throwable t) {
        for (; t != null; t = t.getCause()) {
            if (t instanceof MissingFilesException) {
                for (MissingFileException file : ((MissingFilesException) t).getFiles()) {
                    if (file.getProjectPage() != null) return (MissingFilesException) t;
                }
            }
        }
        return null;
    }

    /**
     * @return true if every mod is there now
     */
    public boolean show() {
        for (MissingFileException file : files) {
            model.addRow(new Object[]{file.getModName(), file.getFilename(), "To download"});
        }
        JTable table = dialog.getModsTable();
        table.setModel(model);
        int[] widths = {200, 300, 240};
        for (int i = 0; i < widths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        initListeners();
        table.setRowSelectionInterval(0, 0);
        showFolder();

        Future<?> watching = executor.submit(this::watch);
        dialog.setVisible(true);
        watching.cancel(true);
        return finished;
    }

    private void initListeners() {
        JTable table = dialog.getModsTable();
        table.getSelectionModel().addListSelectionListener(e -> updateButtons());
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && dialog.getDownloadButton().isEnabled()) dialog.getDownloadButton().doClick();
            }
        });
        dialog.getDownloadButton().addActionListener(e -> open(getSelected().getDownloadPage()));
        dialog.getPageButton().addActionListener(e -> open(getSelected().getProjectPage()));
        dialog.getFolderButton().addActionListener(e -> {
            JFileChooser chooser = new JFileChooser(folder);
            chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            chooser.setDialogTitle("Where does your browser put downloads?");
            if (chooser.showOpenDialog(dialog) == JFileChooser.APPROVE_OPTION) {
                folder = chooser.getSelectedFile();
                config.setDownloadsDir(folder.getAbsolutePath());
                Persistence.commitAndForget(config);
                showFolder();
            }
        });
        dialog.getContinueButton().addActionListener(e -> {
            finished = true;
            dialog.dispose();
        });
    }

    private void open(String url) {
        SwingHelper.openURL(url, dialog);
    }

    private void showFolder() {
        dialog.getFolderLabel().setText(folder.getAbsolutePath());
        dialog.getMessageLabel().setText(folder.isDirectory() ? " "
                : "This folder doesn't exist. Choose the one that your browser puts downloads in.");
    }

    private MissingFileException getSelected() {
        int row = dialog.getModsTable().getSelectedRow();
        return row >= 0 ? files.get(row) : null;
    }

    private void updateButtons() {
        MissingFileException selected = getSelected();
        dialog.getDownloadButton().setEnabled(selected != null && selected.getDownloadPage() != null);
        dialog.getPageButton().setEnabled(selected != null && selected.getProjectPage() != null);
    }

    /** Runs next to the window until every mod is there, or the window is closed. */
    private void watch() {
        DownloadWatcher watcher = new DownloadWatcher(files);
        int left = files.size();
        try {
            while (left > 0) {
                for (Map.Entry<MissingFileException, File> found : watcher.scan(folder).entrySet()) {
                    if (take(found.getKey(), found.getValue())) {
                        left--;
                    } else {
                        watcher.lookAgain(found.getKey(), found.getValue());
                    }
                }
                if (left > 0) Thread.sleep(SCAN_INTERVAL);
            }
        } catch (InterruptedException ignored) {
            // The window was closed
        } catch (RuntimeException e) {
            log.log(Level.WARNING, "Can't look for downloads anymore", e);
            SwingUtilities.invokeLater(() -> SwingHelper.showErrorDialog(dialog, "Looking for downloads stopped working. " +
                    "Close this window and try again.", "Error", e));
        }
    }

    private boolean take(MissingFileException missing, File file) throws InterruptedException {
        int row = files.indexOf(missing);
        try {
            setStatus(row, "Found. Copying...");
            File cached = fetcher.store(missing, file);
            setReady(row, missing.isBlocked() ? upload(row, missing, cached) : "Ready");
            return true;
        } catch (IOException e) {
            log.log(Level.WARNING, "Can't use " + file, e);
            setStatus(row, "Can't be used: " + e.getMessage());
            return false;
        }
    }

    /** Give the server a copy. Testing the pack also works without it, so a failure is only told. */
    private String upload(int row, MissingFileException missing, File file) throws InterruptedException {
        if (!config.canUpload()) return "Ready, but still to upload: no token";
        try {
            setStatus(row, "Uploading...");
            new UploadClient(config.getUploadUrl(), config.getUploadToken()).upload(file, missing.getHash(),
                    missing.getFilename(), new StatusProgress(row));
            return "Ready and uploaded";
        } catch (IOException e) {
            log.log(Level.WARNING, "Can't upload " + file, e);
            return "Ready, but still to upload: " + e.getMessage();
        }
    }

    /** Shows the percentage, and only when it changes. */
    private class StatusProgress implements DoubleConsumer {
        private final int row;
        private int shown = -1;

        private StatusProgress(int row) {
            this.row = row;
        }

        @Override
        public void accept(double progress) {
            int percent = (int) (progress * 100);
            if (percent == shown) return;
            shown = percent;
            setStatus(row, "Uploading: " + percent + "%");
        }
    }

    private void setStatus(int row, String status) {
        SwingUtilities.invokeLater(() -> model.setValueAt(status, row, STATUS_COLUMN));
    }

    private void setReady(int row, String status) {
        SwingUtilities.invokeLater(() -> {
            model.setValueAt(status, row, STATUS_COLUMN);
            ready[row] = true;
            int next = -1;
            for (int i = ready.length - 1; i >= 0; i--) {
                if (!ready[i]) next = i;
            }
            if (next >= 0) {
                if (dialog.getModsTable().getSelectedRow() == row) dialog.getModsTable().setRowSelectionInterval(next, next);
                return;
            }
            dialog.getContinueButton().setEnabled(true);
            dialog.getRootPane().setDefaultButton(dialog.getContinueButton());
            dialog.getMessageLabel().setText(MissingModsDialog.TEXT_WIDTH + "Every mod is there. If Check packs says on your pull " +
                    "request that it can't download one of them, select it in the Mods window and press Upload.");
        });
    }

}
