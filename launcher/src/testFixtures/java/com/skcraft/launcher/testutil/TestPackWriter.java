/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.testutil;

import com.google.common.io.Files;
import com.skcraft.launcher.model.modpack.PackedObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

/**
 * Writes pack files the simple way, for launcher tests that can't use the builder.
 * Objects are added in order, optionally with filler bytes between them.
 */
public class TestPackWriter {

    private final String name;
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private final Map<String, PackedObject> objects = new LinkedHashMap<String, PackedObject>();

    public TestPackWriter(String name) {
        this.name = name;
    }

    public String getName() {
        return name;
    }

    public PackedObject add(byte[] data, boolean deflate) throws IOException {
        String hash = TestFiles.sha1(data);
        byte[] stored = deflate ? deflate(data) : data;

        PackedObject object = new PackedObject(name, bytes.size(), stored.length, data.length,
                deflate ? PackedObject.COMPRESSION_DEFLATE : PackedObject.COMPRESSION_NONE);
        bytes.write(stored);
        objects.put(hash, object);
        return object;
    }

    /** Add bytes that belong to no object, to make gaps. */
    public void filler(int length) {
        for (int i = 0; i < length; i++) {
            bytes.write(0x5A);
        }
    }

    public Map<String, PackedObject> getObjects() {
        return objects;
    }

    public byte[] toByteArray() {
        return bytes.toByteArray();
    }

    public File writeTo(File dir) throws IOException {
        File file = new File(dir, name);
        file.getParentFile().mkdirs();
        Files.write(toByteArray(), file);
        return file;
    }

    public static byte[] deflate(byte[] data) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        DeflaterOutputStream deflater = new DeflaterOutputStream(out, new Deflater(Deflater.BEST_COMPRESSION));
        deflater.write(data);
        deflater.close();
        return out.toByteArray();
    }
}
