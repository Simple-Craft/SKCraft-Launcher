/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.creator.dialog;

import com.google.common.base.Strings;
import com.google.common.util.concurrent.ListeningExecutorService;
import com.skcraft.concurrency.Deferreds;
import com.skcraft.launcher.creator.model.creator.CreatorConfig;
import com.skcraft.launcher.creator.util.UploadClient;
import com.skcraft.launcher.persistence.Persistence;
import com.skcraft.launcher.swing.SwingHelper;
import com.skcraft.launcher.swing.TextFieldPopupMenu;
import com.skcraft.launcher.util.SwingExecutor;
import lombok.Getter;
import net.miginfocom.swing.MigLayout;

import javax.swing.*;
import java.awt.*;
import java.awt.event.KeyEvent;
import java.io.IOException;

/**
 * Where to upload mods that a program can't download, and with which token.
 */
@Getter
public class UploadSettingsDialog extends JDialog {

    /** A label only knows how high it has to be when its text has a fixed width. */
    private static final String TEXT_WIDTH = "<html><div style=\"width: 360px\">";

    private final JTextField urlText = new JTextField(40);
    private final JPasswordField tokenText = new JPasswordField(40);
    private final JLabel resultLabel = new JLabel(" ");
    private final JButton testButton = new JButton("Test");
    private final JButton saveButton = new JButton("Save");
    private final JButton cancelButton = new JButton("Cancel");

    private final CreatorConfig config;
    private final ListeningExecutorService executor;
    private boolean saved;

    private UploadSettingsDialog(Window parent, CreatorConfig config, String suggestedUrl, ListeningExecutorService executor) {
        super(parent, "Upload Settings", ModalityType.DOCUMENT_MODAL);
        this.config = config;
        this.executor = executor;
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        initComponents();
        urlText.setText(Strings.isNullOrEmpty(config.getUploadUrl()) ? Strings.nullToEmpty(suggestedUrl) : config.getUploadUrl());
        tokenText.setText(config.getUploadToken());
        pack();
        setLocationRelativeTo(parent);
    }

    private void initComponents() {
        urlText.setComponentPopupMenu(TextFieldPopupMenu.INSTANCE);
        tokenText.setComponentPopupMenu(TextFieldPopupMenu.INSTANCE);

        JPanel container = new JPanel(new MigLayout("insets dialog, fillx", "[][grow]"));
        container.add(new JLabel(TEXT_WIDTH + "Some mods can't be downloaded by a program, so the modpack's " +
                "server keeps a copy. To add one you need a token of your own, from the person who runs the " +
                "server. It is saved on this computer. Don't share it."), "span, wrap unrel");
        container.add(new JLabel("Address:"));
        container.add(urlText, "growx, wrap");
        container.add(new JLabel("Token:"));
        container.add(tokenText, "growx, wrap");
        container.add(resultLabel, "span, wrap unrel");
        container.add(testButton, "span, split 3, tag left, sizegroup bttn");
        container.add(saveButton, "tag ok, sizegroup bttn");
        container.add(cancelButton, "tag cancel, sizegroup bttn");
        add(container, BorderLayout.CENTER);

        getRootPane().setDefaultButton(saveButton);
        getRootPane().registerKeyboardAction(e -> cancelButton.doClick(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        cancelButton.addActionListener(e -> dispose());
        testButton.addActionListener(e -> test());
        saveButton.addActionListener(e -> save());
    }

    private String getToken() {
        return new String(tokenText.getPassword()).trim();
    }

    private void showResult(String text) {
        resultLabel.setText(TEXT_WIDTH + SwingHelper.htmlEscape(text));
        pack();
    }

    private void test() {
        String url = urlText.getText();
        String token = getToken();
        testButton.setEnabled(false);
        showResult("Testing...");
        Deferreds.makeDeferred(executor.submit(() -> new UploadClient(url, token).whoAmI()), executor)
                .handleAsync(name -> {
                    testButton.setEnabled(true);
                    showResult("It works. This is the token of " + name + ".");
                }, ex -> {
                    testButton.setEnabled(true);
                    showResult("It doesn't work: " + ex.getMessage());
                }, SwingExecutor.INSTANCE);
    }

    private void save() {
        String token = getToken();
        if (!token.isEmpty()) {
            try {
                new UploadClient(urlText.getText(), token);
            } catch (IOException e) {
                showResult(e.getMessage());
                return;
            }
        }
        config.setUploadUrl(urlText.getText().trim());
        config.setUploadToken(token);
        Persistence.commitAndForget(config);
        saved = true;
        dispose();
    }

    /**
     * @param suggestedUrl the address that the modpack's repository names, or null
     * @return true if the settings were saved
     */
    public static boolean showSettings(Window parent, CreatorConfig config, String suggestedUrl, ListeningExecutorService executor) {
        UploadSettingsDialog dialog = new UploadSettingsDialog(parent, config, suggestedUrl, executor);
        dialog.setVisible(true);
        return dialog.saved;
    }

}
