/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.discord;

import com.jagrosh.discordipc.IPCClient;
import com.jagrosh.discordipc.IPCListener;
import com.jagrosh.discordipc.entities.RichPresence;
import com.jagrosh.discordipc.entities.pipe.PipeStatus;
import com.jagrosh.discordipc.exceptions.NoDiscordClientException;
import com.skcraft.launcher.Instance;
import com.skcraft.launcher.Launcher;
import com.skcraft.launcher.util.SharedLocale;
import lombok.NonNull;
import lombok.extern.java.Log;

import java.time.OffsetDateTime;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

/**
 * Maintains a Discord Rich Presence for the launcher.
 *
 * <p>All IPC I/O and state is owned by a single-threaded daemon executor;
 * the public methods only enqueue tasks and are safe to call from any
 * thread. The service is entirely fail-safe: Discord being absent, a
 * missing client ID, or any pipe error only ever results in log entries,
 * never dialogs or launcher failures.</p>
 */
@Log
public class DiscordPresenceService {

    private static final long RECONCILE_INITIAL_DELAY_SECONDS = 15;
    private static final long RECONCILE_INTERVAL_SECONDS = 60;

    private final Launcher launcher;
    private final ScheduledExecutorService executor;

    // Read by the shutdown hook thread; otherwise touched only on the executor thread
    private volatile IPCClient client;

    // Fields below are touched only on the executor thread
    private PresenceState desiredState = PresenceState.idle();
    private boolean discordAbsenceLogged = false;
    private boolean badClientIdLogged = false;

    /**
     * Create the presence service.
     *
     * <p>Note: this runs as a {@link Launcher} field initializer, before the
     * launcher's properties and configuration are assigned, so it must not
     * read either — all such reads happen lazily inside executor tasks.</p>
     *
     * @param launcher the launcher
     */
    public DiscordPresenceService(@NonNull Launcher launcher) {
        this.launcher = launcher;

        this.executor = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, "Discord-RPC");
                thread.setDaemon(true);
                return thread;
            }
        });

        // Self-heals when Discord starts later or restarts mid-session
        executor.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                safeReconcile();
            }
        }, RECONCILE_INITIAL_DELAY_SECONDS, RECONCILE_INTERVAL_SECONDS, TimeUnit.SECONDS);

        // Best-effort cleanup; Discord clears the presence on pipe drop anyway
        Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
            @Override
            public void run() {
                IPCClient current = client;
                if (current != null) {
                    try {
                        current.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }, "Discord-RPC-Shutdown"));
    }

    /**
     * Show the idle ("in the launcher") presence.
     */
    public void setIdle() {
        setDesiredState(PresenceState.idle());
    }

    /**
     * Show a "playing" presence for the given instance, with the elapsed
     * time counting from now.
     *
     * @param instance the instance being played
     */
    public void setPlaying(@NonNull Instance instance) {
        setDesiredState(PresenceState.playing(instance.getTitle(),
                instance.getDiscordLargeImageKey(), instance.getDiscordSmallImageKey(),
                OffsetDateTime.now()));
    }

    /**
     * Re-apply the current desired state, honoring the enable toggle.
     * Called after the configuration changes so the toggle applies
     * immediately.
     */
    public void reapply() {
        executor.submit(new Runnable() {
            @Override
            public void run() {
                safeReconcile();
            }
        });
    }

    private void setDesiredState(final PresenceState state) {
        executor.submit(new Runnable() {
            @Override
            public void run() {
                desiredState = state;
                safeReconcile();
            }
        });
    }

    /**
     * Run {@link #reconcile()} with a catch-all so no failure ever
     * propagates. Executor thread only.
     */
    private void safeReconcile() {
        try {
            reconcile();
        } catch (Throwable t) {
            log.log(Level.FINE, "Discord presence update failed", t);
        }
    }

    /**
     * Bring the actual Discord presence in line with the desired state.
     * Executor thread only.
     */
    private void reconcile() {
        if (!launcher.getConfig().isDiscordEnabled()) {
            closeClient();
            return;
        }

        Long clientId = getClientId();
        if (clientId == null) {
            closeClient();
            return;
        }

        if (client == null || client.getStatus() != PipeStatus.CONNECTED) {
            closeClient();

            IPCClient newClient = new IPCClient(clientId);
            newClient.setListener(new IPCListener() {
                @Override
                public void onReady(IPCClient client) {
                    // Fires on the library's read thread — never touch state here
                    reapply();
                }
            });

            try {
                newClient.connect();
            } catch (NoDiscordClientException e) {
                if (!discordAbsenceLogged) {
                    discordAbsenceLogged = true;
                    log.info("Discord does not appear to be running; rich presence will appear once it is detected");
                } else {
                    log.log(Level.FINE, "Discord still not detected", e);
                }
                return;
            }

            client = newClient;
            discordAbsenceLogged = false;
            log.fine("Connected to Discord for rich presence");
        }

        pushPresence();
    }

    /**
     * Send the desired state as a rich presence. Executor thread only;
     * requires a connected client.
     */
    private void pushPresence() {
        RichPresence.Builder builder = new RichPresence.Builder();
        if (desiredState.playing) {
            builder.setDetails(SharedLocale.tr("discord.playing", desiredState.title));
            builder.setStartTimestamp(desiredState.start);
        } else {
            builder.setDetails(SharedLocale.tr("discord.idle"));
        }

        // Per-pack image keys from the pack manifest, falling back to the
        // launcher-wide defaults from launcher.properties
        String largeImageKey = firstNonEmpty(desiredState.largeImageKey, getProperty("discordLargeImageKey"));
        if (largeImageKey != null) {
            builder.setLargeImage(largeImageKey, desiredState.playing ? desiredState.title : getProperty("launcherShortname"));
        }
        String smallImageKey = firstNonEmpty(desiredState.smallImageKey, getProperty("discordSmallImageKey"));
        if (smallImageKey != null) {
            builder.setSmallImage(smallImageKey, getProperty("launcherShortname"));
        }

        client.sendRichPresence(builder.build());
    }

    /**
     * Read a launcher property, treating unset and blank as absent.
     * Executor thread only.
     *
     * @param key the property key
     * @return the trimmed value, or null
     */
    private String getProperty(String key) {
        String value = launcher.getProperties().getProperty(key);
        return firstNonEmpty(value, null);
    }

    private static String firstNonEmpty(String preferred, String fallback) {
        if (preferred != null && !preferred.trim().isEmpty()) {
            return preferred.trim();
        }
        return fallback;
    }

    /**
     * Close and discard the IPC client, if any. Dropping the pipe clears
     * the presence on Discord's side. Executor thread only.
     */
    private void closeClient() {
        IPCClient current = client;
        client = null;
        if (current != null) {
            try {
                current.close();
            } catch (Throwable t) {
                log.log(Level.FINE, "Failed to close Discord IPC client", t);
            }
        }
    }

    /**
     * Read the Discord application client ID lazily from the launcher
     * properties. Executor thread only.
     *
     * @return the client ID, or null if unset/invalid (feature disabled)
     */
    private Long getClientId() {
        String raw = launcher.getProperties().getProperty("discordClientId");
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            if (!badClientIdLogged) {
                badClientIdLogged = true;
                log.fine("Invalid discordClientId in launcher.properties; Discord rich presence disabled");
            }
            return null;
        }
    }

    /**
     * Immutable desired presence state.
     */
    private static class PresenceState {
        private final boolean playing;
        private final String title;
        private final String largeImageKey;
        private final String smallImageKey;
        private final OffsetDateTime start;

        private PresenceState(boolean playing, String title, String largeImageKey,
                              String smallImageKey, OffsetDateTime start) {
            this.playing = playing;
            this.title = title;
            this.largeImageKey = largeImageKey;
            this.smallImageKey = smallImageKey;
            this.start = start;
        }

        static PresenceState idle() {
            return new PresenceState(false, null, null, null, null);
        }

        static PresenceState playing(String title, String largeImageKey,
                                     String smallImageKey, OffsetDateTime start) {
            return new PresenceState(true, title, largeImageKey, smallImageKey, start);
        }
    }
}
