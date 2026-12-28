/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.creator.dialog;

import com.skcraft.launcher.swing.DefaultTable;
import com.skcraft.launcher.swing.SwingHelper;
import com.skcraft.launcher.swing.TextFieldPopupMenu;
import lombok.Getter;
import net.miginfocom.swing.MigLayout;

import javax.swing.*;
import java.awt.*;
import java.awt.event.KeyEvent;

/**
 * Finds a mod to add to a pack.
 */
@Getter
public class AddModDialog extends JDialog {

    private final JTextField searchText = new JTextField(40);
    private final JComboBox<String> typeCombo = new JComboBox<String>(
            new String[]{"Mods", "Resource packs", "Shader packs"});
    private final JButton searchButton = new JButton("Search");
    private final JTable resultsTable = new DefaultTable();
    private final JLabel messageLabel = new JLabel("Search Modrinth, or paste a link from Modrinth or CurseForge.");
    private final JComboBox<Object> versionCombo = new JComboBox<Object>();
    private final JButton addButton = new JButton("Add");
    private final JButton curseforgeButton = new JButton("Add from CurseForge");
    private final JButton cancelButton = new JButton("Cancel");

    public AddModDialog(Window parent, String versions) {
        super(parent, "Add Mod for " + versions, ModalityType.DOCUMENT_MODAL);
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        initComponents();
        pack();
        setLocationRelativeTo(parent);
    }

    private void initComponents() {
        searchText.setComponentPopupMenu(TextFieldPopupMenu.INSTANCE);
        addButton.setEnabled(false);
        curseforgeButton.setVisible(false);

        JPanel container = new JPanel(new MigLayout("insets dialog, fill, hidemode 3", "[][grow]", "[][][grow][][]"));
        container.add(searchText, "span, split 3, growx, pushx");
        container.add(typeCombo);
        container.add(searchButton, "wrap");
        container.add(messageLabel, "span, growx, wrap");
        container.add(SwingHelper.wrapScrollPane(resultsTable), "span, grow, w 500:800, h 200:320, wrap");
        container.add(new JLabel("Version:"));
        container.add(versionCombo, "growx, wrap");
        container.add(curseforgeButton, "span, split 3, tag left");
        container.add(addButton, "tag ok, sizegroup bttn");
        container.add(cancelButton, "tag cancel, sizegroup bttn");
        add(container, BorderLayout.CENTER);

        getRootPane().setDefaultButton(searchButton);
        getRootPane().registerKeyboardAction(e -> cancelButton.doClick(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        cancelButton.addActionListener(e -> dispose());
    }

}
