# 1. Installing and updating

> Status: experimental, not yet checked item by item on a real phone.

GeoCrew is not in the app stores. The installer is on the GitHub release page and the website; you download it and install it straight onto the phone. Once installed, GeoCrew checks for new versions by itself.

## What the phone needs

- Android 12 or newer.
- A 64-bit phone. Nearly every phone from the last few years is.
- Huawei and Honor phones with HarmonyOS 2 to 4 can install it once "Pure mode" is turned off. HarmonyOS NEXT cannot install Android apps. (To be checked: the settings for each brand are in the install guide on the website.)

## Installing for the first time

1. Open GeoCrew's release page in the phone's browser and download the file named like `geocrew-android-0.1.0.apk`.
2. When it has downloaded, open the file.
3. The phone asks whether the browser (or file manager) may install apps. Allow it.
4. Some phones show a "security check" or "risk" warning. Choose to go on installing.
5. Once it is installed, open GeoCrew.

<!-- Screenshot: the system's "Install unknown apps" switch -->

To make sure the file you downloaded is not broken and has not been changed, compare it with the `SHA256SUMS` file on the release page. How to do that is on the website's download page.

## The permissions page

The first time you open GeoCrew, you see the **A few permissions** page. Each item has an **Allow** button on the right; tapping it opens the system's permission box or settings page. An item you have allowed shows **Allowed**.

<!-- Screenshot permissions: the permissions page, with the six permissions and the buttons at the bottom -->

There are six:

| Permission | What it is for | If you do not allow it |
|---|---|---|
| **Files** | Keeps projects in the GeoCrew folder in the phone's storage | Projects stay inside the app: they are deleted when GeoCrew is uninstalled, and other apps cannot open them |
| **Location** | Puts points where you are, by GPS | Asked when you first need your position |
| **Camera** | Takes photos for points, lines and areas | Asked when you first take a photo |
| **Microphone** | Records sound for features, and sends voice messages to teammates | Asked when you first record or send one |
| **Notifications** | Shows the track being recorded in the notification bar | Asked the first time you record a track |
| **Background running** | Keeps a long track recording with the screen off, free of the system's battery limits | The system asks once, the first time you record a track |

Steps:

1. Tap **Allow** on each item and allow it as the system asks.
   - **Files** opens the system's "All files access" page. Turn GeoCrew's switch on, then press Back to return to GeoCrew.
   - **Background running** shows a system box asking whether GeoCrew may be left out of battery optimisation.
2. When everything is allowed, the button at the bottom says **Continue**. Tap it to go to the home screen.
3. If you would rather not allow some now, tap **Skip** at the bottom. You can allow skipped permissions later in Settings, and GeoCrew asks again when it needs them.

Once everything is allowed, or you have skipped once, GeoCrew does not show this page again.

### Things to watch

- **Allow Files if you can.** If you skip without it, projects stay inside the app. The bottom of the page warns you: without Files, projects stay inside the app; they are deleted when GeoCrew is uninstalled, and other apps cannot open them.
  **Once you skip, they stay inside the app until you move them.** Allowing Files later does not move existing projects by itself, so they do not suddenly disappear from the home screen. To move them, tap **Settings** on the home screen and, under **Storage**, **Move to the GeoCrew folder on the phone** (without Files allowed it takes you to the permissions page first), then **Move**. All projects, exports, imported files and unsaved edits go along; where a name is taken there, the one that moves gets a number and the other stays as it is. A whole copy is kept while moving, so the phone needs room for it; you can cancel part way, and then nothing has moved. When it is done, tap **Open again**. If a track is being recorded, or this phone is a team's server, end that first.
- To allow a permission later, tap **Settings** at the top right of the home screen, then **Permissions**. It is the same page, without **Skip** and the warning.
- **Allow Location on this page, and choose "Precise".** When you tap **My position**, **Record track** or **Share my location** on the map, GeoCrew also asks for location, but sometimes nothing pops up and nothing happens. If that happens, go back to the home screen, tap **Settings** → **Permissions**, and tap **Allow** next to **Location**.

## Try it out once it is installed

Spend ten minutes or so trying this before you go into the field:

1. On the home screen, tap **About** and check the version number is the same as on the download page.
2. On the home screen, tap **Settings** → **Permissions**: the items you need all say **Allowed**.
3. Try recording a track with the screen off. This is what most often goes wrong:
   1. Make a project just for trying.
   2. On the map, tap **Menu** → **Location** → **Record track**. The recording bar and the notification both appear.
   3. Lock the screen and walk outdoors with the phone for about 10 minutes, without turning the screen on.
   4. Turn the screen on and open GeoCrew. The length and time on the recording bar have kept going up, and the notification is still there.
   5. Tap **Discard**. You no longer need the trial project: delete it in **Files** (chapter 2).

   If the recording bar says **Track interrupted**, or the notification has gone, the system stopped GeoCrew in the background. Look up your brand's battery settings in the install guide on the website and try again (chapter 5, "A few notes").
4. Outdoors, in the open, tap **Menu** → **Location** → **My position**. The accuracy circle around the blue dot should slowly shrink (chapter 3).

## Checking for updates

The first time each day you open a release version of GeoCrew, it checks the release page for a new version. With no network it says nothing and checks next time.

When there is a new version, the top of the home screen shows **New version x**, with **See** on the right.

1. Tap **See** to open the **Update** page. It shows **This version**, **New version**, **Published**, **Download size** and **What is new**. After the version number it says whether it is a **Release** or a **Nightly build**. If the release page gives no publishing date or size, those lines are left out. Only the first 80 lines of what is new are shown; for the rest, tap **Open the release page**.
2. Tap **Download and install**. If it is already downloaded (for example a nightly build downloaded by itself on Wi-Fi), the button says **Install**. Progress shows while it downloads. If the network drops, the next try carries on from where it stopped.
3. When it has downloaded, GeoCrew checks the file, makes sure it is a newer version from the same maker, and hands it to the system to install.
4. The first time you update, the system asks you to allow GeoCrew to install apps. After you allow it, go back to GeoCrew and tap **Install** again.
5. Confirm on the system's install screen.

<!-- Screenshot: the update page, with this version, the new version and the Download and install button -->

To check right now: on the home screen tap **About**, then **Check for updates**. It shows **Looking…**, then **This is the newest version**, **New version x**, or **Could not reach the release page. Try again later**.

If you do not want it to check every day: turn off **Check for updates** in **Settings**.

The release page is on GitHub, so checking and downloading both need to reach GitHub. On some networks GitHub is slow or cannot be reached, and you see **Could not reach the release page. Try again later**. Change network (for example switch between mobile data and Wi-Fi) and check again. (To be checked: whether there will be a download address inside China later.)

### Messages you may see when updating

| Message | What it means | What to do |
|---|---|---|
| The download stopped. Try again later | The network dropped | Tap again when you have a network; it carries on |
| The download came out wrong and was deleted. Try again later | The file does not match what the release page says | Try again in a while; if it keeps happening, download it by hand from the release page |
| The download is not a newer GeoCrew from the same maker, so it was not installed | The file's signature is not the same as the GeoCrew on the phone | Do not install it. Download it again from the official release page |
| This version cannot be updated from here. Download it from the release page | The file used for checking is missing from the release page | Tap **Open the release page** and download it by hand |
| Allow GeoCrew to install apps, then tap Install again | The system has not yet let GeoCrew install apps | Allow it, then tap **Install** |

## Releases and nightly builds

GeoCrew comes in two kinds:

- **Release**: tested and published. By default you are only told of releases.
- **Nightly build**: a test version built automatically each night from the latest code. It may not be stable.

To try new things early, take nightly builds:

1. On the home screen, tap **Settings**.
2. Turn on **Take nightly builds**. It checks once straight away.
3. From then on you are told of whichever is newer, the nightly build or the release.
4. On Wi-Fi, GeoCrew downloads it in the background, and the home screen says **New version x is downloaded**. On mobile data it only tells you, and downloads when you tap.

If **Check for updates** is turned off, turning on **Take nightly builds** checks only that once. It will not check every day by itself, or download on Wi-Fi by itself; tap **Check for updates** in **About** instead.

When you turn **Take nightly builds** off, the nightly build already on the phone does not go back. You go back to releases when the next release comes out, because Android does not allow installing an older version than the one you have.

## Stop telling me of a version

If you do not want to install a version for now, you can stop it being shown:

1. On the **Update** page, tick **Do not tell me of this version again**.
2. The home screen no longer shows that version.

When you want it, tap **Check for updates** once in **About** and it is shown again. A newer version is shown as usual.

## Appearance and language

On the home screen, tap **Settings**. At the top is the **Appearance** section:

1. For **Theme**, choose **System**, **Light** or **Dark**. The default follows the system. If you cannot see well in strong sunlight in the field, set it to **Light**.
2. **Dynamic colour** (colours made from your wallpaper) is on by default. Turn it off to use GeoCrew's own colours.
3. **High contrast** (experimental): black words on white (white on black in the dark theme), black edges, and no see-through buttons or panels on the map. Turn it on when the sun washes the screen out. The colours of your wallpaper are not used then.
4. **Gloves** (experimental): buttons, fields and the gaps between them are a fifth bigger; the letters stay as they were. Less fits on the screen, so you scroll a little more. The screen is drawn anew when you turn it on or off.

In the **Language** section you can choose **System**, **中文** or **English**. Phones below Android 13 cannot set a language for GeoCrew alone; there it says **Follows the system on this version of Android**, and you change the phone's own language instead.

## About

On the home screen, tap **About** to see:

- GeoCrew's version number, and **Check for updates**;
- **Source code**: GeoCrew's code is on GitHub (github.com/GeoCrew-Dev/GeoCrew);
- **Open-source licences**: the libraries GeoCrew uses, such as GDAL, PROJ, GEOS, SQLite and MapLibre Native, each used under its own open-source licence;
- **Coordinate reference systems**: the definitions come from the IOGP's EPSG dataset, which comes with PROJ; tap this line to read the EPSG terms of use in the browser;
- **Map data**: the basemap comes from Tianditu (China's national public geographic information service).

## Reading the manual in the app

This manual is inside GeoCrew. It can be read and searched with no signal:

- On the home screen, tap **Settings** → **User manual** for the list of chapters; the magnifying glass at the top right searches the whole manual.
- Most pages have a **?** at the top right, which opens the section of the manual about that page. On the map it is beside the title of the **Menu**. Tap × at the top left to go back to the page; what you had half filled in is still there.

The manual follows the app's language: Chinese when the app is in Chinese, English in any other. It is updated together with GeoCrew.

## Uninstalling and reinstalling

If you uninstall GeoCrew, or "clear data" for GeoCrew in the phone's settings, all of this goes too:

- Projects kept inside the app (if Files was not allowed).
- This phone's place in each team. The team projects' files stay, but no longer sync.
- The Tianditu key (chapter 3); you enter it again after reinstalling.
- The AI model service and key you entered (chapter 12).
- Chat messages waiting to be sent, and files you received.
- The team data on this phone if it is the leader of a local network workspace (chapter 11).
- All of GeoCrew's settings.

Projects in the `GeoCrew` folder are not deleted. GeoCrew is not in the phone's system backup, so the phone's own "Backup and restore" cannot bring the things above back either.

### If you have team projects, before and after uninstalling

1. Before uninstalling: open each team project and sync once, to make sure there are no changes still to upload. If you can, tap **Switch phones** on the team page first and write down the phone change code (chapter 9). The code works for only 10 minutes, so once you have it, uninstall, reinstall and join straight away. If there is not enough time, skip it and ask the leader to make one after reinstalling.
2. After reinstalling: the team projects in the `GeoCrew` folder are still on the home screen, but this phone is no longer in the team, and the **Team** line in **Project settings** says **Not shared**. **Do not tap Share with a team**: that makes a new team from this copy of the data.
3. Join as in chapter 9, "Switching phones", with the code you wrote down before uninstalling, or ask the leader to **Make a phone change code** for you on the members page. GeoCrew downloads a new copy of the project from the server. If it has the same name as the old one, a number is added after the name, for example **北山调查 2**.
4. Changes that were not uploaded before uninstalling are only in the old folder, and are not uploaded by themselves. When you are sure the new project has all the data, delete the old folder in **Files** (chapter 2, "Deleting a project"). If you are not sure, keep it, or copy it to a computer.

## Common situations

- **Everyone in a team should use the same version.** When working as a team, the server and everyone's phones should be on the same version; see chapters 9 and 13.
- **Versions you build yourself do not check for updates.** Debug versions and versions developers build themselves are never told of updates, so they are not replaced.

## Why it works this way

- **Why not in the app stores**: GeoCrew needs the **Files** (all files access) permission. To be in an app store it would have to explain this permission to the store and register further. For now it is installed straight from the GitHub release page and the website. The cost is that the phone shows warnings while installing, so the website has install guides for each brand.
- **Why the Files permission**: with it, GeoCrew and the GDAL and SQLite it uses can read and write projects in the `GeoCrew` folder by their path, without copying them into the app and back out; and a computer connected to the phone can copy them straight off.
- **Why Android 12**: starting from Android 12 still takes in Huawei phones with HarmonyOS 4 and older rugged phones.
- **Why the download is checked**: after downloading a new version, GeoCrew first compares it with `SHA256SUMS` on the release page, then checks it is GeoCrew signed by the same maker, and only then hands it to the system. A broken download or a swapped file is never installed.
