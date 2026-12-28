/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.creator.dialog;

import com.skcraft.launcher.swing.TextFieldPopupMenu;
import net.miginfocom.swing.MigLayout;

import javax.swing.*;
import java.awt.*;
import java.awt.event.KeyEvent;

/**
 * Asks what is needed to add a jar that isn't on a mod site.
 */
public class AddFileDialog extends JDialog {

    private final JTextField nameText = new JTextField(30);
    private final JComboBox<String> sideCombo = new JComboBox<String>(new String[]{"both", "client", "server"});
    private boolean accepted;

    public AddFileDialog(Window parent, String filename, String name) {
        super(parent, "Add File", ModalityType.DOCUMENT_MODAL);
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        nameText.setText(name);
        nameText.setComponentPopupMenu(TextFieldPopupMenu.INSTANCE);
        sideCombo.setToolTipText("client: only players get it. server: only servers get it.");
        JButton addButton = new JButton("Upload and Add");
        JButton cancelButton = new JButton("Cancel");

        JPanel container = new JPanel(new MigLayout("insets dialog, fillx", "[][grow]"));
        container.add(new JLabel("File:"));
        container.add(new JLabel(filename), "wrap");
        container.add(new JLabel("Name:"));
        container.add(nameText, "growx, wrap");
        container.add(new JLabel("Side:"));
        container.add(sideCombo, "wrap unrel");
        container.add(new JLabel("<html><div style=\"width: 330px\">The file is uploaded, and anyone can download it from " +
                "then on. Only add a mod that you may share.<br><br>To replace an older version of a file that " +
                "you added before, use the same name.</div>"), "span, wrap unrel");
        container.add(addButton, "span, split 2, tag ok");
        container.add(cancelButton, "tag cancel");
        add(container, BorderLayout.CENTER);

        getRootPane().setDefaultButton(addButton);
        getRootPane().registerKeyboardAction(e -> dispose(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        cancelButton.addActionListener(e -> dispose());
        addButton.addActionListener(e -> {
            if (getModName().isEmpty()) {
                nameText.requestFocusInWindow();
                return;
            }
            accepted = true;
            dispose();
        });
        pack();
        setLocationRelativeTo(parent);
    }

    /**
     * @return true if the file has to be added
     */
    public boolean ask() {
        setVisible(true);
        return accepted;
    }

    public String getModName() {
        return nameText.getText().trim();
    }

    public String getSide() {
        return (String) sideCombo.getSelectedItem();
    }

}
