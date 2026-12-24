# 14. The web console

> Status: experimental; not used by a real team yet.

Look at the team's data in a browser on a computer: a leader who stays behind sees what everyone has collected and where they are. Only team projects have it. How to sign in is in chapter 9, under "Looking at team data on a computer".

On the web page you can look at the data, change it and count it, chat, give out tasks and call the roll. Photos still have to be looked at on the phone.

## Map and layers

- When it opens, the map goes to the team's data. A point or two recorded far away (saved without a fix as 0°, 0°, say) does not make the map zoom far out.
- On the left (at the top of a narrow window) are the layers; untick one to hide it. The number beside it says how many rows it has.
- What teammates sync up shows by itself, without reloading. A feature that just came in is bright yellow for 10 seconds.
- Click a feature on the map: it is ringed, and each of its fields and who collected it are listed. Click an empty place to put them away.

### Colours and labels

The web page draws each layer in the style set on the phone (chapter 6, "Style"), and follows when the leader changes it:

- One colour, by category, by class and by rules are all the same, and so are the points' shapes and sizes, the widths of lines and the fill of areas.
- Dashed, dotted and dash-dotted lines and the colour round points and areas are the same too. A class with a size, shape, width or kind of line of its own is drawn in that.
- Labels worked out by an expression are worked out here as well; one that uses something only the phone can work out gives way to the field, and the layer says so.
- Labels use the same field and run along lines; where they crowd, only some show until you zoom in.
- Attitude symbols are drawn too, and turn with the map.
- A layer set to show only when zoomed in does so here as well, and says **Shows when zoomed in** under its name.
- Areas are at the bottom, lines in the middle, points on top; within each, the layer higher in the list is on top.

For a layer coloured by something, click **>** beside its name to see what each colour means. Small text under a rule:

- **Cannot be used: a field in it is gone, or was renamed**: the phone cannot use it either; change it in the style on the phone.
- **The web page cannot work this one out**: its condition uses something only the phone can work out, such as date functions or `fid`. Its features have another colour on the web page; go by the phone.

A layer nobody has set a style for gets a colour here by the order the layers were made, which may differ from the one on your phone; set a colour on the phone and it is the same everywhere. A layer's opacity, its filter and the groups are each phone's own, and the web page does not follow them.

### Layers in projected coordinate systems

Layers in metres are converted for the map and lie in the same place as on the phone. It knows:

- the Gauss-Krüger systems of CGCS2000, Xian 1980, Beijing 1954 and New Beijing, 3° and 6° zones, with or without the zone in front of the easting;
- WGS 84 UTM, Web Mercator, and the grids of Hong Kong 1980 and Taiwan's TWD97;
- your own systems: with a central meridian of their own, or with seven parameters.

Without seven parameters, longitudes and latitudes on Xian 1980 and Beijing 1954 are used as if they were CGCS2000, as on the phone; they can be some tens of metres to over a hundred metres off.

Small text under a layer:

- **Its coordinate system is not known here, so the map leaves it out; the phone shows it**: it is none of the above. Its table still opens.
- **Rows are not on the earth, so the map leaves them out: their coordinates are probably wrong**: for example metres in a layer in degrees. Find them in the phone's table and correct them, or import again with the right coordinate system.

## Table

Click **Table** beside a layer to list its rows under the map; the last two columns are **Collected by** and **Collected at**. Choose another layer at the top left. Tens of thousands of rows, or a hundred thousand, scroll as well.

- **See it on the map**: click a row; its feature is ringed and the map goes there. A row without a position leaves the map where it is. Double-click a row, or press Enter on it, to open all its fields.
- **Choose several**: hold Shift and click another row to choose all between them, and the map zooms to show them; hold Ctrl (⌘ on a Mac) to add or take away one at a time.
- **With the keyboard**: click the table, then use ↑ ↓, PageUp, PageDown, Home and End.
- **Sort**: click a column's name for smallest first, again for largest first, a third time for no order. Hold Shift and click another column to sort by it too; the 1 and 2 beside the names say which counts first. Empty ones always come last.
- **Search**: type in **Search this table**; rows with the text in any column stay. With several words, a row needs them all.
- **Filter a column**: click the funnel beside its name. For numbers give the least and the most; for text, what it contains, or tick some of its values; or **Only the empty ones**.
- After a search or a filter, tick **Only these on the map** and the map shows of this layer only what the table does. **Clear** goes back to all, and so does closing the table.

### Saving as a file

Click **Save as file** at the top right of the table:

- **Save as CSV table**: for Excel or WPS. A layer of points has two more columns, longitude and latitude, and a third for the height when any was recorded with one; lines and areas have no shape in it.
- **Save as GeoJSON**: with the shapes, for QGIS or ArcGIS Pro.
- What the table shows now is saved; what a search or filter hides is not. With rows chosen, tick **Only the … chosen** to save just those.
- What you may save is what you may export on the phone (chapter 9, "Team types"): everything in a Shared team; only your own in Collaborative and Individual ones, with how many were left out written below; nothing in a Confidential one. The leader can save everything.
- Photos are not in the file; to have them too, export on the phone (chapter 8).

## Tools

Click **Tools** at the top. What you measure or work out stays on your page, changes nobody's data, and is gone when you close it.

- **Distance**: click along the way and double-click to finish. You see the whole length, and how long the last leg is and which way it goes.
- **Area**: click the corners in order round the edge; from the third on there is an area and a length all round. When the edges cross there is no area: click **Undo last point** and go on in order.
- **Buffer**: choose a layer to start from (or choose some features first, on the map or in a table), write how many metres, and click **Work it out**. The map shows how far that reaches; below are the features of other layers it touches. **Choose and show** selects them in the table and on the map, and from there they can be saved as a file. It cannot be kept as a layer; for that, use the analysis on the phone.
- **Heat map**: choose a layer of points to see where they are close together, or a number field to see where it is large. Drag **Each point reaches** to make it coarser or finer. It is for a rough look only: places nobody sampled get a colour too, so do not read it as a map of grades.
- **Print**: choose A4 or A3, landscape or portrait, a scale and a title. The sheet has the map, a legend, a north arrow, the scale and the longitude and latitude at its corners, and no base map.
  - The middle of the map is the middle of the paper. To print another place, close this and move the map there; untick layers you do not want.
  - After clicking **Print**, choose 100% or actual size in the browser's dialog, or the scale will not be right. You can save a PDF there too.
  - What you may not take away is not printed; which layers those are is written at the top.

## Changing data

What you may change is up to the leader, as on the phone (chapter 9); without the right to, the card has no such buttons. What you save goes to the whole team at once.

- **Fields**: click a feature on the map, then **Edit fields** on its card, and **Save**. Only the fields you changed are sent.
- **Move a point**: click **Move**, then the new place on the map, or drag it, and **Save**.
- **Lines and areas**: click **Edit shape**. Drag a circle to move a corner; drag a small dot between two corners to add one; click a corner, then **Remove this corner**. **Step back** takes back the last of these. With too many corners, zoom in first. Corners you do not touch keep their coordinates and heights to the last digit.
- **Add**: click **+** beside a layer, click the point, or along the line or round the edge, then **Next** to fill in the fields. In a table without positions you go straight to the fields. An area whose edge crosses itself cannot be saved.
- **Delete**: click **Delete** on the card, then once more.
- **Undo**: after each change a strip says **Saved**; **Undo** takes it back. Only the last change can be undone, and a field someone else has changed since stays as it is: the strip says which.

**Two people changing the same row**: if they changed different fields, both stay. If it was the same field, the later one counts, and the card shows what each wrote for you to choose **Keep current** or **Use the other change**; the yellow strip at the top lists them all. When one person deleted a row while another changed it, the row stays for now, with who did which, and you choose **Fine, leave it** or **Delete it anyway**. The leader, or one of the two, can choose.

Photos and JSON fields cannot be changed on the web page yet.

## Review

The team leader clicks **Review** at the top and ticks the layers to review. Everything in them is then **To review**; the number on the button is how many are left.

Whoever has the permission to review (the leader always does) goes through them one by one: the map goes to each, with its photos and fields beside it. In a window as narrow as a phone, the map is the upper half.

- **Pass** goes on to the next one.
- **Return** asks what is to be changed, such as "no attitude, please measure one". Whoever collected it sees that on the phone and on the web page.
- **Take back** undoes the last one.
- Keys work too: `P` passes, `R` returns, `J` is the next, `K` the previous; `Ctrl` + Enter sends the reason.
- To start from a certain one, click it on the map.
- **Filter** on the left counts here too: only yesterday's, or only one person's.

What was returned comes back to **To review** once it is changed, with the reason of last time above it. So does something that had passed. If the one you are looking at has just been changed, the new version is shown first and you are asked to look again; it does not pass unseen.

For those without the permission, the number on **Review** is how many came back to them; open it to see why.

A review is only a mark and locks nothing: what has passed can still be changed. It is not a field of the layer either, so tables and exported files do not have it.

## By person and by time

Click **Filter** on the left:

- click names to see only what those people collected;
- click **Today**, **Yesterday** or **Last 7 days**, or **Choose days** for a first and a last day.

The map and the tables follow together, and a layer then says "3 of 64". **Show all** ends it. Unticking a layer on the map closes its table as well.

**Collected at** is when the row was first saved, and does not change however it is edited. Rows from before the server was updated have no such time: for them it is the earliest any field was filled in. Days are those of your computer's time zone.

## Photo wall

Click **Photos** at the top right: every photo of the team, by day, the newest first. Choose a layer, who took them, or which days at the top.

- Click a photo to go to the feature it hangs on, on the map. If the filter on the left hides that feature, the top of the page says so; **Show all** brings it back.
- **Enlarge** shows the original. While the phone that took it has not uploaded the original, the page says it could not be loaded.
- Only photos are here; recordings, videos and other files are under review and chat.

## Statistics

Click **Statistics** at the top right to count what the team collected: rows by day, by person and by layer, the length of lines and tracks, and at the bottom a table of people and days. It counts what you can see, without what was deleted; a row someone else edited still counts for the one who collected it.

- Choose the time at the top: **Last 7 days**, **Last 30 days**, **All time**, or **Choose days**. Over a long time there is one column a week, or a month.
- Choose a layer, then a field to divide it by, to see how many rows there are of each rock or each kind.
- Point at a column to see who collected how many that day; or click the chart and use ← →.
- **Save as CSV** saves what is shown: each line is one person's rows and kilometres on one layer on one day, for Excel or any spreadsheet. A text that begins with `=`, `+`, `-` or `@` gets a `'` before it, so that it is not taken for a formula. Divided by a field, it can be saved only by someone who may take all of that layer away.
- Kilometres are level distances, without going up or down. If the page says that the server does not know the coordinate system of some lines, those are not in them.

While the page is open, new rows are counted in about every half minute.

## When someone calls for help

When a teammate calls for help on the phone, the whole page turns red and says who it is, what they wrote and how long ago, with a sound every two seconds. They are told that you have seen it.

- **Show on map**: the map goes to them. The red **SOS** is where they are, and moves when they send a new position.
- **I am going**, **I cannot go**: tells everyone. Who has answered what is listed below.
- **Close**: puts it aside and stops the sound. Until the call is ended a red strip stays at the top; click it to open the call again.
- **They are safe: end the call**: only the leader has it; make sure they are safe first. The one who called can end it on the phone too.

Browsers let a page make a sound only after something in it was clicked, so click anywhere once after opening it if you are keeping watch. With the computer muted or the page closed, you will not be told.

Calling for help is done on the phone; the web page cannot do it.

## Roll calls and outings

Click **Roll calls, outings** at the top right: those still open come first, then those ended within a day.

- **Call the roll**: for the leader, or whoever may call it. Write what everyone should do, choose how long they have, and click **Call the roll**. It reaches every phone.
- **Who has not answered**: the card says how many have, names those who have **Not yet**, and has **Show on map** for those who sent where they are. When the time is up with someone missing, a yellow strip at the top says how many. Click **End the roll call** once you know about everyone.
- **When someone else calls it**: a yellow strip at the top says so; click it, then **I am here**.
- **I am going out**: write where to and with whom, and choose when you will be back. Once back, click **I am back**.
- **Someone not back in time**: every phone and web page of the team says so. The page changes colour, makes a sound, and says where they went and when they meant to be back. **Show where they were last** is there if they have shared their position. **Got it** puts it aside; a red strip stays at the top, and a red **!** on the map marks where they left from. For someone who is back but has no phone, the leader clicks **They are back: say so for them**.

## When the server cannot be reached

Without a network, or with the server stopped, the top of the page says it is cut off and since when. The map, positions and calls for help stay as they were then, and catch up once it is connected again.

## Tasks

Click **Tasks** at the top right. The red number is what was given to you and you have not seen. What tasks are and who can give them is in chapter 9, "Tasks".

On the map, purple flags are for you to do, grey ones are for others, and red ones are past their due time; click a flag to open it. Tasks that are done or cancelled have no flag until you open them from the list.

- **Give one**: click **Give a task**, choose **Point**, **Line** or **Area**, click it out on the map (**Undo last point** takes one back), then **Next**; a double click ends a line or an area too. Write what to do, tick who should do it, fill in a due time if there is one, and click **Send**. If you look at something else half way, **Go on with the task not sent yet** brings it back.
- **Send someone to a feature**: click it on the map, then **Give a task**.
- **See how it goes**: open a task to see for each person **Not seen yet**, **Seen**, **On it** or **Done**, with what they wrote and photographed when they were done. It updates by itself.
- **Change or cancel**: open it and click **Change task** or **Cancel task**; a cancelled one can be brought back with **Bring back**. For another place, cancel it and give a new one. If someone else changed it meanwhile, you see what it says now and choose **Use mine** or **Keep theirs, drop mine**.
- **One of yours**: click **On it**, and **Done** when it is, with a word or photos if you like; **Not done yet** takes it back.

## Chat

Click **Chat** at the top right: beside the map (over the whole page in a narrow window) are the lobby, the channels and the direct messages. The red number is what you have not read; the browser's tab shows it too. It is the same chat as on the phone (chapter 10), and what you read in one place counts as read in the other.

- **Send**: type and press Enter; Shift and Enter starts a new line. **@** names a teammate.
- **Files and photos**: click **File**, drag them in, or paste a screenshot, nine to a message at most. Click a photo to see it large.
- **A place**: click **Location**, then a place on the map; it goes with your next message.
- **A feature on the map**: click it on the map, then **Send to chat**.
- **Voice**: click **Voice** and talk, then click again to stop and send, two minutes at most. Click one you received to hear it. The browser has to be allowed to use the microphone; some browsers cannot record a format that phones play, and the page says so.
- **See it on the map**: click a place or a feature in a message and the map goes there.
- **Reply, react, edit, delete**: click **⋯** beside a message. You can edit for 5 minutes after sending; a deleted message is gone for everyone, for good.
- **Direct messages**: click **Message a teammate**. They are kept on the server: whoever runs it can read them.

When a message does not go out, what you wrote stays, with the reason under it; send it again once connected, and it will not come twice.

Whoever may manage channels finds **New channel** under the list, and **Change channel** in an open one: its name, who can read it, who can write in it. **Only the leader** makes a channel for notices. A deleted channel's messages cannot be brought back.

In a team whose data may not stay on phones (chapter 9), files in the chat have no **Save** on the web page.

Files and voice can be sent only from an address that starts with `https://`; that is the browsers' rule.

## Members

A green dot before a name means online. Teammates who share their position (chapter 9, "Sharing positions") are on the map with their names; without a new position for 5 minutes they turn grey, and the name says how old the position is: most likely they have no signal, or the phone is put away.

## Managing the team

Click **Manage** at the top. Anyone can look; what you can change depends on your permissions.

**Members** shows everyone's roles. Click a role's name to give it or take it away.

- **Make them leader**: only the leader can, and is an ordinary member after that.
- **Remove from the team**: that person's phone and web page lose the team at once. What they collected stays; what they have not uploaded yet can no longer come, so have them sync first.

**Roles**: a role is a set of permissions. Someone can have several, and what they allow adds up.

- Everyone has **Member**, and only the leader can change it.
- Click **New role**, give it a name such as "deputy" or "sampler", and tick what it may do; under each permission is what it is for.
- A higher **Level** stands above. Whoever manages members or roles can only manage those below themselves, and give no more than they have; what they cannot give cannot be ticked.

Phones that are online follow at once. When two people change the same role, the second to save is told, and does not overwrite the first.

**Record**: only the leader sees it. Who removed someone, changed a role, moved to another phone or signed in on a computer, and when; no one can delete it.

**Devices**: click **Devices** under someone to see the phones and computers signed in as them, and when each last connected. You can see your own, and those of people you manage.

- **Sign out**: that device loses the team at once, and what it has not sent can no longer come. For a lost phone, do this first.
- **Make a phone change code**: for yourself, or by the leader for anyone. A new phone that joins with it is the same person, and what they collected is still theirs (chapter 9). It works for 10 minutes, once; when it has been used or has run out, it says so here.
- When another device signs in as you, or a phone change code is made for you, a yellow strip says so at the top of an open page. If it was not you, click **Not me, sign it out**.

**Layer access**: every layer goes by the roles unless it is told otherwise. Click **Open** beside a layer, then **Change** beside **Everyone** or a role.

- **Look only**, **See and change only their own** and **Does not see this layer** fill everything in at one click; or choose item by item.
- What is set for **Everyone** holds for deputies too, only the leader is free of it. To let a role do otherwise, set it for that role. For a sample layer only samplers see: **Everyone** does not see it, **Sampler** does.
- Once narrowed, phones give up what they may no longer see the next time they connect: have everyone sync first.

**Team settings**:

- **Team name**: changes for everyone. The project's name on phones stays.
- **Invite code**: have the QR code scanned, or read the code out. Sent to the wrong person? **Make a new code**, and the old one stops working at once. Opened as `localhost` or `127.0.0.1`, the page shows no QR code, as phones cannot reach that address.
- **Team type**: as on the phone (chapter 9). Only the leader can change it, and is told first what becomes of members' phones.
- **When long offline**: for Collaborative and Custom teams.
- **Members may write to each other directly**.
- **Server key**: compare it with what the phone shows when someone joins.
- **Dissolve the team**: no one can send changes or messages any more; the data stays on the server. Click **Open it again** here to go on.

**AI tools** (experimental): an AI chat app or editor on a computer that speaks MCP can ask about the team's data, such as who collected the most this week, or which fault points dip more than 60 degrees.

- Give the link a name, choose how many days it works, and click **Make**. Put the **Address** and the **Header** into the AI tool, as a remote (Streamable HTTP) MCP server. The header is the key and is shown only once; if it is lost, **End** the link and make another.
- If it cannot connect and says the certificate is not trusted, the server uses a certificate it made itself (it does so by default), which most AI tools refuse. The key is not wrong, and making another link does not help. Ask whoever runs the server to put a proper certificate on it; the server's README says how.
- It sees what you may both see and export; where that is not everything, the AI tool is told so. Of photos it gets the names only, of chats and positions nothing.
- **What it asks for goes to the model service behind that tool**: do not connect it to classified data.
- It can only read, until the leader ticks **Let AI tools give tasks**. Then those who ticked **May give tasks** for their link, and may give tasks themselves, can have it do so in their name. Every one is in the record.
- The leader sees everyone's links and can end them. Someone removed from the team loses theirs.

## By keyboard alone

- `Tab` goes on, `Shift` + `Tab` back, Enter presses. The first stop of the page is **Skip to the map**.
- On the map, the arrow keys move it, `+` and `-` zoom, Enter clicks at the cross in the middle, and `Shift` + Enter double-clicks there (to finish a measurement or a task's shape).
- `Esc` closes the open card, the photo wall, the statistics or the panel on the right, and goes back to the button that opened it. It does nothing while you are writing, changing data or drawing, so nothing is lost. **Manage** is closed with its **Close**.
- Review has keys of its own, see above.

**Open-source licenses**, at the bottom left and on the sign-in page, lists the open-source software the web console is made with.

## When you are done

Click **Sign out**. The web page keeps none of the team's data on the computer, but until you sign out, anyone who opens the same address there is signed in as you.
