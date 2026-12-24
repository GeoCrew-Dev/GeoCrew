# 2. Projects

> Status: experimental, not yet checked item by item on a real phone.

A project is all the data of one piece of field work: layers, points, lines and areas, their values, photos. Each project is kept as a folder. Its main file is a GeoPackage (`.gpkg`), which QGIS and other software can open too.

## Where projects are kept

- With the **Files** permission allowed: projects are kept in the `GeoCrew` folder in the phone's storage, one folder per project. Uninstalling GeoCrew does not delete them, and a computer connected to the phone can copy them off.
- Without **Files**: projects are kept inside the app. They are deleted when GeoCrew is uninstalled, and other apps cannot open them. If you tapped **Skip** the first time you opened GeoCrew, they stay inside the app until you allow Files and tap **Move to the GeoCrew folder on the phone** in **Settings**; see chapter 1.

On the home screen, tap **Settings**: **Projects folder** in the **Storage** section says where they are now.

A project folder holds roughly this:

| Name | What it is |
|---|---|
| `project name.gpkg` | The project's data |
| `附件/` | Photos and files |
| `快照/` | The automatic daily backups |

Exported files go in `导出/` inside the `GeoCrew` folder, not in the project folder.

**To change a project file, copy it first and change the copy.** Changing the `.gpkg` straight from other software while the project is open, or while it is syncing with the team, can damage the data. Only looking at it does no harm.

## Making a new project

1. On the home screen, tap **New project** at the bottom right. When there are no projects yet, the button is also in the middle of the screen.
2. Fill in **Project name**.
3. Tap **Create**. Once it is made, the project's map opens.

<!-- Screenshot new-project: the new project dialog -->

The project name has a few rules. When it breaks one, a message shows under the box:

- It cannot be empty (**Give the project a name**).
- It cannot start or end with a space.
- It cannot end with a full stop.
- It cannot contain any of these: `\ / : * ? " < > |`.
- It can be at most 64 characters long. A Chinese character, a letter and a digit each count as one.
- It cannot be the same as an existing project (**There is already a project with this name**). Names that differ only in capitals count as the same: if there is already `Test`, you cannot make `test`, because memory cards do not tell capitals apart.

These rules are the rules for folder names on a memory card. The project name is the folder's name, so it causes no trouble on a memory card or a computer.

A new project has no layers. The first time you **Place point**, GeoCrew asks you to make one; see chapter 4.

## The sample project

When you use GeoCrew for the first time and have no data yet, try things on the sample project: a made-up valley with outcrops and their attitudes, springs, a fault and a path, units of rock, a few drawn photos and its heights (a DEM).

1. With no project on the home screen yet, tap **Look at a sample project first** below **New project**. If you have projects already, tap **Sample project** in **Settings**, then open it from the home screen.
2. A list comes up when it opens: place a point, take a photo, draw a line, look at the attribute table, export. Under each it says which buttons to press. Each is ticked once you have done it; you can also tick or untick it yourself.
3. With the list put away, **Try** at the top left of the map says how many you have done; tap it to open the list again.

When you are done, tap **Delete the sample project** at the bottom of the list; what you tried in it goes too. If you have shared it with a team, leave or dissolve the team first. To see it again, make another in **Settings**.

## Opening and closing a project

- To open: tap the project's card on the home screen. Its map opens.
- To close: tap the exit button at the top left of the map, or tap **Project** → **Close project** in the **Menu**.

If there are unsaved changes, GeoCrew asks first (**Unsaved changes**): choose **Save**, **Don't save** or **Cancel**.

## Deleting a project

Projects in the `GeoCrew` folder and projects kept inside the app are both deleted this way. For projects inside the app, the **GeoCrew** on the **Files** page is the app's own folder.

1. Close the project first. An open project cannot be deleted: you see **The open project's files cannot be changed**.
2. On the home screen, tap **Files** and go into the **GeoCrew** folder.
3. Find the project's folder, tap ⋮ on its right, and tap **Delete**.
4. Confirm **Delete "project name"?**.

**A deleted project cannot be brought back.** The daily backups are in the project folder and go with it. To keep the data, export it or copy it to a computer first.

**Leave the team before deleting a team project.** Deleting a team project in **Files** only deletes the files on this phone; it does not take you out of the team. On the server you are still a member, and the leader has to remove you. Leaders need to take extra care: if a leader just deletes the project, the team on the server is not dissolved and the leader still holds the lead, so nobody can manage the team any more (chapter 9, "Leaving when the server cannot be reached"). So members first tap **Leave the team** on the team page, and leaders first **Hand over the lead** or **Dissolve the team**, and only then delete the project.

Deleting a team project only deletes this phone's copy. The server's copy and your teammates' copies are not touched.

## Renaming a project

Close the project first, then rename it in **Files**: on the home screen tap **Files** → **GeoCrew** → **工程** (the projects folder), tap ⋮ next to the project's folder, and tap **Rename**.

The `.gpkg` inside with the same name as the folder (it holds all the data) is renamed with it, and the home screen shows the new name. Unsaved changes go along too: you are asked about them as usual the next time you open the project.

- You cannot rename a project while it is open (**The open project's files cannot be changed**).
- If the folder already holds a `.gpkg` with the new name, pick another name.
- The home screen only shows a project whose folder holds a `.gpkg` with the same name as the folder. Do not rename the `.gpkg` inside by itself, and do not rename only one of the two with another file manager or on a computer: if the names differ, the project disappears from the home screen. Make them the same again and it shows again.
- Renaming a team project changes its name on this phone only, not for your teammates.

## The project cards on the home screen

Each project is a large card on the home screen.

<!-- Screenshot home: the home screen with a project card -->

- **The top half** shows the map as it was when you last left the project. A project never opened shows a map icon.
- **Under the name** is what the project holds, for example "12 points · 3 lines · 2 layers · 1.2 MB". A project with only points shows only the number of points.
- **At the bottom** are the **Created** and **Changed** times.

A few notes:

- The card counts only saved points; points not yet saved are not counted.
- On a phone turned sideways, the cards stand two side by side.
- A team project that the team's settings keep off the phone's storage says only **In the app only** on its card, without counts or a picture; see chapter 9.

Along the top of the home screen are **Join a team**, **Files**, **Settings** and **About**.

## Project settings

With a project open, tap **Project** → **Project settings** in the **Menu**.

<!-- Screenshot project-settings: the project settings page -->

The page has four sections:

1. **Project**: **Project name** and **Location** (the project folder's path).
2. **Placing points**: **Layer for new points**. Once you choose a layer, **Place point** adds to it straight away without asking. Choose **Ask each time** to be asked every time.
3. **Daily backups**: the automatic backups of each day, which you can go back to; see below.
4. **Team**: the sync state, or **Not shared**. Tap it to open the team page; see chapter 9.

**Project name** is only shown here; tapping it does nothing. You cannot rename here; see "Renaming a project" above.

## Automatic daily backups

The first time you open a project each day, GeoCrew backs it up into `快照/` in the project folder, named by date. Only the 7 newest are kept.

If the backup fails, the project still opens, and the map says **Today's automatic backup failed**.

A few notes:

- The backup is of the project's data file (`project name.gpkg`); photos and files are not in it. Photos and files are kept in `附件/` in the project folder. GeoCrew never changes or deletes them while editing, so after going back to a day, that day's points still have their photos.
- The 7 are counted by date, not by days on the calendar: if a project is opened only once every two weeks, the 7 kept are the 7 latest days it was opened.
- A member's team project that is kept "in the app only" (**Collaborative**, **Individual**, **Confidential**; see chapter 9) gets no daily backups: each one would be a full copy of the team's data, which should not stay on the phone.
- The backups are in the project folder. If the phone is lost or broken, the backups go with it. For data that matters, export a copy every few days and put it on a computer (see chapter 8), or use team sync.

### Going back to a day's backup

For projects not shared with a team.

1. Save or discard your changes first. You cannot go back while there are unsaved changes.
2. In **Daily backups** in **Project settings**, find the day and tap **Restore** on its right.
3. The dialog asks **Go back to the backup of (day)?** and says the project as it is now is saved first in the project's 快照 folder, so nothing is lost. Tap **Restore**.
4. When it is done you are back on the map, and see the project as it was that day.

The copy saved first is called `恢复前-time.gpkg` and is kept in `快照/`. It is not one of the 7 and is never deleted by itself; when you no longer need it, delete it in **Files**.

When there are no backups yet, the section says **No backups yet**.

### Team projects: save as a new project

A project shared with a team cannot go back to how it was, or it would no longer match the teammates' data. So next to a team project's daily backups is **Save as a new project**, not **Restore**.

1. In **Daily backups**, find the day and tap **Save as a new project**.
2. The dialog explains: a team project cannot go back to an earlier day; that day is saved as a new project of your own, not shared with the team; this one stays as it is. Tap **Save as a new project**.
3. GeoCrew makes a new project and opens it, named "original name date", for example **北山调查 2026-11-30**. If that name is taken, a number is added after it.

The new project is an ordinary project on the phone, with nothing to do with the team. The team project goes on syncing as before.

The new project has only that day's data; photos and files are not copied over. When you open a feature, a photo's place shows a broken cloud icon and the file name; tapping it says **Not on this phone**. If you want the photos, copy all the files in the original project's `附件/` into the new project's `附件/` in **Files**. GeoCrew finds photos by file name (a string of letters and digits); when the names match they show, and the small pictures are in those files too.

## Common situations

- **A copy of a team project**: if you copy a team project's whole folder, both copies cannot sync. Only the original goes on syncing with the team; the copy becomes an ordinary project on the phone when it opens. If the whole project folder is moved and nothing is left where it was, GeoCrew takes it as a move and syncs as usual.
- **A project copied in Files does not show on the home screen**: when you copy into the same folder, a number is added to the name, for example "北山 (2)", but the file inside is still called `北山.gpkg`, and the home screen only shows a `.gpkg` with the same name as its folder (see "Renaming a project" above). To use this copy, go into the "北山 (2)" folder and rename `北山.gpkg` to `北山 (2).gpkg`; if `北山.gpkg-wal` and `北山.gpkg-shm` are next to it, rename them the same way. You cannot copy the project while it is open (**The open project's files cannot be changed**): close it first and go in from **Files** at the top right of the home screen.
- **Photos you took are not in the phone's gallery**: GeoCrew puts a `.nomedia` file in the folder where projects are kept, so field photos stay out of the system gallery. The photos are still in the project folder's `附件/`, and you can see them on GeoCrew's **Files** page or on a computer.
- **A project is slow to open**: each time a project opens, GeoCrew first checks the file is sound. For a large project this can take a while. (To be checked: how long this takes for a large project.)
- **A project does not open and only says That didn't work. Try again**: the check before opening found the file damaged, so GeoCrew does not open it. Trying again gives the same. Do not delete the project folder yet: copy the whole folder to a computer and keep it, then report the problem as chapter 13 says. The daily backups under `快照/` in the project folder are the data files of those days; copy them off too.
- **A project someone sent you does not open**: it was saved by a newer version of GeoCrew, and an older version does not open it, so as not to damage what only the newer version has. Update GeoCrew to the newest version first (chapter 1, "Checking for updates"), then open it. The message here is usually **That didn't work. Try again** too.

## Why it works this way

- **Why the file is checked before opening**: editing on top of a damaged project file can make the data worse. So a damaged file is not opened, and is left as it is for someone to look at.
- **Why the team identity is not in the project folder**: project files are often copied and sent to other people. If the team's server address and this phone's identity were in the project, anyone with the copy could sync as you. So the identity is kept in GeoCrew's own folder, and a copied project opens as an ordinary project on the phone. This is also why, after uninstalling GeoCrew, team projects are still there but no longer sync (chapter 1).
- **Why a team project can only be saved as a new project**: a team's data belongs to everyone. If one person took it back a few days, the points teammates collected in those days would be gone from that person's phone, and the next sync would not match. Saving a project of your own lets you see that day while the team's data is left alone.
