/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.creator.util;

import com.google.common.base.Optional;
import com.skcraft.launcher.creator.Creator;
import com.skcraft.launcher.testutil.RangeHttpServer;
import com.skcraft.launcher.testutil.TestFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class CreatorUpdateTest {

    private static final String PAGE = "https://github.com/example/launcher/releases/tag/v1.10.0";

    @TempDir File temp;

    @Test
    void findsOnlyANewerReleaseThatHasCreatorTools() throws Exception {
        try (RangeHttpServer server = new RangeHttpServer(temp)) {
            release("v1.10.0", "launcher-fancy-1.10.0.jar", "creator-tools-1.10.0.jar");
            Optional<CreatorUpdate> update = CreatorUpdate.check(server.url("latest"), "1.9.0");
            assertEquals("1.10.0", update.get().getVersion());
            assertEquals(PAGE, update.get().getPage().toString());

            assertFalse(CreatorUpdate.check(server.url("latest"), "1.10.0").isPresent());
            assertFalse(CreatorUpdate.check(server.url("latest"), "1.11.0").isPresent());

            release("v1.10.0", "launcher-fancy-1.10.0.jar");
            assertFalse(CreatorUpdate.check(server.url("latest"), "1.9.0").isPresent());

            assertThrows(IOException.class, () -> CreatorUpdate.check(server.url("missing"), "1.9.0"));
        }
    }

    @Test
    void knowsItsOwnVersion() throws Exception {
        Properties properties = new Properties();
        try (InputStream in = Creator.class.getResourceAsStream("creator.properties")) {
            properties.load(in);
        }
        // The same numbers as the release tags, or the comparison means nothing
        assertTrue(properties.getProperty("version").matches("\\d+\\.\\d+\\.\\d+"), properties.getProperty("version"));
        assertTrue(properties.getProperty("latestReleaseUrl").startsWith("https://"));
    }

    private void release(String tag, String... files) throws IOException {
        StringBuilder assets = new StringBuilder();
        for (String file : files) {
            assets.append(assets.length() > 0 ? "," : "").append("{\"name\":\"").append(file).append("\",\"size\":1}");
        }
        String json = "{\"id\":1,\"tag_name\":\"" + tag + "\",\"html_url\":\"" + PAGE + "\",\"assets\":[" + assets + "]}";
        TestFiles.write(new File(temp, "latest"), json.getBytes("UTF-8"));
    }

}
