/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.install;

import com.skcraft.concurrency.ProgressObservable;
import com.skcraft.launcher.install.packed.PackedObjectHandle;
import com.skcraft.launcher.model.modpack.PackedObject;

import java.io.File;
import java.net.URL;
import java.util.List;


public interface Downloader extends ProgressObservable {

    File download(List<URL> urls, String key, long size, String name);

    File download(URL url, String key, long size, String name);

    /**
     * Queue the download of an object stored in a pack file.
     *
     * <p>Objects are keyed by hash: asking for the same hash again returns the same
     * handle with one more reference taken, and downloads it only once.</p>
     *
     * @param packsUrl the base URL of the pack files
     * @param hash the SHA-1 of the object
     * @param object where the object is stored
     * @param name a name to show while downloading
     * @return a handle to the file the object will be written to, with a reference taken
     */
    PackedObjectHandle downloadPacked(URL packsUrl, String hash, PackedObject object, String name);
}
