/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.creator.dialog;

import com.skcraft.launcher.swing.DefaultTable;
import com.skcraft.launcher.swing.SwingHelper;
import lombok.Getter;
import net.miginfocom.swing.MigLayout;

import javax.swing.*;
import java.awt.*;
import java.awt.event.KeyEvent;

/**
 * Lists the mods that a person has to download with a browser.
 */
@Getter
public class MissingModsDialog extends JDialog {

    /** A label only knows how high it has to be when its text has a fixed width. */
    public static final String TEXT_WIDTH = "<html><div style=\"width: 540px\">";

    private final JTable modsTable = new DefaultTable();
    private final JButton downloadButton = new JButton("Download in Browser");
    private final JButton pageButton = new JButton("Open Mod Page");
    private final JLabel folderLabel = new JLabel();
    private final JButton folderButton = new JButton("Change...");
    private final JLabel messageLabel = new JLabel(" ");
    private final JButton continueButton = new JButton("Continue");
    private final JButton cancelButton = new JButton("Cancel");

    public MissingModsDialog(Window parent) {
        super(parent, "Mods to Download", ModalityType.DOCUMENT_MODAL);
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        initComponents();
        pack();
        setLocationRelativeTo(parent);
    }

    private void initComponents() {
        modsTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        pageButton.setToolTipText("If the download page doesn't exist: find the file with this name on the mod's page");
        continueButton.setEnabled(false);

        JPanel container = new JPanel(new MigLayout("insets dialog, fill, wrap 1", "", "[][grow][][][]"));
        container.add(new JLabel(TEXT_WIDTH + "These mods could not be downloaded automatically. Download each " +
                "one with your browser. It is recognized when it is in the folder below, and your download stays there."),
                "growx");
        container.add(SwingHelper.wrapScrollPane(modsTable), "grow, w 500:760, h 150:260");
        container.add(downloadButton, "split 2");
        container.add(pageButton);
        container.add(new JLabel("Watching:"), "split 3");
        container.add(folderLabel, "growx, pushx, wmin 0");
        container.add(folderButton);
        container.add(messageLabel, "growx, hmin 34");
        container.add(continueButton, "split 2, tag ok, sizegroup bttn");
        container.add(cancelButton, "tag cancel, sizegroup bttn");
        add(container, BorderLayout.CENTER);

        getRootPane().setDefaultButton(downloadButton);
        getRootPane().registerKeyboardAction(e -> cancelButton.doClick(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        cancelButton.addActionListener(e -> dispose());
    }

}
