/*
 * Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.creator.util;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.google.common.base.Optional;
import com.skcraft.launcher.creator.Creator;
import com.skcraft.launcher.selfupdate.ComparableVersion;
import com.skcraft.launcher.util.HttpRequest;
import lombok.AccessLevel;
import lombok.Data;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.java.Log;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * A newer Creator Tools that can be downloaded from the page of a GitHub release.
 */
@Log
@Getter
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public class CreatorUpdate {

    private final String version;
    private final URL page;

    /**
     * Ask GitHub whether the latest release has a newer Creator Tools than this one.
     */
    public static Optional<CreatorUpdate> check() throws IOException, InterruptedException {
        Properties properties = new Properties();
        try (InputStream in = Creator.class.getResourceAsStream("creator.properties")) {
            properties.load(in);
        }
        return check(new URL(properties.getProperty("latestReleaseUrl")), properties.getProperty("version"));
    }

    static Optional<CreatorUpdate> check(URL url, String current) throws IOException, InterruptedException {
        Release release = HttpRequest.get(url)
                .execute()
                .expectResponseCode(200)
                .returnContent()
                .asJson(Release.class);

        String latest = release.getTag().replaceFirst("^v", "");
        log.info("The latest release is " + latest + ", this is " + current);

        // A release that was made by hand may not have Creator Tools
        boolean included = false;
        for (Asset asset : release.getAssets()) {
            included |= asset.getName().equals("creator-tools-" + latest + ".jar");
        }
        if (!included || new ComparableVersion(latest).compareTo(new ComparableVersion(current)) <= 0) {
            return Optional.absent();
        }
        return Optional.of(new CreatorUpdate(latest, release.getPage()));
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    private static class Release {
        @JsonProperty("tag_name") private String tag;
        @JsonProperty("html_url") private URL page;
        private List<Asset> assets = new ArrayList<>();
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    private static class Asset {
        private String name;
    }

}
