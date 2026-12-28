/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.creator.controller.task;

import com.skcraft.concurrency.ProgressObservable;
import com.skcraft.launcher.builder.packwiz.MaterializeOptions;
import com.skcraft.launcher.builder.packwiz.ModFetcher;
import com.skcraft.launcher.builder.packwiz.PackwizMaterializer;
import com.skcraft.launcher.builder.packwiz.PublishedPack;
import com.skcraft.launcher.creator.model.creator.Pack;
import com.skcraft.launcher.creator.model.creator.PackRepository;
import lombok.NonNull;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.Callable;

/**
 * Makes sure that {@link Pack#getProjectDir()} has the current files of a pack: for a
 * packwiz pack this downloads its mods. Other packs need nothing.
 */
public class PackPreparer implements Callable<Pack>, ProgressObservable {

    private final Pack pack;
    private final File cacheDir;
    private volatile PackwizMaterializer materializer;

    public PackPreparer(Pack pack) {
        this(pack, new MaterializeOptions().getCacheDir());
    }

    public PackPreparer(@NonNull Pack pack, @NonNull File cacheDir) {
        this.pack = pack;
        this.cacheDir = cacheDir;
    }

    @Override
    public Pack call() throws Exception {
        if (!pack.isPackwiz()) return pack;

        PackwizMaterializer materializer = new PackwizMaterializer(pack.getDirectory(), pack.getProjectDir(), cacheDir);
        configure(materializer.getModFetcher(), pack);
        this.materializer = materializer;
        materializer.materialize();
        return pack;
    }

    /** Get single mods of a pack, from the same places and the same cache. */
    public static ModFetcher createFetcher(@NonNull Pack pack) throws IOException {
        ModFetcher fetcher = PackwizMaterializer.createFetcher(new MaterializeOptions().getCacheDir());
        configure(fetcher, pack);
        return fetcher;
    }

    private static void configure(ModFetcher fetcher, Pack pack) throws IOException {
        PackRepository repository = PackRepository.find(pack.getDirectory());
        if (repository != null) {
            fetcher.setVendorUrl(repository.getVendorUrl());
            fetcher.setPublishedPack(new PublishedPack(repository.getPublishedUrl(), pack.getDirectory().getName()));
        }
    }

    @Override
    public double getProgress() {
        PackwizMaterializer materializer = this.materializer;
        return materializer != null ? materializer.getProgress() : -1;
    }

    @Override
    public String getStatus() {
        PackwizMaterializer materializer = this.materializer;
        return materializer != null ? materializer.getStatus() : "Reading the pack...";
    }

}
