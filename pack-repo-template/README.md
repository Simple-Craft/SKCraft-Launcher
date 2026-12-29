# Modpacks

This repository holds the modpacks of the SGN Launcher. A change to a modpack is a
pull request. When it is merged, GitHub builds the modpack and publishes it:
players get the new version the next time they open the launcher, and the game
server gets it the next time it starts.

No mod jars are stored here. Each mod is a small text file that says where to
download it and what its hash is. The files are in [packwiz](https://packwiz.infra.link/)
format, and packwiz is the tool for adding, updating and removing mods.

```
packs/
  <pack name>/            one folder per modpack; the folder name is the pack's name in URLs
    pack.toml             name, version, Minecraft version, mod loader version
    index.toml            packwiz's own list of the files; it keeps this up to date
    modpack.json          launcher settings: title, memory flags, files that players may change
    mods/*.pw.toml        one file per mod
    config/, kubejs/ ...  every other file is put in the game folder as it is
    _CLIENT/              files that only players get
    _SERVER/              files that only the server gets
listing.json              which modpacks the launcher shows, and in what order
config.json               where to publish, and which version of the build tool to use
scripts/packs.py          builds and publishes; the workflows in .github/workflows run it
```

## Changing a modpack without the command line

You need [GitHub Desktop](https://desktop.github.com/), Java, and `creator-tools-<version>.jar`
from the [launcher's releases](https://github.com/Simple-Craft/SKCraft-Launcher/releases).
When a newer version is out, Creator Tools shows an **Update** button that opens its download
page. Use the new file instead of the old one; your settings are kept.

Once: in GitHub Desktop, choose **File > Clone repository** and pick this repository. Then
open Creator Tools, press **Open Workspace** and choose the folder of the clone. Press **Add
Existing** and choose `packs/<pack name>`.

For each change:

1. In GitHub Desktop, choose `main`, press **Fetch origin** and then **Pull origin**. Then make a
   branch with **Branch > New branch**.
2. In Creator Tools, select the pack and press **Mods**. Add, update or remove mods. Afterwards
   it lists everything that changed, with what a mod brought along. **Undo** takes it all back.
3. Press **Test** to play the pack. The first time, this downloads every mod.
4. In GitHub Desktop, look at the changed files, write what you did, and press **Commit**, **Publish
   branch** and **Create Pull Request**.
5. On the pull request's page, wait for **Check packs** and read its summary: what players and
   the server get. Once someone merges it, the pack is published.

To add a mod, search for it, or paste the link of its page. Creator Tools looks on Modrinth
first, also for a CurseForge link, because a program can download every file from there.

**Update All** updates every mod that isn't pinned, which can be a lot at once. Read the list
and test the pack well, or update mods one by one. Pin a mod that has to keep its version.

The first time, a virus scanner can hold packwiz up for a few minutes.

### Your own jar, or one that is on no mod site

In the **Mods** window, press **Add File** and choose the jar. Creator Tools uploads it and adds
it to the pack, so you need an upload token (see below). To replace it with a newer version, add
the new jar with the same name. Never put the jar itself in the pack folder: Git ignores it there,
so the pack would be built without it.

Anyone can download the file after that. Only add mods that you may share.

### When a mod has to be downloaded with a browser

Some authors on CurseForge don't let programs download their mods. When you press **Test**,
Creator Tools lists the new mods that it can't get. Select one, press **Download in Browser**, and
download the file. Creator Tools recognizes it in your Downloads folder and uploads a copy to the
server, as GitHub can't download the mod either. When all of them are there, press **Continue**.

To upload you need a token of your own. Ask a maintainer for one, and fill it in under **Tools >
Upload Settings**, or when you press **Upload** in the list of mods. This is only needed once. Keep
the token to yourself.

If **Check packs** says on your pull request that it can't download a mod, the server has no copy:

1. Select the mod in the **Mods** window and press **Upload**.
2. On the pull request's page, run **Check packs** again.

## Changing a modpack with packwiz

You need [packwiz](https://packwiz.infra.link/installation/) and git. Run packwiz
inside the pack's folder.

```sh
git switch -c add-sodium
cd packs/<pack name>

packwiz modrinth add sodium          # add a mod from Modrinth
packwiz curseforge add jei           # add a mod from CurseForge
packwiz update sodium                # update one mod
packwiz update --all                 # update every mod
packwiz remove sodium                # remove a mod
```

To change a config, edit or add the file. Then commit, push and open a pull
request.

The **Check packs** workflow builds the pull request and writes a summary: the
files that are added, changed and removed, and how much players and the server
have to download. Read it before merging. Merging to `main` publishes.

To take a change back, revert its commit. That publishes the older files again.

### Which side a mod is for

In a mod's `.pw.toml`:

```toml
side = "both"     # players and the server (the default)
side = "client"   # players only: shaders, minimaps, menus
side = "server"   # the server only
```

`packwiz modrinth add` fills this in from Modrinth, which is not always right.
`packwiz curseforge add` always writes `both`. Creator Tools uses packwiz, so the same goes
for mods added there; **Set Side** changes it. Check the side of every mod you add:
a client-only mod on the server can stop it from starting.

A file that is not a mod is for one side when it is in a `_CLIENT` or `_SERVER`
folder. The folder itself is left out: `config/_SERVER/chunks.cfg` becomes
`config/chunks.cfg` on the server.

### Optional mods

```toml
[option]
optional = true
default = false
description = "Fancy lighting. Needs a good graphics card."
```

The launcher shows optional mods as checkboxes when the modpack is installed.

### Mods that can't be downloaded

Some CurseForge authors don't let other programs download their mod, and some
jars have no mod page at all. The build then stops with an error that names the
file. Someone with an upload token uploads the jar once, with the **Upload** button in
Creator Tools (see above) or on the command line. Ask a maintainer for a token
of your own, and set it as `PACKS_UPLOAD_TOKEN` first. Keep it to yourself, and never commit it.

```sh
# A CurseForge mod that the build could not download: use the path from the error
python3 scripts/packs.py vendor ~/Downloads/some-mod-1.0.jar <hash>/some-mod-1.0.jar

# A jar with no mod page (Add File in Creator Tools does the same): put it in the pack where it belongs, then
python3 scripts/packs.py vendor packs/<pack name>/mods/own-mod.jar
```

The upload script checks the jar against the hash, so a wrong download is refused. A token
can only add such jars: the pack files and manifests are uploaded by GitHub alone.

The second form writes the `.pw.toml` and deletes the jar. In a `_CLIENT` or
`_SERVER` folder the mod stays for that side only.

### Nothing in here is private

Everything in a pack folder, the `_SERVER` files included, can be downloaded by
anyone who knows the URL. Never commit an RCON password, a database password, a
token or a webhook URL. Set those on the server itself, in a file the pack
doesn't have, or in `server.properties` (the server keeps its own copy of that
file, see below).

## What the server does with it

The server runs `launcher-server-sync` before it starts. It installs the files
of `<pack name>-server.json`, and deletes the files that an older version of the
pack installed and the new one no longer has. It never touches anything else:
worlds, logs, and mods or configs that the owner added.

- A file that the owner changed on the server is kept until the pack itself
  changes that file.
- `server.properties`, `eula.txt`, `ops.json`, `whitelist.json` and the ban lists
  are only written when they are missing. Add `"serverUserFiles": {"include":
  [...], "exclude": []}` to `modpack.json` to choose other files.
- `_SERVER/variables.txt` is ServerPackCreator's file that tells its start
  scripts which mod loader to install. The build fills in `MINECRAFT_VERSION`,
  `MODLOADER` and `MODLOADER_VERSION` from `pack.toml`, so they can't drift.

Setting a server up is described in `docs/PACKS.md` of the launcher repository.

## Adding a modpack

Import it with the launcher's build tool, which looks every jar up on Modrinth
and writes the `.pw.toml` files. `docs/PACKS.md` of the launcher repository has
the steps, also for packs made with ServerPackCreator. Then add the pack to
`listing.json`:

```json
{
  "packages": [
    { "location": "<pack name>.json", "priority": 1 }
  ]
}
```

A higher priority is higher in the launcher's list. A pack that is not listed is
still built and published, but the launcher doesn't show it.

## Building on your own computer

Needs Python 3.11 or newer and Java.

```sh
python3 scripts/packs.py build          # every pack, or name the packs to build
python3 scripts/packs.py summary        # what would change for players and the server
```

This uploads nothing. The result is in `build/`.

To play the pack before it is published, open this repository as a workspace in
the launcher's Creator Tools, add `packs/<pack name>` with **Add Existing Pack**
and press **Test**. Creator Tools downloads the mods into `.modpacks/`, which git
ignores, and never adds files to the pack folder. It needs no CurseForge key for
mods that are already published: it gets those from the published pack. Its
**Build** only checks that the pack builds, so don't upload the result.

The workflows build with `--skip-published`: a mod that a published pack file already
has is not downloaded, which makes the build much shorter. The manifests and pack files
are the same, but the pack in `build/placeholders` has empty files in place of those
mods, so it can't be played. The workflows' **full** checkbox downloads everything.

A pack's version is the version in its `pack.toml` and the commit it was built
from, such as `1.0.0-144c42d0`. A pack folder with changes that are not
committed gets a version of its own, such as `1.0.0-144c42d0-local-5f0c2a91`,
because a launcher only updates a modpack when its version changes.

## Setting this repository up

Once, by a maintainer:

1. In `config.json`, set `tools.version` to a launcher release that has the
   modpack tools, and `tools.sha256.launcher-builder` to the hash of
   `launcher-builder-<version>.jar` in that release's `SHA256SUMS.txt`.
2. In the repository settings, make an environment called `production` that only
   the `main` branch can use, with the variable `BUNNY_STORAGE_URL` (for example
   `https://ny.storage.bunnycdn.com/sgn-mc-modpacks`) and the secret
   `BUNNY_STORAGE_PASSWORD`. They are the same as in the launcher repository.
   GitHub's free plan has no environment settings for a private repository: there,
   add them as a repository variable and a repository secret instead.
3. If any pack has CurseForge mods, add the repository secret
   `CURSEFORGE_API_KEY` (from <https://console.curseforge.com/>).
4. Protect `main`: require a pull request and the **Build** check.

To try a publish without touching what players use, run the **Publish packs**
workflow by hand and give it another folder, such as `sklauncher-test`.

From then on, publish only through this repository. A manifest that is uploaded
by hand, from Creator Tools, is replaced by the next publish.

## Checking what players download

Before a publish uploads a manifest, it checks that every pack file the manifest
uses is complete in the storage zone, also the pack files of earlier versions.
It stops if one isn't, so players and servers never get a version they can't
download. A pack file that is missing or incomplete in storage and that the build
has is uploaded again.

The **Check downloads** workflow runs the same check every day on what is live,
and fails (GitHub emails you) when a pack file is missing or incomplete. Run it
by hand after fixing one. `python3 scripts/packs.py check` does the same on your
own computer: without the storage zone's password it can only ask the CDN, which
may have a complete copy cached while the file in storage is not.

A pack file is fixed by uploading it again, from the build that made it or from
Creator Tools' upload folder, and then purging it from the CDN's cache.

## Cleaning up

Old versions leave pack files on the CDN that nothing uses anymore. The **Clean
up pack files** workflow lists them, and deletes them when its checkbox is on.
It keeps every pack file that a manifest still uses, and every file that changed
in the last two weeks.
