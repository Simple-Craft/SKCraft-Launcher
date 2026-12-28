/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.creator.model.swing;

import com.skcraft.launcher.builder.packwiz.PackEditor;
import com.skcraft.launcher.builder.packwiz.PackwizMod;

import javax.swing.table.AbstractTableModel;
import java.util.List;

/**
 * The .pw.toml files of a packwiz pack.
 */
public class PackModTableModel extends AbstractTableModel {

    private static final String[] COLUMNS = {"Name", "File", "Folder", "Source", "Side", "Optional", "Pinned"};

    private final List<PackEditor.Entry> entries;

    public PackModTableModel(List<PackEditor.Entry> entries) {
        this.entries = entries;
    }

    public PackEditor.Entry getEntry(int index) {
        return entries.get(index);
    }

    @Override
    public int getRowCount() {
        return entries.size();
    }

    @Override
    public int getColumnCount() {
        return COLUMNS.length;
    }

    @Override
    public String getColumnName(int column) {
        return COLUMNS[column];
    }

    @Override
    public Object getValueAt(int row, int column) {
        PackEditor.Entry entry = entries.get(row);
        PackwizMod mod = entry.getMod();
        switch (column) {
            case 0: return entry.getTitle();
            case 1: return mod.getFilename();
            case 2: return entry.getPath().substring(0, Math.max(0, entry.getPath().lastIndexOf('/')));
            case 3: return getSource(mod);
            case 4: return mod.getSide();
            case 5: return mod.isOptional() ? "yes" : "";
            case 6: return mod.isPin() ? "yes" : "";
            default: return null;
        }
    }

    private static String getSource(PackwizMod mod) {
        if (mod.getCurseforge() != null) return "CurseForge";
        return mod.getUpdate() != null && mod.getUpdate().getModrinth() != null ? "Modrinth" : "Link";
    }

}
