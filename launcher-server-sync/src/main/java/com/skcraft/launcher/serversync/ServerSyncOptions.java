/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.serversync;

import com.beust.jcommander.Parameter;
import lombok.Data;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

@Data
public class ServerSyncOptions {

    @Parameter(names = "--manifest-url", required = true,
            description = "The URL of the modpack's server manifest, such as https://example.com/mypack-server.json")
    private String manifestUrl;

    @Parameter(names = "--dir", description = "The server folder (default: the current folder)")
    private File dir = new File(".");

    @Parameter(names = "--prune",
            description = "A folder, such as mods, in which every file that is not from the modpack is moved " +
                    "to a backup folder. Can be given more than once.")
    private List<String> pruneDirs = new ArrayList<String>();

    @Parameter(names = "--dry-run", description = "Only say what would change")
    private boolean dryRun;

    @Parameter(names = "--strict",
            description = "Fail if the modpack can't be checked, even if the server has files from an earlier sync")
    private boolean strict;

    @Parameter(names = {"--help", "-h"}, help = true)
    private boolean help;

}
