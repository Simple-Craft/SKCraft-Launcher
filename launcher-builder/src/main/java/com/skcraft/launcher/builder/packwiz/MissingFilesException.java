/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import lombok.Getter;

import java.io.IOException;
import java.util.List;

/**
 * The mods of a pack that no source had, so a person has to download them.
 */
@Getter
public class MissingFilesException extends IOException {

    private final List<ModFetcher.MissingFileException> files;

    public MissingFilesException(List<ModFetcher.MissingFileException> files, String message) {
        super(message);
        this.files = files;
    }

}
