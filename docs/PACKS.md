# Modpacks in git

This covers how modpacks are kept in a git repository, built by GitHub, and
installed by players and by the game server from the same files on the CDN.

Before this, a modpack lived on one person's computer. Updating it meant putting
jars in a folder, pressing Build in Creator Tools, uploading three kinds of files
to BunnyCDN by hand in the right order, and then getting the server's files onto
the server some other way. Building also needed files that only that computer
had: the pack index and the manifests of the last build.

Now:

```
modpack repository (git)            GitHub Actions                    BunnyCDN  sklauncher/
  packs/<name>/                     pull request: build, report       packs/*.pack
    pack.toml                       main: build, upload               libraries/...
    mods/*.pw.toml   (no jars)                                        <name>.json          players
    config/ ...                                                       <name>-server.json   server
    _CLIENT/  _SERVER/                                                packages.json
    modpack.json                                                      vendor/<hash>/<file>
  listing.json
                                    players: SGN Launcher, unchanged
                                    server:  launcher-server-sync.jar, then the start script
```

The launcher itself and the manifest format did not change.

## The parts

| Part | Where | What it does |
|---|---|---|
| Pack format | [packwiz](https://packwiz.infra.link/) | One `.pw.toml` text file per mod, with its download URL and hash. `packwiz` adds, updates and removes mods. |
| `PackwizMaterializer` | `launcher-builder` | Downloads the files of a packwiz pack and writes a normal modpack folder (`modpack.json`, `loaders/`, `src/`). |
| `PackageBuilder --side server` | `launcher-builder` | Builds a second manifest with the files a server needs. |
| Building without earlier builds | `launcher-builder` | With no pack index, the builder reads the published manifests to learn which objects are already in which pack file. |
| `PackageListingBuilder` | `launcher-builder` | Writes `packages.json` without Creator Tools. |
| `PackImporter` | `launcher-builder` | Turns an existing modpack, or a ServerPackCreator pack, into a packwiz pack. Used once per pack. |
| Mods window | `creator-tools` | Adds, updates and removes mods without the command line, also jars that are on no mod site. `PackEditor` in `launcher-builder` runs packwiz and puts the pack back when something fails. |
| `launcher-server-sync` | its own module | Brings a server's files up to date before the server starts. |
| [`upload-script/`](../upload-script/README.md) | this repository | Runs at Bunny. Takes vendored files from people with a token, so they don't need the storage password. |
| `pack-repo-template/` | this repository | The contents of the modpack repository: workflows, the build and publish script, README. |

[ferium](https://github.com/gorilla-devs/ferium) was looked at and not used: it
keeps its mod list in a settings file on each person's computer, stores no hashes
(it picks the newest matching version each time it runs), and has no notion of
client and server.

[ServerPackCreator](https://serverpackcreator.de/) makes a server pack out of a
folder of jars, so it can't be what is stored in git. What it knows is used in two
places: the importer reads its server packs and its `serverpackcreator.conf` to
find the client-only mods, and its start scripts install the mod loader on the
server.

## A pack folder

| In the pack folder | In the built modpack |
|---|---|
| `pack.toml` `[versions]` | The Minecraft version, and the mod loader that is downloaded into `loaders/` and checked against the loader's Maven `.sha1`. |
| `x.pw.toml`, `side = "both"` | The file it describes, in the same folder. |
| `x.pw.toml`, `side = "client"` or `"server"` | The file, in a `_CLIENT` or `_SERVER` folder there. |
| `x.pw.toml` with `[option] optional = true` | The file, and a feature in `modpack.json` that players can turn on. |
| `modpack.json` | Title, launch flags, user files, features. The game version always comes from `pack.toml`. |
| `_SERVER/variables.txt` | Copied, with `MINECRAFT_VERSION`, `MODLOADER` and `MODLOADER_VERSION` set from `pack.toml`. |
| Any other file | Copied as it is. |
| `README.md`, `.packwizignore` matches, folders starting with a dot | Left out. |

Every download is checked against the hash in its `.pw.toml`, and kept in a cache
folder by hash. A file is looked for at its URL, then through the CurseForge API
(mods that `packwiz curseforge add` wrote have no URL; this needs
`CURSEFORGE_API_KEY`), then in the vendored files at
`<CDN>/sklauncher/vendor/<hash>/<file name>`.

The workflows add `--published`: a mod that the live manifests already have in a pack
file is not downloaded. An empty file takes its place, and `published.json` tells the
builder its hash, its size and where it is published. The result is the same as that of a
full build. Manifests know files by their SHA-1 and Modrinth mods have a SHA-512, so
`--hashes` names a file that remembers which SHA-1 belongs to which mod. Without that
file, those mods are downloaded once more.

In a server manifest, `_SERVER` folders are included and `_CLIENT` folders left
out, the opposite of a player's manifest. It has no loader and no libraries, and
it has no choices: an optional mod that is for both sides is always installed on
the server.

Use Modrinth for a mod that is on both sites: every Modrinth file can be downloaded by a
program. `ModrinthCheck` finds the CurseForge mods of a pack that Modrinth has too. Moving
one with the exact same file changes nothing for players. For the others it lists projects
with the same name, which can be another mod or another version, so look at each one before
moving it with `--switch`. Players and servers then download the new file.

## Setting up the modpack repository

1. Release a launcher version that has these tools (see [RELEASING.md](RELEASING.md)).
   The GitHub release then has `launcher-builder-<version>.jar`,
   `launcher-server-sync-<version>.jar` and `SHA256SUMS.txt`.
2. Make a new repository and copy the contents of `pack-repo-template/` into it,
   the `.github` folder and the two dot files included.
3. Follow "Setting this repository up" in its README: the tools version and hash
   in `config.json`, the `production` environment with the BunnyCDN storage
   settings, and the CurseForge key if needed.

## Moving an existing modpack into it

The commands below use the builder jar, `launcher-builder/build/libs/launcher-builder-<version>.jar`
after `./gradlew build`, written as `builder.jar`. `IMPORT` stands for
`java -cp builder.jar com.skcraft.launcher.builder.packwiz.PackImporter`.

**1. Import.** Pick the line that fits what you have:

```sh
# A modpack folder of this launcher (modpack.json, src/, loaders/)
IMPORT --input <workspace>/<pack> --output packs/<name>

# A client instance and the server pack ServerPackCreator made of it, both unzipped
IMPORT --input <instance folder> --server-pack <server pack folder> --output packs/<name> --name "My Pack"

# A client instance and ServerPackCreator's settings
IMPORT --input <instance folder> --spc-config serverpackcreator.conf --output packs/<name> --name "My Pack"
```

`<name>` is the pack's name in URLs and the name of the players' instance folder.
For a pack that is already published, use the name it has now.

Every jar (and every zip in `resourcepacks` and `shaderpacks`) is looked up on
Modrinth by its hash and becomes a `.pw.toml`. The other files are copied. Sides
come from the `_CLIENT` and `_SERVER` folders, from which mods are missing in the
server pack, or from `clientMods` and `whitelist` in the settings. From a server
pack, the start scripts and `variables.txt` are put in `_SERVER/`; a
`server.properties` with a password in it is left out. The importer prints what
it made client-only, what it left out, and what it did not find.

With only a client instance, every mod is for both sides. `--modrinth-sides`
makes the mods client-only that Modrinth says don't work on a server.

The jars that Modrinth doesn't know are copied into the pack folder and listed
in `import-pending.json`, with their sides. git doesn't store jars, so each of
them still needs a `.pw.toml`. Until then the pack is not built anywhere but on
the computer that has the jars: the build stops and names them, instead of
publishing a pack that quietly lost a mod.

**2. Find the rest on CurseForge.** In the new pack folder:

```sh
packwiz curseforge detect
```

It replaces each jar it knows with a `.pw.toml`, always for both sides.

**3. Vendor what is left.** Jars that are on neither site are still in the pack
folder. Upload each with `python3 scripts/packs.py vendor <jar>` (see the
modpack repository's README).

**4. Put the sides back.**

```sh
IMPORT --apply-sides packs/<name>
packwiz refresh
```

This gives the mods that `detect` found the sides they were imported with, says
which jars are still to do, and deletes `import-pending.json` when none are.

**5. Check it against what is live.** In the modpack repository:

```sh
python3 scripts/packs.py build <name>
python3 scripts/packs.py summary
```

The summary compares the build with the published manifest. For a faithful import
it lists no added, changed or removed files for players, so players download
nothing when the pack moves over.

**6. Try it in a test folder.** Run the **Publish packs** workflow by hand with a
folder such as `sklauncher-test`. Then:

- Start a launcher that reads the test folder. Put
  `packageListUrl=https://sgn-mc-modpacks.b-cdn.net/sklauncher-test/packages.json?key=%s`
  in a file, and run
  `java -Dcom.skcraft.launcher.propertiesFile=<that file> -jar launcher-fancy-<version>.jar`.
- Run the server sync against it with `--dry-run` (next section).

**7. Go live.** Merge to `main`. From then on, don't upload this pack from Creator
Tools anymore.

## Setting up a server

The server needs Java, `launcher-server-sync-<version>.jar` from the launcher's
GitHub release, and a way to run a command before the server starts. On a
Pterodactyl-style panel that is the startup command.

1. Upload the jar to the server folder as `pack-sync.jar`.
2. Look at what it would do:

   ```sh
   java -jar pack-sync.jar --manifest-url https://sgn-mc-modpacks.b-cdn.net/sklauncher/<name>-server.json --dir . --prune mods --dry-run
   ```

3. Set the startup command to the sync followed by what started the server
   before, for example:

   ```sh
   java -jar pack-sync.jar --manifest-url https://sgn-mc-modpacks.b-cdn.net/sklauncher/<name>-server.json --dir . && bash start.sh
   ```

   Add `--prune mods` for the first start of a server that already has mods, and
   take it out again afterwards if the owner adds mods of their own.

| Option | What it does |
|---|---|
| `--manifest-url` | The pack's server manifest. |
| `--dir` | The server folder. Default: the current folder. |
| `--prune <folder>` | Moves every file directly in that folder that is not from the pack to `.packsync/backup-<time>/`. Can be given more than once. |
| `--dry-run` | Only says what would change. |
| `--strict` | Fails when the pack can't be checked, even if an earlier sync worked. |

What it does on each start:

- Downloads what is new or changed, from the same pack files as players, and
  checks every file's hash. Downloads go to `.packsync/` first: the server's
  files don't change until every download is complete.
- Deletes the files that an earlier version of the pack installed and the new
  version doesn't have. It keeps the list of what it installed in `.packsync/`,
  and never deletes anything else.
- Leaves a file that was changed on the server alone until the pack changes that
  file. `server.properties`, `eula.txt`, `ops.json`, `whitelist.json` and the ban
  lists are only written when missing.
- If the CDN can't be reached and the server was synced before, it says so and
  exits with 0, so the server starts with the files it has. On a server that was
  never synced, or with `--strict`, it exits with 1 and the server doesn't start.
- A failure ends with a banner between lines of `=`, such as
  `MODPACK UPDATE FAILED: THE SERVER WILL NOT START`, with what went wrong and
  which files it couldn't download. With `&&` in the startup command, the panel
  then shows the server as offline: scroll up to the banner. A pack file that is
  shorter on the CDN than the manifest says is named as incomplete, and isn't
  asked for again.

**The mod loader.** The sync installs files; it doesn't install Forge, NeoForge,
Fabric or Quilt. ServerPackCreator's `start.sh` does, from `variables.txt`. Keep
both in the pack's `_SERVER/` folder (the importer puts them there from a server
pack), and the build keeps the versions in `variables.txt` equal to `pack.toml`.
JVM flags for the server go in that `variables.txt` too.

## Commands

```sh
# A packwiz pack folder to a modpack folder
java -cp builder.jar com.skcraft.launcher.builder.packwiz.PackwizMaterializer \
    --pack packs/<name> --output build/<name> [--cache <folder>] [--vendor-url <URL>] \
    [--published <folder of live manifests> --hashes <file>]

# The manifests. With no packs/index.json in the output folder, the manifests in it say what is already packed.
java -jar builder.jar --version <version> --input build/<name> --output out --manifest-dest out/<name>.json [--libraries-cache <folder>]
java -jar builder.jar --version <version> --input build/<name> --output out --manifest-dest out/<name>-server.json --side server

# The CurseForge mods that Modrinth has too. --apply moves the ones with the exact same file, --switch another one
java -cp builder.jar com.skcraft.launcher.builder.packwiz.ModrinthCheck --pack packs/<name> [--apply] [--switch <mod>]

# packages.json from a list of manifests
java -cp builder.jar com.skcraft.launcher.builder.PackageListingBuilder \
    --listing listing.json --dir out --output out/packages.json
```

`scripts/packs.py` in the modpack repository runs these, and uploads in the
order that never leaves a manifest pointing at a file that isn't there: libraries
and pack files, then the manifests, then `packages.json`. A pack whose files did
not change keeps its published manifest and version.

## Things to know

- **Everything in a pack is public**, the `_SERVER` files included. No
  passwords or tokens in the modpack repository.
- **Mods that can't be downloaded by a program** have to be uploaded to the
  vendored files once, by someone with an upload token or the storage password. Creator
  Tools opens the mod's page, finds the download by its hash, and uploads it. Without a
  `CURSEFORGE_API_KEY` it first lets packwiz try, which has a key of its own, so a person only
  has to download the mods whose authors don't allow programs to. When packwiz can't be
  used, Creator Tools can't tell which mods those are: then a person downloads every new
  CurseForge mod, and all of them are uploaded.
- **An upload token is saved in Creator Tools' own `config.json`**, in the *SKCraft
  Modpack Creator* folder in Documents, as plain text. It is never put in a pack. If someone else
  could have read it, replace it as `upload-script/README.md` says.
- **Creator Tools downloads packwiz** from the launcher release it came with, and only
  runs it when its hash is the one built into the jar. packwiz has no releases, so
  `.github/scripts/build-packwiz.sh` builds a pinned commit. A Creator Tools built on
  your own computer uses the packwiz on your `PATH`.
- **Creator Tools says when a newer one is out.** It asks GitHub for the latest release
  when it starts, and shows an **Update to X.Y.Z** button that opens the download page. It
  doesn't replace itself. Its version is the launcher's, from the root `build.gradle`.
- **packwiz doesn't know that a mod can be in the pack from another site.** Adding a
  mod from Modrinth can write over, or duplicate, a library that came from CurseForge.
  The Mods window keeps the one that is in the pack. On the command line, look at the
  changed files before you commit.
- **Hashes**: `sha1`, `sha256`, `sha512` and `md5` are checked. packwiz writes
  `murmur2` for the rare CurseForge file that has no other hash; the build stops
  on those, and the mod has to be vendored with a `.pw.toml` that has a `sha1`.
- **A pack is published under its folder name.** Renaming the folder makes a new
  pack for players and leaves the old manifest on the CDN.
- **Creator Tools opens these packs** for testing: add `packs/<name>` with Add
  Existing Pack. It downloads the mods into the workspace's `.modpacks/` folder.
  A CurseForge mod that is already published comes from the published pack files,
  so no key is needed for it. Its upload steps are only for packs that are not in
  the modpack repository.

Not yet tried against the real services, only against stand-ins on one computer:

- The **Check downloads** workflow, and the check before a publish, have not run
  on GitHub yet. They read the storage zone's file list for `Length` and
  `Checksum`, the same list as the clean-up.
- The upload and the clean-up against BunnyCDN itself. The upload uses the same
  request as the launcher release. The clean-up reads the storage zone's file
  list, and the shape of that list was not checked against Bunny: run it without
  the delete checkbox first and read what it lists.
- The importer's questions to Modrinth, and the build's to the CurseForge API.
  The first real import and the first build of a pack with CurseForge mods are
  the test. Both only read, and the build checks every file's hash.
- ServerPackCreator's `start.sh` inside a panel's container: check that it
  installs the loader there, and what it does when `variables.txt` changes to a
  newer loader. If it doesn't reinstall, reinstall the loader through the panel
  when the pack changes loader version.
- A panel that doesn't allow changing the startup command. The sync would need a
  mode in which it starts the server itself; that doesn't exist yet.
- Whether the CDN serves a changed manifest right away. The publish waits until
  it does and fails if it doesn't, the same way the launcher release does.
