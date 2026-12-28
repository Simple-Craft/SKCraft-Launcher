/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.creator.dialog;

import com.jidesoft.swing.SearchableUtils;
import com.jidesoft.swing.TableSearchable;
import com.skcraft.launcher.swing.DefaultTable;
import com.skcraft.launcher.swing.SwingHelper;
import lombok.Getter;
import net.miginfocom.swing.MigLayout;

import javax.swing.*;
import java.awt.*;
import java.awt.event.KeyEvent;

/**
 * The mods of a packwiz pack.
 */
@Getter
public class PackModsDialog extends JDialog {

    private final JTable modsTable = new DefaultTable();
    private final JLabel countLabel = new JLabel(" ");
    private final JButton addButton = new JButton("Add...");
    private final JButton addFileButton = new JButton("Add File...");
    private final JButton updateButton = new JButton("Update");
    private final JButton updateAllButton = new JButton("Update All");
    private final JButton removeButton = new JButton("Remove...");
    private final JComboBox<String> sideCombo = new JComboBox<String>(new String[]{"both", "client", "server"});
    private final JButton sideButton = new JButton("Set Side");
    private final JButton pinButton = new JButton("Pin");
    private final JButton unpinButton = new JButton("Unpin");
    private final JButton uploadButton = new JButton("Upload...");
    private final JButton closeButton = new JButton("Close");

    public PackModsDialog(Window parent, String title) {
        super(parent, "Mods - " + title, ModalityType.DOCUMENT_MODAL);
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        initComponents();
        pack();
        setLocationRelativeTo(parent);
    }

    private void initComponents() {
        modsTable.setAutoCreateRowSorter(true);
        modsTable.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        addFileButton.setToolTipText("Add a jar that isn't on Modrinth or CurseForge");
        updateButton.setToolTipText("Get the newest version of the selected mod for this pack");
        updateAllButton.setToolTipText("Get the newest version of every mod that isn't pinned");
        pinButton.setToolTipText("Leave the selected mods out of Update All");
        uploadButton.setToolTipText("Give the server a copy of a CurseForge mod that Check packs can't download");
        sideCombo.setToolTipText("client: only players get it. server: only servers get it.");

        JPanel container = new JPanel(new MigLayout("insets dialog, fill", "", "[][grow][]"));
        container.add(addButton, "split 11");
        container.add(addFileButton, "gapright unrel");
        container.add(updateButton);
        container.add(updateAllButton);
        container.add(removeButton, "gapright unrel");
        container.add(sideCombo);
        container.add(sideButton, "gapright unrel");
        container.add(pinButton);
        container.add(unpinButton, "gapright unrel");
        container.add(uploadButton, "wrap");
        container.add(SwingHelper.wrapScrollPane(modsTable), "grow, w 600:950, h 250:480, wrap");
        container.add(countLabel, "split 2, growx, pushx");
        container.add(closeButton);
        add(container, BorderLayout.CENTER);

        getRootPane().registerKeyboardAction(e -> closeButton.doClick(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        closeButton.addActionListener(e -> dispose());

        TableSearchable searchable = SearchableUtils.installSearchable(modsTable);
        searchable.setMainIndex(-1);
    }

    /** Give the columns widths that suit what is in them. */
    public void sizeColumns() {
        int[] widths = {230, 280, 90, 80, 60, 60, 60};
        for (int i = 0; i < widths.length; i++) {
            modsTable.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        }
    }

}
