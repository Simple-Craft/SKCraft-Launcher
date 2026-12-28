# Releasing a new launcher version

This covers shipping a new version of the **SGN Launcher** (the "fancy" launcher,
`launcher-fancy`) to players. Players never download the launcher jar themselves:
they run a small bootstrap (`SGN Launcher.exe`), which downloads the real launcher
and keeps it up to date.

## How players get updates

```
SGN Launcher.exe  (launcher-bootstrap, wrapped by Launch4j; rarely changes)
   │  first run: reads latestUrl → downloads the jar it points to
   ▼
launcher-fancy-<version>.jar  (stored in <home>/launcher/<timestamp>.jar)
   │  every start: reads selfUpdateUrl, compares versions,
   │  shows an "Update" button if latest.json has a newer one
   ▼
Player clicks Update → new jar downloaded → used on next start
```

Both URLs point to the same file:

| Setting | File | Value |
|---|---|---|
| `latestUrl` | `launcher-bootstrap/src/main/resources/com/skcraft/launcher/bootstrap.properties` | `https://sgn-mc-modpacks.b-cdn.net/sklauncher/launcher/latest.json` |
| `selfUpdateUrl` | `launcher/src/main/resources/com/skcraft/launcher/launcher.properties` | same |

`latest.json` looks like this:

```json
{
    "version": "1.3.0",
    "url": "https://sgn-mc-modpacks.b-cdn.net/sklauncher/launcher/versions/launcher-fancy-1.3.0.jar"
}
```

So **releasing a new version means uploading a new jar and pointing `latest.json` at it.**
The `.exe` only has to be rebuilt when the bootstrap itself changes (see
[below](#when-the-exe-needs-rebuilding)).

## Releasing with GitHub Actions (normal way)

The **Release launcher** workflow (`.github/workflows/release.yml`) does steps 3–8 of the
manual checklist below. To release:

1. Merge to `master` and bump the version in `build.gradle` (steps 1–2 below).
2. Tag that commit on `master` and push the tag:

   ```sh
   git checkout master && git pull
   git tag v1.3.1
   git push origin v1.3.1
   ```

3. In the repository's **Actions** tab, open the *Release launcher* run. Once the build job
   passes, **approve the deployment** to the `production` environment.
4. When it finishes, start an existing install and check the update appears (step 7).

The workflow:

- **Build job (no secrets):** refuses the tag if it doesn't match `build.gradle`'s version,
  if the commit isn't on `master`, if the version isn't newer than the live `latest.json`,
  or if `selfUpdateUrl` and the bootstrap's `latestUrl` differ. Then it builds, runs the
  tests, and checks the jar is the shadow jar.
- **Deploy job (after approval):** checks the version is still newer, then uploads
  `launcher-fancy-X.Y.Z.jar` to `versions/` and checks the CDN serves exactly that file.
  Only after that does it replace `latest.json` and confirm the change is live. Finally it
  creates a GitHub release with the jar attached, along with the two modpack tools
  (`launcher-builder` and `launcher-server-sync`), Creator Tools, the packwiz builds that
  Creator Tools downloads, and `SHA256SUMS.txt`. The modpack repository, the game servers
  and the people who change packs download those; see [PACKS.md](PACKS.md).

If a run fails before *Point latest.json at the new jar*, players are unaffected. Fix the
problem and re-run the failed job, or delete the tag and push it again.

### One-time setup

In the repository's **Settings → Environments → production**:

- **Required reviewers:** yourself, so every release waits for your approval.
- **Deployment branches and tags:** only tags matching `v*.*.*`.
- **Environment variable** `BUNNY_STORAGE_URL` = `https://ny.storage.bunnycdn.com/sgn-mc-modpacks`
- **Environment secret** `BUNNY_STORAGE_PASSWORD` = Bunny dashboard → Storage → *sgn-mc-modpacks* →
  FTP & API Access → **Password** (not the read-only one, and not the account API key)

These are environment settings rather than repository ones, so only the approved deploy job
can read them.

The workflow reads the public URLs from `selfUpdateUrl` in `launcher.properties`, so the
CDN folder layout is defined in one place.

## Manual checklist

Use this if GitHub Actions is unavailable, or to understand what the workflow does.

### 1. Get the code onto `master`

Release from `master` so the shipped jar matches what's in Git. Merge the feature
branch first and make sure the **Tests** GitHub Actions run passed on it.

### 2. Bump the version

The version is set in one place, the root `build.gradle`:

```groovy
subprojects {
    group = 'com.skcraft'
    version = '1.3.0'   // ← here
```

Commit it as `Bump launcher version to X.Y.Z`. The build copies the version into the
launcher's `launcher.properties`, which is what the launcher compares against `latest.json`.

The new version must be **strictly greater** than the one in the live `latest.json`
(compared Maven-style, so `1.10.0` > `1.9.0`). Otherwise nobody is offered the update.
Republishing the same version number does nothing for players who already have it.

### 3. Build

Needs a JDK 8 (Gradle's toolchain is pinned to Java 8):

```sh
./gradlew clean build          # or build.bat / build.sh
```

The file to ship is:

```
launcher-fancy/build/libs/launcher-fancy-X.Y.Z.jar
```

That's the shadow ("fat") jar. It bundles the base `launcher` module and FlatLaf.
Don't ship `launcher/build/libs/launcher-X.Y.Z.jar`: that's the plain, unthemed launcher.

### 4. Smoke test locally

```sh
java -jar launcher-fancy/build/libs/launcher-fancy-X.Y.Z.jar
```

Check that it starts, that the window title shows the new version, that you can log
in, that the modpack list loads, and that a pack can update and launch. To test without
touching your real install, add `--portable --dir run` to use the `run/` folder instead.

### 5. Upload the jar

Upload the jar to the BunnyCDN storage zone, keeping the existing naming:

```
sklauncher/launcher/versions/launcher-fancy-X.Y.Z.jar
```

Check that it downloads: open
`https://sgn-mc-modpacks.b-cdn.net/sklauncher/launcher/versions/launcher-fancy-X.Y.Z.jar`
in a browser.

**Leave older jars in place.** Each version gets a new filename, so nothing goes stale in
the CDN cache. Keeping old jars also makes rolling back a one-line change.

### 6. Update `latest.json`

Edit `sklauncher/launcher/latest.json` on the CDN so it has the new `version` and `url`.
This is the step that actually releases the version. Every launcher that starts after
it will see the update.

- The URL must point to a plain `.jar`. The old `.jar.pack` (pack200) format in
  `sample-files/upload/latest.json` no longer works; the bootstrap refuses it.
- `latest.json` is currently served with `Cache-Control: max-age=0` (the CDN bypasses its
  cache), so the change is live right away. If that ever changes, purge the file in the
  Bunny dashboard after editing it.

Verify:

```sh
curl https://sgn-mc-modpacks.b-cdn.net/sklauncher/launcher/latest.json
```

### 7. Check the update in a real install

Start the launcher you already had installed. It should show the update button. Click
it, restart, and confirm the window title shows the new version.

### 8. Tag the release

```sh
git tag vX.Y.Z
git push origin vX.Y.Z
```

Pushing the tag also starts the release workflow. Because `latest.json` already lists this
version, the workflow stops at its version check without changing anything, so that
failed run is expected.

## Rolling back

Point `latest.json` back at the previous jar **and give it a version higher than the
broken one**. Launchers only move forward, so re-listing `1.2.1` won't replace `1.3.0` for
players who already updated. Either:

- release a fixed `X.Y.Z+1`, or
- temporarily list the old jar's URL under a new, higher version number.

## Launcher protocol version vs. modpacks

Modpack files are tied to a **protocol version** (`Launcher.PROTOCOL_VERSION`, now `4`).
`packages.json` and each pack manifest built with the current tools have `minimumVersion: 4`.
A launcher with an older protocol shows *"Please download a new version of the launcher…"*
instead of the packs.

So when a release raises the protocol version (as 1.3.0 did, with pack-file distribution):

1. Release the launcher first (steps 1–7).
2. Wait until most players have updated. The update check runs even when the pack list
   fails to load, so players stuck on an older version still see the update button.
3. Only then rebuild and upload modpacks with the new Creator Tools.

Releases that don't change `PROTOCOL_VERSION` can go out in any order with pack updates.

For modpacks that are built from the modpack repository ([PACKS.md](PACKS.md)), step 3 is
raising `tools.version` in that repository's `config.json`. Before doing so, also replace
`pack-sync.jar` on each game server with the new `launcher-server-sync` jar: an older one
refuses a manifest with a newer protocol version.

## When the `.exe` needs rebuilding

Players keep the same `SGN Launcher.exe` across launcher updates. Rebuild and redistribute
it only if you change something in `launcher-bootstrap`, for example:

- `bootstrap.properties` (home folder names, `launcherClass`, `latestUrl`)
- bootstrap code (`Bootstrap.java`, its downloader, its UI)
- the icon

Otherwise, skip this section.

To rebuild:

1. `./gradlew :launcher-bootstrap:build` produces
   `launcher-bootstrap/build/libs/launcher-bootstrap-X.Y.Z.jar`.
2. Open `launcher-bootstrap/launch4j.xml` in [Launch4j](https://launch4j.sourceforge.net/).
   Make sure `<jar>` points to the jar you just built. **Your local config (it is not in Git) still
   references `launcher-bootstrap-1.0.jar`, which is from before the version bumps, so
   update it.** Then build the wrapper (output: `SGN Launcher new.exe`).
3. Test the new exe on a machine (or user account) **without** an existing install, so the
   first-run download from `latestUrl` is exercised.
4. Replace the exe wherever players download it from.

Bootstrap changes reach only players who download the new exe. Players on older exes keep
running the old bootstrap code, though they still receive launcher (jar) updates through
`latest.json`.
