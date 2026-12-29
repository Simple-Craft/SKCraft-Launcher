/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import com.fasterxml.jackson.dataformat.toml.TomlMapper;
import com.skcraft.launcher.builder.packwiz.ModFetcher.MissingFileException;
import com.skcraft.launcher.testutil.TestFiles;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Gets missing mods with a stand-in for packwiz.
 */
class CurseforgeCheckTest {

    @TempDir File temp;
    private final Random random = new Random(3);
    private File pack;
    private File web;
    private ModFetcher fetcher;
    private CurseforgeCheck check;

    @BeforeEach
    void setUp() throws Exception {
        pack = new File(temp, "pack");
        web = new File(temp, "scripts/web");
        web.mkdirs();
        TestFiles.write(new File(pack, "pack.toml"), "name = \"Test\"\n".getBytes("UTF-8"));
        TestFiles.write(new File(pack, "index.toml"), "old\n".getBytes("UTF-8"));
        fetcher = new ModFetcher(new File(temp, "cache"));
        fetcher.setCurseforgeApiKey(null);
        check = new CurseforgeCheck(pack, new PackwizCommand(Arrays.asList(
                new File(System.getProperty("java.home"), "bin/java").getPath(), "-cp",
                System.getProperty("java.class.path"), FakePackwiz.class.getName(),
                web.getParentFile().getAbsolutePath())), fetcher);
    }

    private MissingFileException missing(String path, String filename, String side, byte[] data) throws Exception {
        File file = TestFiles.write(new File(pack, path), ("filename = \"" + filename + "\"\nside = \"" + side + "\"\n\n" +
                "[download]\nhash-format = \"sha1\"\nhash = \"" + TestFiles.sha1(data) + "\"\n" +
                "mode = \"metadata:curseforge\"\n\n[update]\n[update.curseforge]\nfile-id = 2\nproject-id = 1\n").getBytes("UTF-8"));
        PackwizMod mod = new TomlMapper().readValue(file, PackwizMod.class);
        return assertThrows(MissingFileException.class, () -> fetcher.fetch(mod, path));
    }

    private void assertCached(MissingFileException file, byte[] data) throws Exception {
        PackwizMod mod = new TomlMapper().readValue(new File(pack, file.getSource()), PackwizMod.class);
        assertArrayEquals(data, TestFiles.read(fetcher.fetch(mod, file.getSource())));
    }

    @Test
    void getsWhatProgramsMayDownload() throws Exception {
        byte[] first = TestFiles.randomBytes(random, 3000);
        byte[] second = TestFiles.randomBytes(random, 3000);
        MissingFileException mod = missing("mods/a.pw.toml", "a [1.21] (x).jar", "both", first);
        MissingFileException resources = missing("resourcepacks/b.pw.toml", "b.zip", "client", second);
        TestFiles.write(new File(web, "a [1.21] (x).jar"), first);
        TestFiles.write(new File(web, "b.zip"), second);

        assertTrue(check.fetch(Arrays.asList(mod, resources)).isEmpty());
        assertCached(mod, first);
        assertCached(resources, second);
        assertEquals("old\n", new String(TestFiles.read(new File(pack, "index.toml")), "UTF-8"), "the pack is not changed");
    }

    @Test
    void leavesBlockedModsToAPerson() throws Exception {
        byte[] data = TestFiles.randomBytes(random, 3000);
        MissingFileException blocked = missing("mods/a.pw.toml", "a (x).jar", "both", new byte[]{1});
        MissingFileException free = missing("mods/b.pw.toml", "b.jar", "both", data);
        TestFiles.write(new File(web, "b.jar"), data);

        assertEquals(Collections.singletonList(blocked), check.fetch(Arrays.asList(blocked, free)));
        assertCached(free, data);
        assertEquals(Collections.singletonList(blocked), check.fetch(Collections.singletonList(blocked)));
    }

    @Test
    void refusesOtherFiles() throws Exception {
        MissingFileException mod = missing("mods/a.pw.toml", "a.jar", "both", new byte[]{1});
        TestFiles.write(new File(web, "a.jar"), new byte[]{2});
        assertEquals(Collections.singletonList(mod), check.fetch(Collections.singletonList(mod)));
    }

    @Test
    void leavesEverythingWhenPackwizFails() throws Exception {
        MissingFileException mod = missing("mods/a.pw.toml", "a.jar", "both", new byte[]{1});
        assertTrue(web.delete());
        assertEquals(Collections.singletonList(mod), check.fetch(Collections.singletonList(mod)));
    }

}
