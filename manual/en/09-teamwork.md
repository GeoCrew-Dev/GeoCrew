# 9. Working as a team

> Status: experimental, not yet checked item by item on a real phone.

A group of people can share one project: the leader shares the project with a server, members join with an invite code, everyone collects in the field, and whenever there is internet it all comes together. The server can be one your organisation runs itself (see "Running your own server" on the website), or one the leader starts on their own phone for a while (chapter 11).

<!-- Screenshot: the team page, with the server, Sync now, members and invite code rows -->

## The team page

Everything about the team is on the team page. There are two ways in:

- On the map, tap **Menu** → **Project** → **Team**.
- In **Project settings**, tap **Team**.

The team page from top to bottom:

| Row | What it is |
|---|---|
| **Share with a team** | Only before the project is shared |
| **Server** | The server's address and version; tap it when the address changed, see "When the server's address changes" |
| **Server ID code** | See "Checking the server ID code" |
| **Sync now** | Underneath: how many changes and files are waiting to go up, or **Up to date** |
| **Stay connected in the background** | Calls for help and messages reach you with the screen off or in another app; see "Staying connected in the background" below |
| **Tasks** | Tasks given to you and by you; see "Tasks" below |
| **Review** | Features returned to you, and those still to be reviewed; see "Review" below |
| **Statistics** | How much everyone collected each day; see "Statistics" below |
| **Names used twice** | Points of two people with the same name; see "Names used twice" below |
| **Open in QGIS** | The team's data in QGIS on a computer; see "Open in QGIS" below |
| **Conflicting changes** | Only when there are conflicts |
| **Changes the server refused** | Only when some changes were refused |
| **Team type** | The leader can change it; others can only look |
| **When long offline** | Only for Collaborative and Custom teams |
| **Team AI model service** | See chapter 12 |
| **Members** | The members page |
| **Invite code** | Only the leader and those allowed to invite see it |
| **Switch phones** | For moving to a new phone |
| **Hand over the lead**, **Dissolve the team**, **Leave the team** | The leader sees the first two, members the last |

## Sharing with a team (the leader)

1. Open the project to share, go to the team page, and tap **Share with a team**.
2. Fill in:
   - **Server address**: ask whoever runs the server. The release version only takes addresses starting with `https://`.
   - **Team name**: members see it when they join.
   - **Your name in the team**: the name teammates see, up to 32 characters.
3. Tap **Team type** and choose one; see "Team types" below.
4. Tap **Share**. The first time you connect to this server, you are asked to check its ID code; see below.
5. Once shared, the project's layers and data all go up to the server, and you are the leader.

If a layer mixes points, lines and areas, sharing says **A layer mixes points, lines and areas. Split it before sharing**. Put them into separate layers first.

## Joining a team (members)

First get three things from the leader: the server address, the invite code and the server ID code.

1. On the home screen, tap **Join a team** at the top right.
2. Choose the **Invite code** page.
3. Fill in **Server address**, **Invite code** and **Your name in the team**.
4. Tap **Join**.
5. The first time you connect to this server, check its ID code; see below.
6. Before joining, you are told this team's rules, for example **You'll see only the data you collect.**, **After you leave the team, this phone keeps only the data you collected.** or **This team's data isn't kept on the phone. It comes from the server each time you open it.** Read them before going on.
   - A team where you see everything and all the data stays on the phone says nothing and joins straight away.
   - This only says what you can see and what stays on the phone, not whether you can export. To know that, look for **Export** in the menu after joining, or ask the leader.
   - Some layers may be stricter than this says; after joining, the actual permissions count.
7. After joining, the team's project opens by itself, and there is one more project on the home screen.

A mistyped invite code gives **Wrong invite code**.

When many people join at once on the same Wi-Fi, you may see **Too many tries. Wait a minute and try again**: the server limits how many tries one address may make each minute, so nobody can guess invite codes. With the default settings, about 5 people a minute can join; the rest wait a minute and tap **Join** again. Whoever runs the server can raise this (`-join-per-minute`).

### Joining with a QR code

When the leader starts a LAN workspace, the screen has a QR code for joining (chapter 11).

1. Scan it with the phone's own camera (or a scan feature).
2. GeoCrew opens **Join a team** with the address and invite code filled in.
3. Fill in **Your name in the team** and tap **Join**.

The QR code carries the server ID code, so joining by scanning needs no checking by hand.

### How the leader gives the invite code

On the team page, tap **Invite code**. The code shows in large letters, so you can read it out to members, or tap **Copy** and send it.

## Checking the server ID code

The first time you connect to a server, GeoCrew shows that server's **Server ID code** and asks you to compare it with the one the leader gave you. This makes sure you are connected to your own server and not to one pretending to be it.

1. Look at the ID code in the dialog.
2. Compare it, character by character, with the one the leader sent you. (The leader sees it on the **Server ID code** row of their team page.)
3. If they are the same, tap **Same as the leader's**.
4. If not, tap cancel and ask the leader. The address, invite code and name you filled in are still there.

### The ID code changed

If, when syncing later, the server's ID code differs from the first time, you see **The server's ID code changed. It may not be the same server. Ask your team leader**, and syncing stops.

1. Open the message and look at the two ID codes, **Before** and **Now**.
2. Ask the leader: did they change the server or its certificate? What is the new ID code?
3. Only if it is the same as the new ID code the leader gives you, confirm and go on syncing.

If you are not sure, do not confirm. It is better not to sync for now.

## When the server's address changes

When the server is moved to another machine, or its IP address changes, the phone keeps saying the server cannot be reached. There is no need to leave the team or join again:

1. Ask whoever runs the server for the new address.
2. On the team page, tap **Server** (it says **New address? Tap to change it**), enter the new address and tap **Change**.
3. GeoCrew first looks whether that is your team's server. Only then does it change, and syncs at once. Changes not sent yet are kept, and go there.

Other projects on this phone that use the same server change with it. Everyone does this once on their own phone.

- **The server at this address does not have your team**: the address is wrong, or the data was not moved with the server.
- Two ID codes are shown to check: the server's key was not moved with it. Ask the team leader first, as when the ID code changes.

If the server has a domain name, and the name stays the same, there is nothing to change on the phones.

## Syncing

Syncing sends your changes up and brings your teammates' changes down.

### Automatic syncing

While a team project's map is open and the phone can reach the server, GeoCrew syncs by itself:

- When the map opens and reaches the server (including reaching it again after losing signal).
- After you tap **Save**.
- When a teammate sends up new data and the server tells your phone. Your saved changes go up first; then, if you have no unsaved changes, your teammates' come down, and the map updates.
- It only pops up a message for things like conflicts or the team being dissolved.

**Tap Save, or your teammates will not see it**: changes not yet saved are not sent. If you would rather not send at each save, turn off **Sync by itself after saving** under **Settings** → **Team** on the home page; your changes then wait for one of the other cases above, or for you to tap **Sync**. Team projects that do not keep data on the phone (for example, members of a **Confidential** team) always send as soon as you save, whatever this switch says.

With the map closed, or with no signal, it does not sync. Changes stay on the phone and go up the next time it connects.

### Syncing by hand

- On the map, tap **Menu** → **Data** → **Sync**.
- Or on the team page, tap **Sync now**.

When it is done, you see **Synced: n of your changes sent, m from the team received**.

**When you have unsaved changes**, only saved ones go up, and you see **Changes sent: n. Save your edits to receive the team's**. Go back to the map, tap **Save**, and sync once more.

**You can keep working while it syncs**: meanwhile **Syncing** shows beside the project's name at the top left of the map. With a poor signal or a slow server, placing points, saving and looking at layers do not wait for it. If you start changing a point while it syncs, your teammates' changes are not taken in this time (the message is as above), so what you change is not overwritten; save and sync again. Closing the project while it syncs is fine too: changes not yet sent are still there and go on the next time. When the server cannot be reached, it says **Cannot reach the server** after about 10 seconds.

### Photos and files

Photos go up as small pictures first, then as full-size originals. What does not finish goes on next time. Under **Sync now** on the team page is how many files are still waiting.

To save mobile data, turn on **Upload photos and files on Wi-Fi only** under **Settings** → **Team** on the home page: on mobile data only points, lines, areas, their values and the small pictures go, and the originals, videos and recordings go with the next sync on Wi-Fi; under **Sync now** it says **files go once on Wi-Fi**. Another phone's hotspot counts as mobile data; a LAN workspace (chapter 11) is not held back by this. It is off to start with.

A team server takes files of at most 1 GB, unless whoever runs it set another limit. A video on a point that is bigger than that cannot go up; other files go up as usual. The team page shows a separate row, **n files are over the server's limit (1 GB) and can't be uploaded**. These files do not count among those waiting, and are not tried again when syncing; if the server's limit is changed, the next sync tries again once. Do not put very long videos on points of a team project; copy them to a computer and hand them in separately. Projects of **Collaborative**, **Individual** and **Confidential** teams are encrypted as a whole when closed and decrypted when opened, so a video of a few hundred MB can make closing and opening very slow, and GeoCrew may even crash when opening. (To be checked: how big a video does this on a real phone.)

When a teammate's photo has not been downloaded to your phone yet, the form says **Not on this phone**.

To see a teammate's full-size photo:

1. In the form, tap the photo's small picture.
2. It shows **Downloading**; with a weak signal this takes a while.
3. Once downloaded, the large picture opens, and it does not need downloading again.
4. If the teammate has not sent the original yet, you see the small picture first, with **The original hasn't been uploaded yet** on it. Tap it again after the teammate syncs.

**Do not open large videos and files on a poor connection.** Opening one downloads the whole file first, with no size shown, and uses a lot of data. While it downloads you can go on placing points and saving; closing the form does not stop it, it goes on until it is done or the connection drops. To look at one, wait for a good signal, or have the teammate copy it to you.

### Messages you may see

| Message | What it means and what to do |
|---|---|
| **Cannot reach the server** | No internet, or the server is off. Changes stay on the phone and sync when there is internet |
| **This server is too old to use** | Ask whoever runs the server to update it |
| **The server is newer than this GeoCrew. Update GeoCrew first** | Update GeoCrew first; see chapter 1 |
| **The server runs x and this phone y. Have the whole team update to one version** | Before 1.0, the whole team and the server must use the same version |
| **You don't have permission for this. Ask your team leader** | Your role cannot do this |
| **You were removed from the team, or this phone was signed out** | Ask the leader; see "Removed from a team, or the team dissolved" |
| **The team was dissolved** | See "Removed from a team, or the team dissolved" |

## Conflicts

When two people change the same field of the same feature while offline, syncing gives a conflict. GeoCrew merges field by field: if you change the rock type and a teammate changes the notes, both are kept, and that is no conflict; only when both change the rock type is it a conflict.

In a conflict, the server takes one of the values first and records the other as a conflict. **Nothing is quietly lost.**

Which value it takes first: the one changed later wins; if they were changed at the same time, the one that reached the server later wins. The time of a change is adjusted by the difference between the phone's and the server's clocks, so a phone clock that is fast or slow does not change which came first. If both changed it to the same value, it is no conflict.

### Seeing conflicts

- After syncing, you see **n conflicts to settle**; tap **View**.
- Or on the team page, tap **Conflicting changes**.
- On the map, a feature with a conflict has a white "!" on an orange circle above it. For a point whose position is in conflict, the other position is drawn as a hollow orange circle, joined to it by an orange line.

<!-- Screenshot: the conflict list, with one conflict showing Current and The other change -->

### Settling conflicts

Each conflict in the list shows which feature and which field (or **Location**, **Shape**), the **Current** value and the value of **The other change**, and who changed each and when (your own changes say **Me**).

For each one, choose:

- **Keep current**: keep the current value.
- **Use the other change**: change to the other value.

It syncs with the server at once. Back on the map, the orange "!" is gone.

Choosing **Use the other change** (or **Delete** again, below) counts as you changing it again (or deleting it again) now, at the time the server receives it. If someone changed that field (or feature) after the conflict came up, there is a new conflict, and **Delete** again is stopped again too; choose again the same way.

There are a few special ones:

- **Not deleted: someone changed it at the same time**: you can **Keep current** (keep it), or **Delete** it again.
- **Someone deleted it, but it was changed again and is back**: likewise, keep it or delete it.
- Under these two it says who deleted it and who changed it. Either of them, or the leader, can settle it.
- **This field was deleted**: the field you changed was deleted by a teammate; you can only tap **OK**.

**You can settle conflicts with unsaved changes**, but after choosing **Use the other change**, the value on the phone does not change at once: go back to the map, tap **Save**, and sync once more. It is better to save first and then settle conflicts.

**Both sides of a conflict are Me**: you changed the same point twice, and in between the phone did not fetch the result of the first change, so the server took the first one as someone else's. It usually happens like this: you changed a point and saved it, but had other changes not yet saved; a teammate synced, and GeoCrew synced quietly, sending only and not fetching; then you changed the point again. For this kind of conflict, choose the value you changed it to last.

To meet it less often: before changing or deleting a point you already changed, tap **Save**, sync once, then change it.

**Only the leader and the two people in the conflict can settle it.** Others see the conflict too (in the list and as the "!" on the map), and have the buttons, but tapping them gives **You don't have permission for this. Ask your team leader**. This is not a permission the leader can give; wait for the two people or the leader to settle it.

**Conflicts about deleting can only be settled by the person who deleted and the leader.** For the two "deleted" conflicts above, the server only records who deleted it: whoever changed the feature (stopping the delete, or bringing it back) sees it too, but tapping gives the same message about permission. The two messages read the same for everyone, so someone who never deleted anything may also see one of them; it speaks of the person who deleted, not of you.

## Changes the server refused

Some changes the server does not take, for example when you do not have permission, or the layer has been deleted by a teammate. Syncing then says **n changes refused by the server**.

1. On the team page, tap **Changes the server refused**.
2. Each entry says what was changed and why it was refused, for example **You don't have permission for this. Ask your team leader** or **A teammate deleted this layer**.
   - The first line is the point's name (or its number if it has none, for example **#12**) and what was changed: **Delete**, **Location** or the field's name; a change to photos says **Photos and files**, and a change to a layer's style or order says **Layer style or order**.
   - The second line is the layer's name and the reason it was refused.
   - Only two reasons are written out: **You don't have permission for this. Ask your team leader** and **A teammate deleted this layer**. For other reasons, such as a value that does not fit the field's type, one field's value over 1 MB, or the team being archived, it only says **Refused by the server**.
   - Tapping the entry (not a button) goes back to the map, moves it to the point and opens its form. If the layer was deleted, or the point is no longer on your phone, it only goes back to the map, which does not move.
3. Choose:
   - **Send again**: for example after the leader gives you permission. It syncs at once, and any refused again come back to the list.
   - **Send all again**: above the list.
   - **Discard**: confirm **Stop sending this change?**. It only stops sending it to the server; **the data on the phone does not change**.

Notes:

- Refused changes do not stop fetching. If a teammate later changes the same point, or your permissions change and the phone fetches again, the point on your phone turns into the team's version (for example, the rock type you changed goes back, or a point you deleted shows again), with no message. The change itself is still in the list, and **Send again** still sends the value you changed it to then.
- After **Discard**, the entry leaves the list and cannot be sent again. On your phone it stays as you changed it, different from your teammates' phones and the server, and GeoCrew does not change it back by itself; only when someone later changes the point, or the phone fetches again, does it turn into the team's version. So before discarding, note the values you want to keep and tell a teammate who has the permission.

## When you are allowed to see less

When the leader changes your role or a layer's settings so that you can no longer see a layer, or only your own points in a layer, the next time you sync:

- Points, lines and areas collected by others that you can no longer see are taken out of the project on your phone, with the photos and files on them.
- Everything you collected yourself stays, including what you collected in layers you can no longer see. Those layers also stay in the layer list.
- Points you changed but have not sent yet stay too, with the values you changed. These changes go into **Changes the server refused**, with the reason **You don't have permission for this. Ask your team leader**. Once the leader changes it back, you can **Send again**.
- Once the leader changes it back, sync again and these points come back.

## Team types

When sharing, the leader chooses the team type, which decides what members can see, what stays on their phones, and whether they can export:

| Type | Members see | Kept on the phone | Export |
|---|---|---|---|
| **Shared** | All data | Everything | Can export |
| **Collaborative** | All data | Everything; after leaving the team, only their own | Only their own |
| **Individual** | Only their own | Only their own | Only their own |
| **Confidential** | All data | Nothing kept; fetched from the server each time it opens | Cannot export |
| **Custom** | As set on the server | As set on the server | As set on the server |

The default is **Shared**. The leader can change it later by tapping **Team type** on the team page.

**Changing the type does not change whether members can message each other privately.** If the team was made as **Individual**, members cannot message each other privately, and still cannot after changing to another type; if it was made as another type and later changed to **Individual**, members can still message each other. The phone has no place to change this (chapter 10, "Private messages").

The leader's own phone always keeps all the data.

### When long offline

Collaborative and Custom teams have this row. When a member's phone has not reached the server for so many days, it keeps only that member's own data, and fetches the rest from the server the next time it connects. The default is 3 days.

The leader taps **When long offline** and changes it in **Days (0 keeps everything)**, from 0 to 365. 0 means **Keep all data**. Members can open it and look, but cannot change it.

The days count from the last time this phone reached the server, not from when the project was closed. For a member who will be without signal for a long time (for example two weeks in the mountains), ask the leader to raise the days before leaving; otherwise, once the days are up, the phone only has their own points, and others' points come back only after reconnecting.

### Projects kept in the app only

For **Collaborative**, **Individual** and **Confidential** teams (and Custom teams that keep less than "everything" on the phone), the project on members' phones is not in the GeoCrew folder but in GeoCrew's own folder, and its card on the home screen says **In the app only**. The leader's own phone is not affected and keeps it in the GeoCrew folder.

All three have these limits:

- The project cannot be seen on the **Files** page or from a computer, and cannot be copied off with a cable.
- While the project is open, screenshots and screen recordings by the system come out black, and its content does not show in recent apps; the map menu has no screenshot.
- Photos and files cannot be opened in other apps: in the form, tapping one says **This team's files can't be opened in other apps**, and in chat, **Files of this team can only be viewed in GeoCrew**. Photos can still be seen large inside GeoCrew.
- When the project is closed, its files are encrypted with a key on this phone, and only GeoCrew on this phone can open them.
- When the project is closed, photos and files received in chat are deleted; files on messages not yet sent are kept.
- No daily backups are made (chapter 2).
- Whether you can export depends on the team type: **Collaborative** and **Individual** only their own, **Confidential** not at all.

**Confidential** teams ("online projects") also:

- When the project is closed, only changes not yet sent are kept, and the rest is deleted; it is fetched from the server again when opened.
- Opened with no signal, you only see your data not yet sent, and the map says **Can't reach the server. Only your data not yet uploaded is shown**.
- The card on the home screen shows no point count and no map thumbnail.

When an **Individual** project is closed, only your own data and what has not been sent yet are kept; a **Collaborative** one keeps everything.

When the team type changes, the project moves by itself when syncing, with the message **As the team set, the project is now kept inside the app** or **The project is now in the GeoCrew folder on this phone**.

## Members and roles

On the team page, tap **Members** to open the members page:

- Each member has a row with their name, marked **Leader**, **Me** or **Read only**.
- While the members page is open, people who are online have **Online** under their name.

Before anyone else joins, it says **No other members yet**.

### What the leader can do to members

The leader taps the ⋮ on someone else's row:

| Item | What it does |
|---|---|
| **Hand over the lead** | Give the leader role to this person; see below |
| **Make read-only**, **Let them edit again** | A read-only member can only look, and cannot change any data |
| **Make a phone change code** | For when this person has lost their phone; see "Switching phones" |
| **Remove** | After you confirm **Remove name?**, their phone can no longer sync with the team |

When a read-only member changes data, the server does not take it when syncing, and it shows in **Changes the server refused**. The phone does not warn them while they change it, so when you make someone read-only, it is best to tell them in person.

Single layers can be made read-only too; see chapter 6.

## Switching phones

### Moving to a new phone yourself

1. Sync once on the old phone. If some changes have not been sent, you see **n changes not sent yet. Sync first**.
2. On the old phone's team page, tap **Switch phones**.
3. Note down the **Phone change code** and the **Server ID code**. The code says **Valid until time, once**. You can tap **Copy**.
4. On the new phone, tap **Join a team** on the home screen and choose the **Phone change code** page.
5. Fill in **Server address** and the code, and tap **Join**.
6. Check the server ID code.

The new phone goes on with your role and name; you do not count as a new member.

### A lost phone

Ask the leader to tap the ⋮ on your row on the members page → **Make a phone change code**, and send you the code, then follow step 4 above.

**When the leader's own phone is lost**: only the person themselves and the leader can make a phone change code, and the leader cannot make one for themselves. Ask whoever runs the server to hand the leader role to a trusted teammate with an admin command (how is in the server's instructions). The new leader then makes you a phone change code, and once you have switched phones, has the leader role handed back to you. Until then, everyone in the team can collect and sync as usual, but nobody can add people, change roles or dissolve the team. (The server needs a version with this admin command. To be checked: which version brings it.)

This depends on whoever runs the server having time, so as the leader:

1. Before changing phones, always tap **Switch phones** on the old phone and note the code first.
2. The code is only valid for 10 minutes, so it cannot be noted down in advance. Before a long trip where something might happen to the phone, hand the leader role to a trusted teammate, and take it back when you return.

### Someone signed in as you

A phone change code, and signing in to the web page, both add a device of yours, which can see and change everything you can. So your phone tells you:

- That a phone change code was made for you, by yourself on another device or by the leader, and until when it is good.
- That there is a new device, asking whether it was you. **It was me** settles it; **Not me: sign it out** cuts it off at once, and what it had not sent yet cannot be sent any more.

One added while the phone was not connected is told the next time you open the project and it connects. A web page login you agreed to on this phone is not asked about. With **Stay connected in the background** on, a notification comes while the screen is off; tap it to deal with it.

## Handing over the lead, leaving and dissolving

### Handing over the lead

1. The leader taps **Hand over the lead** on the team page (or the ⋮ on someone's row on the members page → **Hand over the lead**).
2. Choose a member, confirm **Hand the lead to name?**, and tap **Hand over**.
3. After that you are an ordinary member, and the team page shows **Leave the team** instead.
4. When the new leader's phone is online, they can settle conflicts on the conflicts page at once, without syncing first.

The leader cannot leave the team directly: it says **The leader must hand over to someone else before leaving**.

### Leaving the team (members)

1. On the team page, tap **Leave the team**.
2. Confirm **Leave the team?**. If some changes have not been sent, it says how many.
3. Tap **Leave**.

After leaving, the project stays on the phone as your own project and no longer syncs with the team. Depending on the team type, only your own data may be kept (**The project keeps only what you collected and stops syncing with the team.**), and a Confidential team's project is deleted from the phone.

### Dissolving the team (the leader)

1. The leader taps **Dissolve the team** on the team page.
2. Confirm **Dissolve the team?**: after dissolving, nobody can send changes, and all the data stays on the server.
3. Tap **Dissolve**.

The leader's project becomes an ordinary project again.

**When you need the team again**: open the project on this phone and tap **Open your old team again** on the team page. What you changed in the project since goes to the team too. Members' phones go on at their next sync, without joining again.

- Of the phones, only the one that dissolved the team can do this. If it was lost or changed, or GeoCrew was uninstalled, open the team on the web page: **Manage**, **Team settings**, **Open it again** (chapter 14). That takes a computer still signed in as the leader, or someone who may change the team. In a Shared team, members' phones sync once and go on; in the others their phones have left and come back with a phone change code.
- Without such a computer, ask whoever runs the server to open the team there and hand the leader role to a teammate still using it.
- While the project can still go back, layers and fields the team has cannot be deleted or renamed. If you do not mean to open the team again, tap **Do not go back** on the team page: the project is your own from then on, to change as you like or to share with another team. This cannot be undone.

### Leaving when the server cannot be reached

If the server cannot be reached when leaving or dissolving, you see **Cannot reach the server**, and can tap **Leave on this phone only**. This only disconnects this phone; on the server you are still a member.

Once the server can be reached, open the project and tap **Go back to your old team** on the team page: it syncs again, and what you changed since goes too. If the leader removed you meanwhile you cannot go back, and join again with a new invite code. If you do not mean to go back, tap **Do not go back**.

**The leader had better not tap Leave on this phone only.** The team is not dissolved and you are still its leader, but until you go back nobody can add people, change roles or hand over the lead. If it can wait, tap **Cancel**, and dissolve the team where the server can be reached.

A project kept inside GeoCrew only, not in the phone's storage (a secret team's, for example), is treated as when you are removed, and cannot go back.

### Removed from a team, or the team dissolved

When you are removed from the team, or the leader dissolves it, the next sync tells you:

- **You're no longer in the team. The project keeps only what you collected** or **The team was dissolved. The project keeps only what you collected**;
- for a Confidential team: **You're no longer in the team. The project was removed from this phone** or **The team was dissolved. The project was removed from this phone**, and you go back to the home screen.

For a Shared team, the whole project stays on the phone.

## Other things in a team project

- **Layers and fields**: which can be changed offline and which need a connection, see chapter 6, "Changing layers and fields in a team project".
- **Layers deleted by a teammate**: see chapter 6.
- **Daily backups**: a team project cannot go back to how it was before; you can only **Save as a new project**; see chapter 2.
- **Point names repeat**: each phone numbers its own points from `D001`; see "Names used twice" below.
- **Sharing my position**: see "Sharing positions" below.
- **Showing names**: on the map, tap **Menu** → **Map** → **Show names**, and under each feature's label is who last changed it, or who collected it; see chapter 3.
- **Chat**: see chapter 10.
- **Looking at team data on a computer**:
  1. In a browser on the computer, open the team server's address. The web page shows a code (and a QR code).
  2. On the map of the team project on your phone, tap **Menu** → **Project** → **Sign in on a computer**.
  3. Fill in that code in **Code on the computer** and tap **Next**. You can also scan the QR code on the web page with the phone's camera.
  4. Confirm **Let "computer" use your account?** and tap **Allow**. **Only allow it on your own computer.**
  5. It says you are signed in, and the computer can show the team's data.

  What the web page can do is in chapter 14, "The web console".

  Things to watch:

  - **Do not allow a code or QR code that someone else sent you.** Whoever's computer shows the code on its web page signs in with your account.
  - The computer's name in the confirm box (for example "Windows · Chrome") is what the computer says about itself, and is no proof.
  - Always tap **Sign out** on the web page when you are done. The confirm box says it can be signed out later from the team's device list, but the phone has no device list yet. If you forget to sign out, or allowed the wrong one, for now the only way is for the leader to remove you from the team (which also stops the web page), and for you to join again with an invite code, as a new member. (To be checked: whether a device list will come.)

## Names used twice

The point name filled in when placing a point (chapter 4, "Point names numbered for you") only looks at the points on this phone. When two people each place a point while offline, both get the same number; in an **Individual** team everyone only sees their own points and starts from `D001`.

### First, a prefix of your own

1. On the home page tap **Settings**, and under **Team** tap **Prefix for my points' names**.
2. Enter a letter or two, your initials for example, and tap **Save**.

From then on your new points in team projects are called `LD001`, `LD002` and so on, counted on their own from 001, not on from your teammates'. Other projects get no prefix, and points already there keep their names.

### When names repeat already

If, after a sync, points of two people in one layer have the same name, you see **n point names are used by two people**; tap **View**. The same ones are said only once; later, tap **Names used twice** on the team page.

That page lists them name by name, says whose each point is, and opens it on the map. **GeoCrew renames nothing**: agree on it, then whoever collected a point renames their own, saves and syncs.

- Only names with a number in them, in point layers, are looked at. Lines and areas are often named after a rock unit or a road, and points may simply be called "well" or "outcrop": those may well share a name.
- Only points on this phone count: in an **Individual** team, only those who see everyone's points (the leader, for example) are told.

<!-- Screenshot: the Names used twice page; the dialog with the prefix -->

## Tasks

The leader picks a place on the map, writes what to do there, and gives it to one person or several. They see a flag on their map, open it, walk there, and say when it is done, with photos if they like. Tasks are kept apart: they are in no layer, and exporting a layer does not include them.

<!-- Screenshot: task flags on the map and an open task card -->

### Giving a task

1. On the map of a team project, tap **Menu** → **Project** → **Give a task**.
2. Choose **Point**, **Line** or **Area** and tap the place on the map. A line needs at least two points, an area three. The backspace icon takes back the last one.
3. Tap **Next**, write **What to do**, tick **Who should do it**, and tap **Choose time** if it has to be done by a certain time.
4. Tap **Send**.

To send someone to a feature that is already mapped, tap it on the map and tap **Give a task** in its form. The team must have the feature already. If someone you chose cannot see it, the task is not sent, and you are told who.

Giving a task needs signal. If it does not go, what you wrote is still there; try again once there is signal.

Who may: anyone with the permission to give tasks. **In a new team of any of the four types, members have it from the start**, so members can give each other tasks too. The server can take this permission out of the member role, so that only the leader gives tasks, but the phone has no setting for it yet.

### Getting a task

- With the map open and signal, a line at the bottom says who gave you a task; tap **View**. To be told with GeoCrew in the background too, turn on "Staying connected in the background" (below).
- A purple flag is yours to do, a grey one is someone else's, a red one is past its due time. Tasks that are done or cancelled are not drawn.
- Tap a flag for its card. All tasks are under **Menu** → **Project** → **Tasks**, or **Tasks** on the team page.

On the card:

| Button | What it does |
|---|---|
| **Go there** | Same as going to any point: a line, the direction and the distance, see chapter 3. Others now see that you are **On it** |
| **Done** | Add a word and photos if you like (up to 9), then tap **Done** |
| **Not done yet** | If you said done by mistake, this puts it back to being under way |

**You can tap Done without signal.** The card says **Not sent yet. It goes by itself once there is signal**; it goes when there is signal and GeoCrew is open, in whatever project. Photos are slower than words, so your words arrive first. If you no longer want to send it, tap **Do not send**. When the server refused it, the card says why: tap **Send again** or **Do not send**.

### Seeing how it goes

On the card, whoever gave the task and the leader see for each person **Not seen yet**, **Seen**, **On it** or **Done**, and what they wrote and photographed. People given the same task see whether the others are done, not their words or photos.

**Change task** changes what to do, who does it and the due time. Someone taken off no longer has the task; what they reported stays. After **Cancel task**, those it was given to see **Cancelled**; **Bring back** undoes it. The leader, whoever gave the task, and those who may give tasks and rank above the giver can change and cancel it.

## Review

The leader can have every feature collected in a layer reviewed: passed, or returned saying what is missing. Other layers stay as they are.

<!-- Screenshot: the review page with a feature returned to me and what is missing; on the map, the red arrow beside a returned point -->

### Setting it up (the leader)

1. On the layers page, open the layer's menu and choose **Under review**.
2. Turn on **Features are passed or returned one by one** and tap **Save**. This needs the server.

Turn it off the same way. What was decided is kept, and is back when it is turned on again.

### Reviewing features

This needs the review permission; the leader always has it.

1. Open **Menu** → **Project** → **Review** and tap one under **To review**: the map goes to it. Or tap a feature on the map.
2. The top of its form says where it stands. Tap **Pass**, or **Return**, write what is missing and tap **Return** again.

- Tapped the wrong one? **Take back** makes it not reviewed again.
- If someone changed it while you were looking, you are told so, and the form below shows it as it is now: look again and tap **I have looked**, then review it. A reason you had half written is still there.
- What you changed in the form yourself has to be saved and synced first; otherwise you would pass it as it was.
- Reviewing needs signal.

### Several at once

1. On the **Review** page tap **Review several** and tick them one by one, or tap a layer's name to tick all of its features.
2. Tap **Pass** at the bottom and confirm; or tap **Return** and write one reason for all of them.

You are then told how many were marked, and how many were not and why. Those stay ticked: open them and look. The × at the top right, or the back button, ends picking.

For going through them one by one beside their photos and the map, the web console on a computer is better.

### Returned to you

- On the map a dot with an arrow stands beside a returned feature: red for one you collected, orange for someone else's.
- The **Review** page starts with **Returned to me**: what is missing and who returned it. Tap one and the map goes to it.
- Complete it, save and sync as usual. Once changed it waits to be reviewed again, and the reviewer sees why it was returned. Adding a photo counts as a change.

A review is not a field: it is in no attribute table and no exported file.

## Statistics

On the team page tap **Statistics** to see how much everyone collected each day, and how far the tracks go.

1. Pick the days at the top: **Today**, **Last 7 days**, **Last 30 days**, **All**, or **Pick days** for your own first and last day.
2. **Each person**: how many features they collected, and the length of their tracks.
3. **Features each day**: a table with the latest day on the left; slide it to see earlier ones. With many days a column is a week or a month.
4. **Each layer**: tap a layer, then a field (rock, say), to see how many there are of each kind.

<!-- Screenshot: the statistics page with each person and the table of days; a layer divided by rock -->

- Only what you may see is counted: in a team where you see only your own data, it is your own.
- The server does the counting, so it needs signal; what teammates have not synced yet is not in it.
- A feature counts for whoever collected it, on the day it was collected, whoever changes it later. Deleted ones do not count.
- **Tracks** are the lines in track layers only; their length leaves out ups and downs.

## Open in QGIS

The team's data opens straight in QGIS or ArcGIS on a computer, with nothing to export and send. It can be looked at, not changed; what teammates sync is there after a refresh.

### Make a token

1. On the phone's team page tap **Open in QGIS**. The address is at the top.
2. Tap **New token**, say which computer it is for, and tap **Make**.
3. **The token is shown only this once**: enter it in QGIS now, or copy it. Only **I have it** closes it.

Make one for each computer. Should a computer be lost or lent, come back to this page, tap the bin beside its token, then **End**: it stops working at once.

<!-- Screenshot: the Open in QGIS page with the address and the list of tokens; the dialog with a new token -->

### Connect in QGIS

1. **Layer** → **Add Layer** → **Add WFS / OGC API - Features Layer** → **New**.
2. Any name; for **URL** enter the address from the phone.
3. For **Authentication** choose **Basic**: any user name, and the token as the password (capitals and dashes do not matter).
4. For **Version** choose **OGC API - Features**, press **OK**, then **Connect**, pick the layers and press **Add**.
5. To have it refresh by itself: double-click the layer → **Rendering** → refresh at an interval, 60 seconds.

### What you will see

- The same as you may export: without permission to export you cannot make a token; in a **Collaborative** team a member sees only what they collected, the leader everything. The page says which layers have only your own, and which are not there.
- Layers keep their own coordinate system, with the same numbers as on the phone. Each feature has two more columns: `collected_by`, who collected it, and `collected_at`, when.
- Photos and recordings are not in it.
- Leave out layers with no features yet: QGIS cannot tell whether they are points or lines. Add them once something was collected and synced.
- If the server uses its own certificate, QGIS reports SSL errors the first time: press **Save SSL Server Exception**. Do that on a network you trust, such as the office's.
- When you leave the team your tokens stop working; files already saved on the computer stay.

## Calling for help, roll calls and going out

All three are on one page. To open it: on the map, **Menu** → **Project** → **Help, roll call, going out**; or tap SOS at the top right of the chat's lobby. They are messages of the lobby too: tapping **Call for help**, **Call the roll** or **Report going out** on such a message opens the page.

<!-- Screenshot: the page, and the alarm over the screen when someone calls for help -->

**Every member can use them**, read-only ones and those who may not write included, and the leader cannot turn that off. Only calling the roll needs its own permission.

> **GeoCrew reaches your teammates through your team's server. It does not call the emergency services.** When a life is in danger and you can phone, phone them first.

### Calling for help

1. Write a few words if you can. You do not have to.
2. **Hold "Hold 3 s for help"** until the ring is full. If you let go before that, nothing is sent.

Once it is out:

- Your position goes with it. Without one yet, it follows as soon as there is one, and it is updated when you move.
- On teammates' phones, with GeoCrew in front, the whole screen turns red and the alarm sound plays, with the ringer off too. It says who and how far away. They tap **I am coming** or **I cannot**, and you see how many have seen it and who is on the way.
- On the map, whoever calls for help is a red ring with their name.
- A red strip stays at the top of everyone's screen; tap it for more.
- Tap **I am fine now** when it is over. The leader can end it too.

**Without signal**, the strip keeps saying **Your call for help has NOT gone out**. It is tried again every ten seconds or so (with signal coming and going, one try may take half a minute to tell), and the words change only once it is out. Keep GeoCrew open and move to high ground or where there is signal.

**On a Wi-Fi that wants a sign-in, or a router out of credit**, the strip says **this network does not reach the server**: sign in to the Wi-Fi, or turn it off and use mobile data; GeoCrew goes on trying. If it says **Your call for help cannot go out**, the server refused it (the team was dissolved, for one) and it is not tried again: reach them another way at once.

 **With the screen locked or another app in front, the phone may stop GeoCrew from trying.** If GeoCrew is closed and opened again, it goes on trying.

**With GeoCrew not in front**, only those who turned on "Staying connected in the background" (below) are alarmed; the others see the call when they open the team project. **Before going out, everyone should turn it on.**

### Calling the roll

1. Tap **Call the roll**, write what everyone should do, and choose **Answer by**.
2. Tap **Call the roll** in the dialog.

Members tap **I am here**, or **I am here, with my position**. Only whoever called the roll, the leader and those who may see members' positions see that position. The card lists who has not answered, in red once the time is up. Tap **End roll call** when you no longer wait. Answers that come later are still noted.

### Going out alone

Before you go, tap **Report going out**, write **Where to**, choose **Back by** (GeoCrew does not fill it in for you), and tap **Report**. Your position goes with it. Once back, tap **I am back**.

**If you have not by then, the server tells the whole team**: an alarm over their screens, and the place you set out from on their maps. It does so even if your phone is dead or without signal. For someone back without a phone, the leader can tap **They are back**.

Without signal the report waits, and goes once there is some. If it arrives after the time you gave, the server treats you as late at once.

## Staying connected in the background

Normally you hear from the team only while GeoCrew is open in front. With this on, you hear with the screen off and in other apps too. Each project has its own switch, off by default.

### Turning it on

1. Open the team page (**Menu** → **Project** → **Team**).
2. Turn on **Stay connected in the background**.
3. The phone asks two things; allow both: **notifications** (without them you see nothing), and **no battery optimisation** (without it, nothing may reach you once the phone sleeps). A red line under the switch says what is still missing; tap it to change that.

From then on a notification stays in the shade with the project's name and **connected to the team**, or **no connection, trying again** without signal. **Connected, but what was missed is not read yet** means the signal is too weak: only **connected to the team** means you have it all. Pull the shade down to see how it stands.

### What you are told of

| What | Sound |
|---|---|
| Someone calls for help; someone out is late back | The alarm sound, with the ringer off too, for a minute or until you tap it or swipe it away |
| A roll call (again when its time is up and you have not answered); you are late back yourself; your own roll call is due and someone has not answered | An ordinary notification |
| Someone mentions you, writes to you, or gives you a task; a feature you collected is returned | An ordinary notification |

Tap a notification to open its page. One about a call for help that is over, or a roll call you answered, goes away by itself. What you missed without signal comes once you are connected. Of several direct messages from one person only the last stays.

### Notes

- **Sharing your position goes on too.** For a project with **Share my location** on, it is sent with the screen off as well; the notification says **Sharing my location**, and **Stop sharing my location** on it stops it at once.
- **It uses more battery**: the phone cannot sleep fully and stays connected. For a whole day out, take a power bank.
- **After restarting the phone, open GeoCrew once** for it to connect again. If it was cut off for more than 20 minutes, a notification says from when to when, and what you missed in that time comes then.
- If the phone ended GeoCrew and started it again by itself, the team is connected but your position is not sent; the notification says **Your team cannot see where you are now**. Open GeoCrew once and it goes on.
- Some phones close apps in the background by themselves. Lock the screen for a while and see whether the notification is still there; if not, allow GeoCrew to start by itself and run in the background in the phone's settings.
- After another network, no network, or the phone's sleep, it connects again by itself.

## Sharing positions

Lets teammates see where you are in the field. Only team projects can use it; in a project of your own the button is grey.

### Turning it on

1. Open the team project's map.
2. Tap **Menu** → **Location** → **Share my location**.
3. If GeoCrew does not have the location permission yet, the system asks first; choose to allow it (with "Precise"). Without it, sharing cannot be turned on.
4. Once on, there is a small location-sharing icon next to the project name at the top of the map, showing that you are sharing.

To turn it off, tap **Stop sharing my location** in **Menu** → **Location** likewise. Your dot on teammates' maps goes away at once.

### Notes

- **It only sends while the map is open in front.** It sends every 10 seconds. Going back to the home screen, switching to another app or locking the screen stops sending; going back to the map sends again. It does not send while recording a track in the background either. To send all the time, turn on "Staying connected in the background" (above).
- **Leaving the map does not turn sharing off.** It only pauses: on teammates' maps your dot stays at your last position, and turns grey after 5 minutes. For teammates to stop seeing you, tap **Stop sharing my location**.
- **It is remembered for each project separately**, also after closing and opening GeoCrew again: the next time you open that project's map, it goes on sharing. It is off by default.
- **It sends the longitude and latitude from the phone's positioning**, whatever coordinate system the layers use. Positions are only kept in the server's memory for 15 minutes, and are not written into the team's data; a server restart loses them. To keep the route you walked, record a track (chapter 5).
- Whether to share is up to each person; the leader cannot turn it off, or turn it on for you.

### Seeing where teammates are

- A teammate is an orange dot on the map, with their name next to it. One not updated for 5 minutes turns grey.
- Your own position is still the blue dot, kept apart from your teammates'.
- When you open the map, you see the last positions of teammates who shared in the past 15 minutes.
- You need the "see members' positions" permission to see them. In the four team types everyone has it; with a custom role that lacks it, you see nobody's position.
- After the leader removes someone who is sharing, or takes "see members' positions" away from a role, dots already shown do not go away at once: they go when people leave the map and come back; a removed person's dot can still be seen for 15 minutes by people who newly open the map.
- **Dots turn grey, then disappear.** When a teammate leaves the map, runs out of battery or loses signal, and no new position comes for 5 minutes, their dot turns grey; after 15 minutes, it is taken off the map.
- The web page (see "Looking at team data on a computer" above) also shows teammates who are sharing.

## Common situations

- **After syncing, teammates' points do not show**: first check for unsaved changes; save and sync again. If they still do not show, ask your teammates whether they saved and synced.
- **A value I changed was replaced**: look in **Conflicting changes**: your value is still there, and **Use the other change** puts it back.
- **A point I deleted came back**: most likely you had just changed it before deleting it, the phone had not yet fetched back that change of yours, and the server thought someone changed it after you and did not delete it (**Conflicting changes** has an entry **Not deleted: someone changed it at the same time**). Tap **Delete** there, or save and sync once first and delete it again.
- **Members cannot see points others collected**: that is how an **Individual** team works.
- **After syncing, some of teammates' points are gone**: most likely the leader narrowed what you can see; see "When you are allowed to see less" above.
- **Export is grey in a member's project**: the team type does not allow exporting, and you see **This team's data can't leave the app**.
- **After switching phones, my name and role are gone**: join with the **Phone change code**, not with an invite code. Joining with an invite code makes you a new member.

## Why it works this way

- **Merging by field, not by whole feature**: in the field, one person often fills in the rock type and another the photo notes, each changing their own fields. Comparing whole features, whoever synced later would wipe out what the first person changed; comparing by field, it is only a conflict when two people changed the same cell.
- **Conflicts are not decided for you**: both values may be right (for example, two people looked at the same outcrop at different times), and only a person can judge. So the server takes one first, records the other as a conflict, and waits for someone to choose, without quietly losing either.
- **Discarding a refused change leaves the data on the phone as it is for now**: GeoCrew does not delete data for you. After discarding, the change is not sent, and cannot be sent again; on the phone it stays as you changed it for now, and teammates do not see it. To match the team, change it back yourself. If you are waiting for the leader to give you permission, do not discard; keep it to **Send again** later.
- **Phone change codes expire and work once**: with a phone change code, someone can join the team with your role and name, and the data they change all counts as yours. So a code is valid for 10 minutes, stops working once used, and making another stops an earlier unused one. The protocol says your other devices should be told when one is made and used, but the current server only records it in the team's activity log, and your other phones show nothing. Do not send phone change codes to group chats.
- **Checking the server ID code**: an address can be faked (for example, by connecting to someone else's Wi-Fi with the same name). The ID code is the fingerprint of the server's certificate; only if it is the same as the one the leader gave you are you connected to your own team's server.
