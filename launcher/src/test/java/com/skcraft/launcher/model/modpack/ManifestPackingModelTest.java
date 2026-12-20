/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.model.modpack;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.skcraft.launcher.Launcher;
import org.junit.jupiter.api.Test;

import java.net.URL;

import static org.junit.jupiter.api.Assertions.*;

class ManifestPackingModelTest {

    private final ObjectMapper mapper = new ObjectMapper()
            .setSerializationInclusion(JsonInclude.Include.NON_ABSENT); // as the builder writes it

    @Test
    void objectIndexRoundTripsThroughJson() throws Exception {
        Manifest manifest = new Manifest();
        manifest.setName("test");
        manifest.setPacksLocation("packs");
        manifest.getObjectIndex().put("abc", new PackedObject("p-1.pack", 10, 20, 30, PackedObject.COMPRESSION_DEFLATE));

        String json = mapper.writeValueAsString(manifest);
        JsonNode tree = mapper.readTree(json);
        JsonNode entry = tree.get("objectIndex").get("abc");
        assertEquals("p-1.pack", entry.get("pack").asText());
        assertEquals(10, entry.get("offset").asLong());
        assertEquals(20, entry.get("length").asLong());
        assertEquals(30, entry.get("size").asLong());
        assertEquals("deflate", entry.get("compression").asText());
        assertFalse(entry.has("deflated"), "helper getters must not be written");

        Manifest read = mapper.readValue(json, Manifest.class);
        assertEquals("packs", read.getPacksLocation());
        assertEquals(manifest.getObjectIndex(), read.getObjectIndex());
        assertTrue(read.findPackedObject("ABC").isDeflated());
    }

    @Test
    void oldManifestWithoutObjectIndexStillReads() throws Exception {
        String json = "{\"minimumVersion\":3,\"name\":\"old\",\"objectsLocation\":\"objects\"," +
                "\"tasks\":[{\"type\":\"file\",\"hash\":\"8c35\",\"location\":\"8c/35/8c35\",\"to\":\"config/forge.cfg\",\"size\":2526}]}";

        Manifest manifest = mapper.readValue(json, Manifest.class);

        assertNotNull(manifest.getObjectIndex());
        assertTrue(manifest.getObjectIndex().isEmpty());
        assertNull(manifest.findPackedObject("8c35"));
        assertNull(manifest.findPackedObject(null));
    }

    @Test
    void nullObjectIndexIsTreatedAsEmpty() throws Exception {
        Manifest manifest = mapper.readValue("{\"objectIndex\":null}", Manifest.class);
        assertNotNull(manifest.getObjectIndex());
    }

    @Test
    void unknownFieldsInPackedObjectsAreIgnored() throws Exception {
        PackedObject object = mapper.readValue(
                "{\"pack\":\"a.pack\",\"offset\":1,\"length\":2,\"size\":3,\"compression\":\"none\",\"future\":true}",
                PackedObject.class);
        assertEquals("a.pack", object.getPack());
        assertFalse(object.isDeflated());
    }

    @Test
    void urlsAreRelativeToTheManifest() throws Exception {
        Manifest manifest = new Manifest();
        manifest.setBaseUrl(new URL("https://cdn.test/modpacks/pack.json"));

        assertEquals(new URL("https://cdn.test/modpacks/packs/"), manifest.getPacksUrl());
        manifest.setPacksLocation("custom/packs");
        assertEquals(new URL("https://cdn.test/modpacks/custom/packs/"), manifest.getPacksUrl());

        manifest.setObjectsLocation("objects");
        assertEquals(new URL("https://cdn.test/modpacks/objects/"), manifest.getObjectsUrl());
        manifest.setObjectsLocation(null);
        assertEquals(manifest.getBaseUrl(), manifest.getObjectsUrl());

        manifest.setLibrariesLocation(null);
        assertNull(manifest.getLibrariesUrl());
        manifest.setLibrariesLocation("libraries");
        assertEquals(new URL("https://cdn.test/modpacks/libraries/"), manifest.getLibrariesUrl());
    }

    @Test
    void launcherUnderstandsWhatTheBuilderWrites() {
        assertTrue(Manifest.MIN_PROTOCOL_VERSION >= 4, "packed manifests need launchers that understand packs");
        assertTrue(Launcher.PROTOCOL_VERSION >= Manifest.MIN_PROTOCOL_VERSION);
        assertTrue(Launcher.PROTOCOL_VERSION >= PackageList.MIN_VERSION);
        assertEquals(Manifest.MIN_PROTOCOL_VERSION, PackageList.MIN_VERSION,
                "old launchers should be told to update at the package list already");
    }
}
