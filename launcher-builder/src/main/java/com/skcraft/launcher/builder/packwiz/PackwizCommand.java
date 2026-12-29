/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.builder.packwiz;

import com.google.common.base.Charsets;
import com.google.common.base.Joiner;
import lombok.Data;
import lombok.NonNull;
import lombok.extern.java.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

/**
 * Runs the packwiz program in a pack folder.
 */
@Log
public class PackwizCommand {

    private final List<String> program;

    public PackwizCommand(@NonNull File executable) {
        this(Collections.singletonList(executable.getAbsolutePath()));
    }

    PackwizCommand(@NonNull List<String> program) {
        this.program = program;
    }

    /** What packwiz did. */
    @Data
    static class Result {
        /** 0 when it did what it was asked to. */
        private final int code;
        /** The lines that it printed. */
        private final List<String> lines;
    }

    /**
     * Run packwiz, answering yes to its questions.
     *
     * @return the lines that it printed
     * @throws IOException if it failed, with what it printed last
     */
    public List<String> run(@NonNull File packDir, String... args) throws IOException, InterruptedException {
        Result result = execute(packDir, args);
        List<String> lines = result.getLines();
        if (result.getCode() != 0) {
            List<String> last = lines.subList(Math.max(0, lines.size() - 5), lines.size());
            throw new IOException("packwiz could not do this: " +
                    (last.isEmpty() ? "it stopped with code " + result.getCode() : Joiner.on('\n').join(last)));
        }
        return lines;
    }

    /**
     * Run packwiz, answering yes to its questions, when it isn't an error that it fails.
     */
    Result execute(@NonNull File packDir, String... args) throws IOException, InterruptedException {
        List<String> command = new ArrayList<String>(program);
        command.addAll(Arrays.asList(args));
        command.add("-y");
        log.info("Running packwiz " + Joiner.on(' ').join(args));

        final Process process = new ProcessBuilder(command).directory(packDir).redirectErrorStream(true).start();
        try {
            process.getOutputStream().close();
            // On a thread of its own, as reading can't be interrupted
            FutureTask<List<String>> reader = new FutureTask<List<String>>(new Callable<List<String>>() {
                @Override
                public List<String> call() throws IOException {
                    List<String> lines = new ArrayList<String>();
                    BufferedReader in = new BufferedReader(
                            new InputStreamReader(process.getInputStream(), Charsets.UTF_8));
                    String line;
                    while ((line = in.readLine()) != null) {
                        // Without the codes that move the cursor for its progress bar
                        line = line.replaceAll("\u001b\\[[0-9;?]*[A-Za-z]", "").trim();
                        if (line.isEmpty() || line.contains("% [")) continue;
                        log.info("packwiz: " + line);
                        lines.add(line);
                    }
                    return lines;
                }
            });
            Thread thread = new Thread(reader, "packwiz output");
            thread.setDaemon(true);
            thread.start();

            List<String> lines = reader.get();
            return new Result(process.waitFor(), lines);
        } catch (ExecutionException e) {
            throw new IOException("Could not read what packwiz printed", e.getCause());
        } finally {
            process.destroy();
        }
    }

}
