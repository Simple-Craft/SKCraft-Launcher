/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.creator.swing;

import com.google.common.base.Optional;
import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.skcraft.launcher.creator.util.CreatorUpdate;
import com.skcraft.launcher.swing.SwingHelper;
import com.skcraft.launcher.util.SwingExecutor;
import lombok.extern.java.Log;

import javax.swing.*;
import java.util.logging.Level;

/**
 * Opens the download page of a newer Creator Tools. Hidden when there is none.
 */
@Log
public class UpdateButton extends JButton {

    public UpdateButton() {
        super("Update Available");
        setVisible(false);
    }

    public void showWhenFound(ListenableFuture<Optional<CreatorUpdate>> check) {
        Futures.addCallback(check, new FutureCallback<Optional<CreatorUpdate>>() {
            @Override
            public void onSuccess(Optional<CreatorUpdate> found) {
                if (!found.isPresent()) return;
                CreatorUpdate update = found.get();
                setText("Update to " + update.getVersion());
                setToolTipText("Opens the download page of Creator Tools " + update.getVersion() + " in your browser");
                addActionListener(e -> SwingHelper.openURL(update.getPage(), UpdateButton.this));
                setVisible(true);
            }

            @Override
            public void onFailure(Throwable t) {
                // Being offline is no reason to bother anyone
                log.log(Level.WARNING, "Failed to check for a newer Creator Tools", t);
            }
        }, SwingExecutor.INSTANCE);
    }

}
