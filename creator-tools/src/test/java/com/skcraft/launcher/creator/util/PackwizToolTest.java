/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.creator.util;

import com.google.common.hash.Hashing;
import com.skcraft.launcher.testutil.RangeHttpServer;
import com.skcraft.launcher.testutil.TestFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class PackwizToolTest {

    @TempDir File temp;

    @Test
    void downloadsOnceAndRefusesAnotherFile() throws Exception {
        byte[] program = "packwiz".getBytes("UTF-8");
        File web = new File(temp, "web");
        File data = new File(temp, "data");
        File published = TestFiles.write(new File(web, "packwiz-windows-amd64.exe"), program);

        try (RangeHttpServer server = new RangeHttpServer(web)) {
            Properties pinned = new Properties();
            pinned.setProperty("url", server.getBaseUrl().toString());
            pinned.setProperty("windows-amd64", Hashing.sha256().hashBytes(program).toString());

            File file = new PackwizTool(data, pinned, "windows-amd64").get();
            assertArrayEquals(program, TestFiles.read(file));
            assertTrue(file.getName().endsWith(".exe"));
            assertEquals(file, new PackwizTool(data, pinned, "windows-arm64").get());
            assertEquals(1, server.getRequests().size());

            // A damaged copy is replaced, but never by a file with another hash
            TestFiles.write(file, new byte[]{1});
            TestFiles.write(published, new byte[]{2});
            assertThrows(IOException.class, () -> new PackwizTool(data, pinned, "windows-amd64").get());
            TestFiles.write(published, program);
            assertArrayEquals(program, TestFiles.read(new PackwizTool(data, pinned, "windows-amd64").get()));
            assertEquals(1, new File(data, "tools").list().length, "no partial downloads are left");

            assertThrows(IOException.class, () -> new PackwizTool(data, pinned, "linux-amd64").get());
        }
    }

    @Test
    void knowsTheComputer() {
        assertEquals("windows-amd64", PackwizTool.platform("Windows 11", "amd64"));
        assertEquals("darwin-arm64", PackwizTool.platform("Mac OS X", "aarch64"));
        assertEquals("linux-amd64", PackwizTool.platform("Linux", "amd64"));
    }

}
