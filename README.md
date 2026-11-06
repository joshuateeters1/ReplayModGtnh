# ReplayMod for GT New Horizons

This is an **unofficial fork** of [ReplayMod](https://github.com/ReplayMod/ReplayMod) that makes the Minecraft 1.7.10
version work in the [GT New Horizons](https://www.gtnewhorizons.com/) modpack (tested with GTNH 2.8.4 and 2.9.0). It is
not affiliated with or supported by the ReplayMod developers, so please don't report problems with it to them.

## Why this fork exists

ReplayMod's last 1.7.10 release is `1.7.10-2.0.1-b1` from 2017. Dropped into a modern GTNH instance it fails to build
with today's tooling and, once built, crashes or misbehaves in several ways that come from GTNH's environment (Java
17+, lwjgl3ify, Angelica, UniMixins, NotEnoughIDs and hundreds of other mods). This fork starts from that release and
makes the minimum changes needed:

- **Build:** uses the [GTNH mod template](https://github.com/GTNewHorizons/ExampleMod1.7.10) buildscript
  (RetroFuturaGradle, UniMixins) instead of ForgeGradle 1.2.
- **Startup:** no longer rewrites every `GL11.glEnable/glDisable` call, which broke other mods' mixins
  (Galacticraft) and recursed with Angelica.
- **Opening replays:** the replay connection now looks like a normal network connection to other mods, so
  mods reading the server address (TC Node Tracker) no longer abort the replay and unload dynamic dimensions
  (Personal Space).
- **Multiplayer recording:** records the exact bytes the server sent, instead of re-encoding them, which lost
  all terrain on servers.
- **Playback:** container GUIs opened through mod packets (NEI, machines, ModularUI) no longer pop up, and
  spectating a player with night vision no longer crashes.
- **Camera paths:** keyframes work despite modded packets that ReplayMod's packet library cannot parse, and paths
  (previews and renders) that start before the current replay time no longer freeze or fast-forward from the start
  of the replay. Each time keyframe is connected to its replay time by a red line, as in newer ReplayMod versions.
- **Rendering:** waits for Angelica to build all visible terrain, so videos don't show the world loading in.
- **Recording:** pause/resume and stop buttons in the pause menu (see below). The login prompt for the defunct
  replaymod.com service is no longer shown on startup.

See the commit history on the `gtnh` branch for details of each fix.

### Status

Working: single-player and server recording, playback across dimensions (including Personal Space), seeking,
spectating, camera keyframes and video rendering.
Not working or untested: the 360° stereo (ODS) render mode (fog/texture tracking is disabled), the Replay Editor, and
the online features (Replay Center, YouTube upload), whose services no longer exist.

### Pausing and stopping recordings

The pause menu has **Pause/Resume Recording** and **Stop Recording** buttons (and the settings have *Auto-start
Recording*), like newer ReplayMod versions, but they work differently:

- **Pausing freezes the replay's clock instead of cutting the paused section out.** Packets keep being recorded
  while paused, all with the timestamp of the moment you paused, so on playback the paused time passes in an instant.
  The replay file keeps growing while paused.
- **Stopping saves the replay immediately, and recording cannot be restarted until you reconnect.**

Upstream ReplayMod records everything and afterwards cuts the paused sections out and splits the file at stops
(`MarkerProcessor`). That requires rebuilding the world state at each cut from the recorded packets, which
ReplayStudio's 2017-era packet library cannot do for GTNH's modded packets. Doing it properly would mean squashing
packets by their raw bytes (keeping chunk, entity and modded state packets), which is possible but involved, so this
fork takes the simpler approach for now.

## Installing

1. Download the jar from [Releases](../../releases) and put it in your instance's `mods` folder.
2. For rendering videos, install [FFmpeg](https://ffmpeg.org/) and make sure it is on your `PATH`
   (on Windows: `winget install Gyan.FFmpeg`, then restart your launcher).
3. GTNH replaces the main menu with Custom Main Menu, which hides ReplayMod's **Replay Viewer** button. Add it
   back in Custom Main Menu's config by copying an existing entry in `"buttons"` (e.g. `"mods"`),
   removing its `"action"`, and setting:
   ```json
   "replayviewer": {
       "text": "Replay Viewer",
       "posY": -160,
       "wrappedButton": 17890234
   }
   ```
   (keeping the copied entry's other fields; adjust `posY` to fit your layout).
   GTNH 2.9 and later pick the menu file by GUI scale, so make this change in each of
   `config/CustomMainMenu/mainmenu_auto.json`, `mainmenu_small.json`, `mainmenu_normal.json` and `mainmenu_large.json`.
   Older versions use `config/CustomMainMenu/mainmenu.json`.

## Building

```
git submodule update --init --recursive
./gradlew build
```

The jar is written to `build/libs/` (use the one without a `-dev` or `-sources` suffix). Gradle runs on JDK 25; if
it fails to download one, point it at a local JDK 25 with `-Porg.gradle.java.installations.paths=/path/to/jdk`.

To make a release, push a tag containing `-gtnh`, such as `1.7.10-2.0.1-gtnh.1`. GitHub Actions builds the mod and
publishes the jar as a release under that tag.

---

*The original ReplayMod README follows. Its build instructions are for the old ForgeGradle setup and do not apply
to this fork.*

# ReplayMod
A Minecraft mod to record game sessions and replay them afterwards from any perspective.

## Building
Make sure your sub-projects are up-to-date: `git submodule update --init --recursive`

For each branch you visit the first time, running `./gradlew setupDecompWorkspace` is necessary. 
This will also be necessary if the `replaymod_at.cfg` file has been changed (getting errors about code that is trying 
to access private fields is a good indication that this has happened).

### No IDE
You can build the mod by running `./gradlew :build`. You can then find the final jar files in `build/libs/`.

### IntelliJ
For the initial setup run `./gradlew preshadowJar idea genIntellijRuns`.
You also need to enable the Mixin annotation processor:
1. Go to File -> Settings -> Build, Execution, Deployment -> Compiler -> Annotation Processors
2. Tick "Enable annotation processing"
3. Add a new entry to the "Annotation Processor options"
4. Set the name to "reobfSrgFile" and the value to "$path/build/mcp-srg.srg" where you replace $path with the full 
path to the folder containing the gradlew file

Whenever you switch to another branch, you can either just run `./gradlew preshadowJar idea` or instead run 
`./gradlew preshadowJar copySrg` and then refresh the gradle project from within IntelliJ.

### Eclipse

## Development
### Branches
New features are developed on the `1.8` branch and merged upwards for release. Larger features are developed on their
own branch that is based on `1.8` and then merged back once it's finished.

Features or bug fixes that apply only to a specific Minecraft version are fixed on the branch corresponding to that 
version and reverted when merging upwards.

Both subprojects follow a similar branching model.

The user documentation (`docs` folder) is only committed to on the current development branch. Any changes committed on
a branch for a more recent Minecraft version are not kept up to date on the website and should only be
of importance once support for the previous Minecraft version is dropped.

The `master` branch is solely to be used for the `version.json` file that contains a list of all versions
used by the clients to check for updates of this mod.

### Versioning
The ReplayMod uses the versioning scheme outlined [here](http://mcforge.readthedocs.io/en/latest/conventions/versioning/)
with three changes:
- No `MAJORAPI`, the ReplayMod does not provide any external API
- "Updating to a new Minecraft version" should not increment `MAJORMOD`, we maintain one version of the ReplayMod
for each version of Minecraft and all these versions share the same feature set (and most bugs). We therefore try to
keep the version name the same for all of them (with the exception of `MCVERSION` of course). This also means that the
"Multiple Minecraft Version" section does not apply.
- For pre-releases the shorter `-bX` is used instead of `-betaX`

When a new version is (pre-)release, a new annotated tag should be added with the name of the version and the
`versions.json` file in the `master` branch should be updated. To simplify this process the gradle task `doRelease` can
be used: `./gradlew -PreleaseVersion=1.8-2.0.0-rc1 doRelease`. It will create the tag and update the version.json
accordingly.

Care should be taken that the updated `version.json` is not pushed before a jar file is available on the
download page (or Jenkins) as it will inform the users of the update.

### Bugs
Bugs in the mod are tracked via [Bugzilla](https://bugs.replaymod.com/).
GitHub should only be used for issues that are generally not likely to affect any end users.

Bug numbers in commits such as `(fixes #42)` refer to Bugzilla unless noted otherwise.

## License
The ReplayMod is provided under the terms of the GNU General Public License Version 3 or (at your option) any later version.
See `LICENSE.md` for the full license text.