/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packing;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.skcraft.launcher.model.modpack.PackedObject;
import lombok.Data;

import java.util.Map;
import java.util.TreeMap;

/**
 * Every object packed so far, kept next to the pack files between builds.
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class PackIndex {

    private int version = 1;
    /** Objects by SHA-1. */
    private Map<String, PackedObject> objects = new TreeMap<String, PackedObject>();

    public void setObjects(Map<String, PackedObject> objects) {
        this.objects = objects != null ? new TreeMap<String, PackedObject>(objects) : new TreeMap<String, PackedObject>();
    }

}
