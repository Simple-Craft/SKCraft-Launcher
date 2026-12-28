/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.creator.dialog;

import com.skcraft.launcher.swing.SwingHelper;
import net.miginfocom.swing.MigLayout;

import javax.swing.*;
import java.awt.*;

/**
 * Shows what a change did to a pack, and can take it back.
 */
public class PackChangeDialog extends JDialog {

    private boolean undo;

    private PackChangeDialog(Window parent, String text) {
        super(parent, "What Changed", ModalityType.DOCUMENT_MODAL);
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);

        JTextArea textArea = new JTextArea(text, 18, 70);
        textArea.setEditable(false);
        textArea.setLineWrap(true);
        textArea.setWrapStyleWord(true);
        textArea.setFont(new JLabel().getFont());
        textArea.setCaretPosition(0);
        JButton keepButton = new JButton("Keep");
        JButton undoButton = new JButton("Undo");

        JPanel container = new JPanel(new MigLayout("insets dialog, fill", "", "[grow][]"));
        container.add(SwingHelper.wrapScrollPane(textArea), "grow, wrap");
        container.add(keepButton, "split 2, tag ok, sizegroup bttn");
        container.add(undoButton, "tag cancel, sizegroup bttn");
        add(container, BorderLayout.CENTER);
        getRootPane().setDefaultButton(keepButton);

        keepButton.addActionListener(e -> dispose());
        undoButton.addActionListener(e -> {
            undo = true;
            dispose();
        });
        pack();
        setLocationRelativeTo(parent);
    }

    /**
     * @return true if the change has to be undone
     */
    public static boolean showChange(Window parent, String text) {
        PackChangeDialog dialog = new PackChangeDialog(parent, text);
        dialog.setVisible(true);
        return dialog.undo;
    }

}
