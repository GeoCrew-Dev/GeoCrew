# 13. Common questions

> Status: experimental, not yet checked item by item on a real phone.

This chapter gathers the problems you meet most in the field. After each one is the chapter with the full story.

## Installing and updating

**Can my phone run it?**
Phones with Android 12 or later and 64-bit can. On Huawei and Honor phones with HarmonyOS 2 to 4, first turn off "Pure mode"; HarmonyOS NEXT cannot run it. See chapter 1.

**Installing says installing unknown apps is not allowed.**
In the phone's settings, allow "Install unknown apps" for the app you open the install file with (the browser, the file manager, WeChat and so on). Where this is on each brand is in the install guide on the website.

**It says there is a new version. Should I update right away?**
If you work alone, update whenever you like. In a team, it is best to agree with the leader so the whole team updates together, and the server is updated too. See chapters 1 and 9.

**Can I go back to an older version?**
Not by installing it over the new one. You have to uninstall first and then install the old one, and without the **Files** permission, uninstalling deletes your projects. Export or copy your data first. Team projects need joining again with a phone change code after uninstalling; see chapter 1, "Uninstalling and installing again".

## Keeping data safe

**Where is the data kept? Is it lost when I uninstall?**
With the **Files** permission allowed, projects are in the `GeoCrew` folder on the phone's storage, and uninstalling does not delete them. Without it, projects are inside the app and are deleted with it. The **Storage** section of **Settings** shows where. See chapter 2.

**If the battery dies or GeoCrew is closed, are the points I just added still there?**
Yes. Unsaved changes are kept on the phone too, and come back the next time you open the project. Each point of a track is also written to the phone at once. See chapters 4 and 5.

A team project needs one more step: after opening GeoCrew again, first go back to the map and check that the points you just changed are there, then tap **Sync now** on the team page. If the battery died just as you tapped **Save**, syncing says **The project has unsaved changes: save or discard them first.** Go back to the map, save, and sync again.

**I changed or deleted something by mistake.**
Unsaved changes can be undone with **Undo**. For saved ones, go to the daily backups in **Project settings** and go back to a day. Team projects cannot be put back; you can only **Save as a new project** as it was on that day. See chapter 2.

**Do daily backups have the photos?**
No, only the data. Photos are in the project's `附件/` folder, and editing never deletes them, so they are still there after going back to a day. A new project made from a team project with **Save as a new project** has no photos; see chapter 2.

**How do I copy data to a computer?**
In two ways:
1. Export to GeoPackage, Shapefile, Excel or another file, then send it with **Share**. See chapter 8.
2. Connect the phone to the computer with a cable and copy the project from the `GeoCrew` folder. Close the project first.

**Can QGIS open a project directly?**
Yes. A project's data is a GeoPackage (`project name.gpkg`). **Open a copy**, not the one in use on the phone.

**I turned off "All files access", and GeoCrew asks for it again.**
Tap **Allow** to turn it back on. **Do not tap Skip.** After **Skip**, GeoCrew always uses the folder inside the app, the projects in the `GeoCrew` folder no longer show on the home screen, and allowing it later does not switch back (the files themselves are still there). If you already tapped it, do not make new projects in GeoCrew yet: copy the whole `GeoCrew` folder to a computer as a backup, then get help from someone who knows. From the code, it takes turning on "All files access" in the system settings and then clearing GeoCrew's data to switch back to the `GeoCrew` folder, and team projects then need joining again with a phone change code (chapter 1, "Uninstalling and installing again"). (To be checked: whether this brings them back on a real phone.)

**After installing GeoCrew again, my team project no longer syncs.**
Installing again loses this phone's place in the team. The project files are still there, but no longer in the team. Do not tap **Share with a team**: that makes another team. Ask the leader for a phone change code and join again as in chapter 9, "Switching phones". See chapter 1, "Uninstalling and installing again".

**A project is gone from the home screen.**
Look in the `GeoCrew` folder with **Files**: the project folder and the `.gpkg` inside it must have the same name for the home screen to find it. If you renamed one, change it back and it shows again. See chapter 2.

## The map and positions

**The basemap does not show; it is blank.**
1. Check that a Tianditu key is filled in and is right.
2. Check that the phone has internet. Without it, you only see places you looked at before, which are cached.
See chapter 3.

**The position is not accurate, or never comes.**
Go to open ground and wait a while; indoors, in gorges and in thick woods it is hard to get an accurate position. Look at the accuracy circle around the blue dot on the map: the bigger the circle, the less accurate. Turn on the system's high-accuracy location.

**Tapping My position does nothing, and no permission box appears.**
Most likely location has not been allowed yet: on the home screen tap **Settings** → **Permissions**, tap **Allow** next to **Location**, and choose "Precise". If tapping **Allow** shows no box either, you turned it down twice before, and Android no longer asks: in the phone's settings go to apps → GeoCrew → permissions → location, choose "Allow only while using the app", and turn on "Use precise location" (menu names differ between brands; see each brand's install guide on the website). See chapter 1, "Things to watch".

**Coordinates do not match another app.**
First check that both use the same coordinate system (CGCS2000, WGS84, Xi'an 80 …). GeoCrew keeps true coordinates, with no GCJ-02 style shifting. Use **Convert coordinates** to see them in another system. Conversions between Xi'an 80, Beijing 54 and 2000 are estimates, with limited accuracy. See chapter 3.

**The compass or the dip direction is wrong.**
Move away from iron, magnets and vehicles, calibrate by waving the phone in a figure of eight, and measure again. When it says **This phone has no compass**, you can only fill them in by hand. See chapter 4.

## Placing points and recording

**I added a point, but the number of points on the home screen did not change.**
It is not saved yet. Go back to the map and tap **Save** at the top left. See chapter 4.

**The point went into the wrong layer.**
Right after adding it, tap **Change layer** on the message. To move it later, tap **Move to another layer** in its form. See chapter 4.

**I do not want to choose a layer each time I place a point.**
When choosing the layer, tick **Remember this choice and don't ask again**. To change it back, tap **Layer for new points** in **Project settings** and choose **Ask each time**. See chapter 4.

**A field will not take a number.**
Check whether the field has an allowed range or a pick list; values out of range or not in the list are not taken. See chapter 6.

**The track stopped after a long time with the screen off.**
On the permissions page, both **Notifications** and **Background running** need to be allowed. Some brands are strict about apps in the background, and you also need to allow GeoCrew to run in the background and lift power-saving limits in the phone's settings. After it stops, open GeoCrew and tap **Continue** on the recording bar. See chapter 5.

**Recording a track says Location is off.**
The phone's location switch is off. Pull down from the top of the screen, turn location on, and tap **Record track** again. See chapter 5.

## Importing and exporting

**A Shapefile someone gave me will not import.**
Check whether there is a `.prj` file; data with no coordinate system cannot be imported. A whole zip file can be imported as it is, without unpacking. See chapter 8.

**An imported Shapefile shows Chinese as gibberish.**
GeoCrew recognises GBK files that do not say their encoding. If it is still gibberish, it is most likely another encoding: convert it to GeoPackage with QGIS on a computer first, then import that; the steps are in chapter 8, "Common situations when importing".

**An exported Shapefile shows Chinese as gibberish in ArcGIS.**
GeoCrew exports UTF-8 by default, with a `.cpg` file. Older software may only read GBK: choose **Shapefile (GBK, for older Chinese software)** when exporting; see chapter 8, "Chinese gibberish in older software".

**An exported CSV shows gibberish in Excel.**
GeoCrew's CSV has a byte order mark, so it usually does not. If it still does, use Excel's import from text and choose UTF-8 as the encoding. Or export to Excel (`.xlsx`) directly.

**How do I get photos out?**
Exporting to KMZ packs the photos in. You can also copy the `附件/` folder from the project folder. See chapter 8.

**How do I get a KML or Shapefile I received in WeChat into GeoCrew?**
Tap the file, choose "Open with another app" or "Share", and choose GeoCrew. The file is copied into the `导入/` folder in the GeoCrew folder, and you import it into a project from there. See chapter 8.

**After adding an image, the project closes as soon as it opens.**
Most likely the file was not copied completely. Move or rename it with **Files**, open the project again, delete the image on the **Layers** page, and add a complete copy. See chapter 8.

**After copying a project to another phone, an image says File not found.**
Images are not copied into the project; the project only records where they are. Copy the image file into the project folder first and add it from there; then it goes along when you copy the whole project folder. See chapter 8, "Keeping rasters with the project".

**It says The phone doesn't have enough memory, so this step was not done.**
The project is as it was before you tapped. Close other apps and try again. If that doesn't help, the layer is probably too big: save the part you need as a layer of its own with **Analysis** → **Shapes** → **Extract features** or **Overlay** → **Clip**, and work on that. See chapters 3 and 6.

**There is no Export in the menu.**
The team's settings do not allow data to be taken out of the app. Ask the leader. See chapter 9.

## Teams

**Syncing does not work and says Cannot reach the server.**
1. Check that the phone has internet.
2. Ask the leader whether the server is running and the address is right.
3. For a LAN workspace, check that you are on the leader's hotspot or the same Wi-Fi.

Changes stay on the phone and sync when there is internet; nothing is lost. See chapters 9 and 11.

**It says the server's ID code changed.**
Do not confirm yet. Ask the leader whether they changed the server or its certificate. Only go on if the new ID code is the same as the one the leader gives you. See chapter 9.

**It says the whole team should update to one version.**
Before version 1.0, GeoCrew and the server must be the same version across the whole team. See chapter 9.

**A teammate's value replaced mine.**
Look in **Conflicting changes**: your value is still there, and **Use the other change** puts it back. See chapter 9.

**I cannot see my teammates' points.**
1. Save your own changes first, then sync once.
2. Ask your teammates whether they saved and synced.
3. When the kind of team is **Individual**, you only see what you collected yourself, as intended.

**I saved, but my teammates still cannot see it.**
After you tap **Save**, changes usually stay on the phone until the next sync. After saving, tap **Menu** → **Data** → **Sync**; once your teammates sync, they see it. See chapter 9, "Automatic syncing".

**A point I deleted came back after syncing.**
Most likely you had just changed it before deleting it, and the phone had not yet fetched back that change of yours, so the server thought someone changed it after you and did not delete it. Find **Not deleted: someone changed it at the same time** in **Conflicting changes** and settle it there, or save and sync once first and delete it again. See chapter 9, "Common situations".

**Both sides in the conflict list are Me.**
You changed the same point twice, and in between the phone only sent and did not fetch. Choose the value you changed it to last. To meet this less: before changing a point again, save and sync once. See chapter 9, "Conflicts".

**Syncing says n changes refused by the server.**
Most likely you do not have permission to change that data (for example, you changed a teammate's point), or a teammate deleted the layer. Tap **Changes the server refused** on the team page to see the reason for each. Once the leader gives you permission, tap **Send again**, or tap **Discard**. Discarding does not change the values on the phone back by itself. See chapter 9, "Changes the server refused".

**Choosing a member for a private message says I don't have permission and should ask the team leader.**
In a team made as **Individual**, members cannot message each other privately, only the leader, and this stays so even after the kind of team is changed. Your role is not set wrong. See chapter 9, "Kinds of team", and chapter 10.

**A chat message keeps saying Not sent yet.**
Wait for signal, then open the chat again; once connected to the server they are sent in order. Messages marked **Could not send** were refused by the server: long-press one, tap **Do not send** to delete it, and send it again. See chapter 10.

**In a LAN workspace, teammates cannot reach the leader.**
1. Are teammates and the leader on the same Wi-Fi, or on the leader's hotspot?
2. When the leader's dialog shows several addresses, try another.
3. Is **Team server is running** in the leader's notification bar? If not, **Start** it again: a server the system stopped does not start again by itself. The leader should first allow GeoCrew to run in the background as in chapter 11, "Keeping the server running".
4. Teammates can try turning mobile data off and connecting again.
5. Did the leader turn the hotspot off and on, or change network? If the address changed, teammates cannot change it yet; see chapter 11.
See chapter 11.

**After many days in the mountains, everyone else's points are gone.**
The team has a number of days set for "long without internet". After that many days without reaching the server, the phone only keeps what you collected. Sync once back where there is signal and they come back. If you will be out for a long time, ask the leader to set more days before you leave. See chapter 9.

**A teammate's dot on the map is grey and never moves.**
A grey dot is a position not updated for more than 5 minutes, and it does not go away by itself while the map is open. The teammate may have left the map, or have no battery or no signal. Leave the map and come back: positions not updated for more than 15 minutes no longer show. Leaving the map yourself does not stop sharing either; for teammates to stop seeing you, tap **Stop sharing my location**. See chapter 9, "Sharing positions".

**I have a new phone. How do I go on?**
On the old phone's team page, tap **Switch phones** to get a phone change code, and on the new phone choose **Phone change code** in **Join a team**. If the old phone is lost, ask the leader to make a phone change code on the members page. Do not join again with an invite code: that makes you a new member. See chapter 9.

**The leader is leaving. What happens to the team?**
The leader first uses **Hand over the lead** to give it to someone else, then leaves. See chapter 9.

**The leader's phone is lost.**
For now the leader role cannot be got back, and whoever runs the server cannot hand it over yet either. The team goes on collecting and syncing, but nobody can add people or change roles. Before changing phones, the leader should use **Switch phones** first, and before a long trip, hand the leader role to a teammate they trust. See chapter 9, "Lost phones".

## AI assistant

**The assistant says to set a model service first.**
Go to **Settings** → **AI model service** and fill in the service address, model and key. In a team project you can also ask the leader to turn on the team's model service. With none set, the assistant only understands undo, redo, save and sync. See chapter 12.

**I asked the assistant to change a point's values, and it got it wrong.**
For now the assistant does not know which points a layer has, or their numbers, so it is best to change, delete and move existing points yourself. If a number on the confirm card makes no sense to you, tap **Cancel**. See chapter 12.

**Where does what I type go?**
To the model service you set (or, through the team's server, to the one the team set), together with the names of the project and its layers. The first time, you are told, and it is only sent if you agree. For confidential work, do not use a service abroad. See chapter 12.

## Still stuck

- Chapters marked "experimental" at the top have not been checked item by item on a real phone. Where they differ from what you see on the phone, the phone is right.
- To report a problem or make a suggestion, open an issue in the GeoCrew project on GitHub (`GeoCrew-Dev/GeoCrew`). Give the phone model, GeoCrew's version (shown in **About**), what you did and what you saw; a screenshot helps.
- When GeoCrew crashes, it keeps a crash report on the phone, only the last 5, and never sends it by itself. In **About**, tap **Crash reports** to pack them into one file, and send it to the developers by WeChat or email, or attach it to the GitHub issue. The reports only have the GeoCrew and Android versions, the phone model and where in the code it went wrong, and no project data. Also say what you tapped last before the crash, on which page, and whether it happens every time; if you can make it crash again by following some steps, write the steps down, which helps most.
- Issues are public, and anyone can read them. Do not post your Tianditu key, AI key, server address or invite code, and do not post screenshots or project files with real coordinates or sample locations. If data is needed, first ask whoever is responsible whether it can be made public, or give only a small part with the coordinates taken out.
