# 12. AI assistant

> Status: experimental, not yet checked item by item on a real phone.

The AI assistant lets you tell GeoCrew what to do in one sentence, for example "make a spring points layer with two fields, flow and water temperature". The assistant first lists the steps it would take, and only acts when you tap **Do it**.

The assistant needs an AI model service. You can use your own key, or the team's (set up by the leader). With no model service set, the assistant still understands a few simple words.

## Opening the assistant

On the map, tap **AI assistant** at the bottom right.

The form of a point or line has **AI assistant** at the top right too. Opened from there, "this" and "it" mean that one.

<!-- Screenshot assistant: the AI assistant, with something said and a confirm card -->

## Setting a model service (with your own key)

1. On the home screen, tap **Settings** at the top right, then **AI model service**. While none is set, the assistant has **Set it** over the box you type in too.
2. Fill in:
   - **Service address**: the address of the model service. Any service that works like OpenAI's will do.
   - **Model**: the model's name.
   - **Key**: the key you got from the service provider.
3. Save.

You can set several models: tap **AI model service** again, then **Add a model**. To change which one is used, tap the model's name over the box you type in.

Under **More settings**, each model also has:

- **Context length**: how much the model takes at a time (in tokens), as the service says. If you are not sure, leave it. GeoCrew uses it to decide how much of what was said before goes along; a model that takes very little gets only the common actions.
- **Longest answer**: how long one answer may be. For a model that thinks first, its thinking counts too; too small, and it stops half way.
- **Show the answer as it is written**: off, it shows once it is all there. Some services cannot send it bit by bit; GeoCrew then waits for the whole of it by itself.
- **How hard it thinks**: chosen over the box you type in. Higher takes longer and uses more of your allowance, and not every model knows it. There are three levels, low, medium and high (sent as `reasoning_effort`). If your service has other words for it, tap a level and change its **Extra parameters**, or add a level, for example `{"enable_thinking": false}`.

Notes:

- The address must start with `https://`. The settings page also takes `http://` addresses on this phone (`localhost`, `127.x`) or on the local network (`10.x`, `172.16`–`172.31`, `192.168.x`), but the release of GeoCrew installed from the download page does not allow unencrypted `http://` connections. Such an address can be saved, but asking gives **Cannot reach the model service. Check the network and the address.** For a model you run yourself on the local network, give it `https://`, or use the team's model service instead (see below).
- The key is only kept in GeoCrew's own settings on this phone, and is not in the phone's backup.
- Under **AI model service**, the settings page shows how many times you asked this month and how many tokens that used. It starts from zero each month.
- How to fill in the service address and model name is in your service provider's instructions. (To be checked: how to fill them in for common providers in China, once they are tried.)

## Using the assistant

1. Open the assistant, type a sentence in **What should I do?**, and tap **Ask** beside it. If you do not know what to say, tap an example and change it.
2. **The first time**, it tells you which service what you type goes to, together with the names of this project, its layers and their fields, and the number of the feature you have selected, and that if the service is abroad, the data leaves the country. Only if you agree, tap **Agree**.
3. The answer shows as it is written. If you do not want to wait, tap **Stop**; what was written stays. When there is something to do, the assistant answers with a confirm card that says **I will do this:** and lists the steps, for example **New layer**, **Add field**.
4. Read it carefully. If it is right, tap **Do it**. If not, tap **Cancel**, or just say something else: a card you did not say yes to is dropped.
5. When it is done it shows **Done:**, with ✓ or ✗ before each step, and the reason for any that failed. If a step fails, it stops and does not do the ones after it.
6. If the answer breaks off (no signal, a problem at the service), it says why, with **Try again** below to ask the same once more.

You can go on from there: "add a pH field too", "rename the point you just made to Old well". The assistant remembers what was said lately, and which feature it has just made.

**Each project has its own conversation**, kept only in GeoCrew on this phone: it is not in the project's file, so it does not go along when you export, hand over or sync the project. The latest 100 things you said are kept; older ones go by themselves. **Clear the conversation** at the top right deletes all of it; when a project is deleted, its conversation goes a day later. An online project's conversation is not kept, and is gone when you leave GeoCrew.

**The assistant only acts after you tap Do it, and what it does is the same as tapping the buttons yourself**: points it adds and values it changes are only written into the project when you tap **Save** on the map, and can be undone.

### What the assistant can do

| Kind | What it can do |
|---|---|
| Layers | Make a layer, rename a layer, delete a layer, show or hide a layer, change a layer's style |
| Fields | Add a field, rename a field, delete a field |
| Features | Add a feature, delete a feature, change values, move a feature, copy a feature, change a shape |
| Editing | Start editing a layer, save changes, drop all changes, undo, redo |
| Map | Add a bookmark, change the basemap, show everything, move the map to a longitude and latitude, point north (these three only move the map's view and do not change the project); measure distance, area and bearing between longitudes and latitudes, with the line or area drawn on the map just as when you tap points with the **Measure** tool yourself (not while you are placing a point or drawing a line or area, so what you drew halfway is not lost) |
| Tracks | Start recording, pause, continue, finish (finishing is the same as tapping **Finish** yourself: it asks which layer to save to, and saves only when you choose) |
| Projects | Make a project, open a project, export a project |
| Team | Sync now, send a message |
| Sums | Sums (120 times the sine of 35 degrees), units (2.5 mu in square metres), dates (45 days from now, and which weekday), coordinates (degrees, minutes and seconds someone sent you, or metres of a three-degree or UTM zone, into every other way of writing them; metres need their zone, and you are asked for it when it is missing). These are worked out on the phone at once: they change no data and you do not have to confirm them |
| The phone's readings | Where you are now (longitude, latitude, height above the ellipsoid, how exact), which way the phone points, the air pressure. They are shown to you only, not sent to the model; a phone without a pressure sensor says it cannot tell |

Things you can say:

- "Make a point layer called springs with three number fields: flow, water temperature and conductivity"
- "Hide the tracks layer"
- "Change the basemap to terrain"
- "Move the map to 116.39 east, 39.91 north"
- "Start recording a track"
- "How far is it from 116.39 E 39.91 N to 116.40 E 39.92 N"
- "Save"

The assistant keeps to the same rules as you, such as allowed ranges and pick lists, and does not write values they do not allow. A team's read-only layers work as when you change them yourself: the phone does not stop it, and the server does not take it when syncing (chapter 6, "Read-only layers").

**To change, delete or move an existing point or line, open it first.** The assistant knows which one you have selected (its number, the fid), not which others the layer has. Tap D012 on the map, open the assistant at the top right of its form, then say "change its rock type to limestone". If you say "change D012 to limestone" without opening it, the assistant will most likely ask back; if the confirm card shows some fid, that number is a guess and most likely not D012: tap **Cancel**. (To be checked: what common models actually answer.)

### Asking about the project's data

The assistant can look things up in the project for you: how many, which ones, the nearest to you, how many of each kind, the average. For example:

- "How many points did I collect today"
- "Where is the spring nearest to me"
- "How many have a dip over 60"
- "Outcrops by rock type, how many of each"
- "How long are the lines I drew this week, all together"
- "The three samples with the highest grade"

The answer is a card, with nothing to confirm, because it changes nothing:

- The small line at the top says **what was looked up**: which layers, on what condition, for which days. Read it first; if it is not what you asked, say it another way.
- Below it is how many there are and, when you asked for it, the average, the total, the greatest or the least.
- Tap any feature listed to see it on the map. **See them in the table** at the bottom opens the attribute table with those found at the top and picked, ready to export or save as a layer.

How they are counted:

- What you see on the map is counted. Changes not saved yet count too; those hidden by a layer's filter do not, and the card says how many that is.
- "Today" and "this week" go by when a point was added on this phone. For those imported, collected by teammates, or collected before this version, the day is not known: the card says how many there are.
- "65°" and "12.5 m" count as numbers. What is not a number ("not detected", "<0.05", "30-75") is left out of greater, less and the mean; the card says how many were.
- Dip directions, strikes and azimuths are averaged as directions: 350° and 10° come to 0°, not 180°. When they point every way, the card says that the mean means little. They have no sum, greatest or least.
- Asked for what something is not, features with nothing filled in count too; the card says how many.

**Looking up and counting happen on the phone, and what is found is not sent to the model service.** The model only turns your words into which layer and what condition; it does not see coordinates, values or the answer. So it cannot go on from the answer either: to do something next, say the condition again.

### How the assistant knows what it can do

GeoCrew can do a great many things, and sending the descriptions of all of them every time would use up too much of your allowance. So the first time, the assistant only sends the names of all of them, and the full descriptions of the dozen or so most used (add a point, change values, delete a point, make a layer, show or hide, change style, show everything, move to a place, measure distance, record a track, export, sync, undo). If what you ask needs something else, such as an analysis tool, the model first asks for its description, and the assistant asks the model again, so that sentence is a little slower and uses a little more allowance. For one sentence it asks the model at most three times; if it still cannot settle, it says **I did not understand that well enough to do it. Say it another way.**

### With no model service set

With no model service set, or with no internet, the assistant only understands these words (in Chinese or English):

| Say | It does |
|---|---|
| 撤销, 撤回, 撤销一步, 撤销上一步, undo | Undo |
| 重做, 恢复, 重做一步, redo | Redo |
| 保存, 存一下, 保存修改, 保存全部, save, save all | Save all changes |
| 同步, 立即同步, 马上同步, sync, sync now | Sync now |

These do not go through the model and send nothing out, but still show a confirm card first. It is the same when a model service is set and there is internet: if what you say is exactly one of these, the phone recognises it itself and does not ask the model.

Say only one of these, and nothing else. Spaces before or after, a full stop at the end, and capitals do not count; but with one more word (for example "please save") it no longer counts, and with no model service set, **AI model service** opens for you to set one.

## Speaking and reading out

**Speaking to the assistant**: hold the microphone to the right of the field and speak; let go, and your words are put in the field. Look at them, then tap **Ask**. A touch in passing does not count. With a screen reader you need not hold: double-tap to begin, and again when you are done.

**Reading answers out**: **Settings** → **Speaking and reading out** → **Read answers out**: nothing; the result only (how many, what was done, what waits for your yes); or all of it. It uses the phone's own voice; when nothing is heard, add an English voice in the phone's settings.

**Who writes down what you say** is on the same page:

- **The phone**: where it recognises speech offline, your voice stays on the phone; otherwise it needs the internet, and your voice goes to the phone's maker or the company behind it. Some phones have none.
- **Your own model service**: give its address, model and key. What you say is recorded, a minute at most, sent there, and deleted once it is words. When you note points by voice, the names of the layer's fields and the options of its lists go along, so that it hears them right; nothing you have noted does. The service has to turn speech into text (as OpenAI's `/audio/transcriptions` does); one that only chats will not do.

The first time, you are told where your voice goes, and the microphone comes on only when you agree. If what you agreed to was that your voice stays on the phone, you are asked again before it is ever sent out. It listens only while you hold (with a screen reader, between the two double taps).

### Note points by voice

In gloves, without looking at the screen, one point after another: **Menu** → **Edit** → **Note points by voice** (put it on the toolbar if you use it often).

1. When there are several point layers, pick the one to note them in.
2. Stand at the point, hold the big area at the bottom of the screen and describe it: "limestone, dip direction 120, dip 35, many joints". **Holding a volume key does the same**, without looking.
3. Let go. A point is noted, and what was understood is read to you: "Noted D013, limestone, Dip direction 120, Dip 35, many joints, within 4 metres". Its position is where you were when you pressed.

- A number after a field's name goes into that field: "dip 35", "elevation 1235.5". A unit in the field's name need not be said: for "Thickness (m)", say "thickness".
- "Attitude 120 35" gives the dip direction and the dip.
- A word the layer already has (or offers), said by itself, is known without the field's name: "limestone, dip 35". With more around it nothing is guessed: "limestone with chert" goes into the description whole. To put it in the lithology, say "lithology limestone with chert".
- Everything else goes into the description, so nothing is lost.
- What was not clear is said, for example "Dip was not clear, it is in the description". Put it right in the form later. "35 to 40", or centimetres for a field in metres, is not guessed at either, and is said the same way.
- Say "undo" to take the last one away, "repeat" to hear it again, "stop" to leave.
- "Wrong, dip 45" changes nothing and notes nothing: say "undo", then say the whole point again.
- With no position, nothing is noted, and you are told. This does not use the assistant or any model.
- These points are like any others: back on the map, tap **Save** to write them into the project.

## Small things without asking

At first the assistant shows you everything before doing it. If tapping **Do it** each time is a nuisance, loosen it under **Settings** → **Ask me before doing anything**.

| Choose | Not asked about |
|---|---|
| **Always ask first** (how it comes) | Nothing |
| **Not for how the map looks** | Showing and hiding layers, moving the map |
| **Not for small changes either** | Also the values of the point (line or area) chosen on the map |

- **Put it plainly**: "hide springs", "turn on faults", "set dip to 35", "dip direction 120, dip 35", "set lithology to limestone". GeoCrew reads the words by itself too, and goes ahead only when it makes exactly the same of them as the assistant. When anything differs, or there is a "don't", an "if", an "always" or an "about" in it, you are asked as before.
- A word given to a field has to be one the layer already has there, one of its options, or a number like D012. A new word is shown to you first, unless you say it in quotes.
- It then says **Done, without asking you first**, which point, and what changed, such as "Attitudes D012" and "Dip: 15 → 35". **Undo** puts it back. If you have changed it again yourself since, it is not undone, and you are told.
- **Deleting, saving, syncing, exporting, sending and making anything new are always asked about.**
- If you have a rule such as "ask me before changing data", that counts: everything is asked about.

## Rules

To have something be so from now on, say so to the assistant: "from now on…". It writes what it would keep on the confirm card: which words, for all projects or this one only, until which day; it is kept only when you tap **Do it**. For example:

- "Always use the dark theme"
- "In this project, keep north up today"
- "From now on, answer in one sentence"
- "From now on, give every new layer a remarks field"

There are two kinds:

- **What GeoCrew has a setting for is kept as the setting**: the theme, colours from the wallpaper, lock rotation, snapping and its distance, how often and how far apart track points are, photos and recordings on Wi-Fi only. It holds without asking the model. When it ends, is off, or you open another project, the setting goes back to what it was. If you change that setting yourself, yours counts, and the rule is turned off, as the **Rules** page says.
- **Anything else is kept as words for the assistant**, told to it each time you ask. Whether it keeps to them is still up to the model, and what it would do is still shown to you first.

Tap **Rules** at the top right of the assistant, or **Settings** → **Rules**, to see them all: the switch turns one off for now, the bin deletes it, and tapping one lets you change its words, where it holds and until when. The plus at the top right adds words for the assistant yourself. There can be 50, kept on this phone.

## Using the team's model service

Once the leader has set up a model service on the server, the assistant in a team project asks through the team's server, and members do not need their own key. The assistant shows **Using the team model service (service name)**.

- The first time, it tells you which service what you type goes to, through the team's server.
- Each person has an allowance each month. When it is used up, you see **Your AI allowance for this month is used up. Ask the leader.**
  - The allowance is checked before asking: as long as it is not used up the question goes through, so the last one may go a little over.
  - It counts by month, starting from zero on the 1st. The server changes month by world time (UTC), which is 8 in the morning on the 1st in Beijing time.
  - It counts the tokens the model service itself reports. Some services report none; then only the number of times is kept, and tokens stay at 0.
- The team server has a rule: the model service's address must use `https://`, and a model run on the local network can only be used if whoever runs the server starts it with `-ai-allow-private` (protocol 13.4).
- On the team page, tap **Team AI model service** to see how much was used this month and the allowance, written as "model name · this month n times, m tokens, allowance x tokens". If the leader has not turned it on yet, it says **The team has no model service on.**

### Leader: turning on the team's model service

1. On the team page, tap **Team AI model service**.
2. Turn **On** on, and fill in the service address, model and key.
3. **Tokens per person per month**: fill in the allowance; leave it empty for no limit.
4. Save.

The key is only kept on the server, and once saved nobody can see it, the leader included. When you change the settings later, leave the key empty to keep it (**Leave empty to keep the key**).

The phone cannot set a separate allowance for one member yet: the server can do it per person, but the phone has no place for it, so everyone counts against **Tokens per person per month**.

### Leader: keeping what members type to the AI

By default the server only keeps how many times each person asked and how many tokens they used, not what they typed. The leader can turn this on when needed:

1. In **Team AI model service**, turn on **Keep what members type to the AI**.
2. Fill in **Days to keep (1 to 30)**; the default is 7 days.
3. Save.

Once it is on:

- The next time members open the assistant, they first see once: **The team leader has started keeping what members type to the AI.** After that the assistant always shows **The team leader can see what you type here. It is kept for n days.**, and the first use needs agreeing again.
- The leader taps **See what members typed** to open **What members typed to the AI**:
  1. The newest are at the top, 50 at a time. Scroll to the bottom and tap **Earlier** for 50 more.
  2. Each one shows the name and time at the top (month-day hour:minute, in the phone's time zone), then the last sentence that person typed, then the AI's answer and **Asked the AI to: …** (the steps the AI offered to take; the member may not have tapped to confirm them).
  3. When there is nothing yet, it says **Nothing yet**.
  4. These are read from the server over the internet, so they cannot be opened without it.
- Anything older than the number of days is deleted by itself. When you turn keeping off, everything kept so far is deleted.

## Messages you may see

| Message | What it means and what to do |
|---|---|
| **The answer broke off. Tap Try again to ask once more.** | The network went, or the service stopped. What was written stays |
| **The model service has a problem. Try again in a while.** | A problem at the service; wait a while |
| **The model service takes no more questions now…** | Too many at once, or your allowance with the provider is used up |
| **The answer reached the longest allowed…** | Raise **Longest answer** under **More settings**, or ask for a shorter one |
| **This model takes too little at a time…** | **Context length** is set too low, or the model is too small: use another |
| **Cannot reach the model service. Check the network and the address.** | No internet, or the service address is wrong |
| **The model service refused. Check the key and the model.** | The key is wrong or out of date, or the model name is wrong |
| **I did not understand that well enough to do it. Say it another way.** | Say it more exactly, for example with the layer's name |
| **The team model service is off.** | Ask the leader to turn it on, or set your own model service. It is the same message when the team is archived: while archived, the team's service cannot be used until the leader opens the team again |
| **The model service refused. Check the key and the model.** while using the team's service | The key and model name are set by the leader on the server, and you cannot change them. Most likely something is wrong with the service the team set (key out of date, service unreachable, wrong answers); tell the leader. |

## Why confirm first

- The model sometimes gets it wrong, for example taking "delete D012's photo" as deleting the whole point. The confirm card writes each step as GeoCrew's own action name, so you can see at a glance what it would touch.
- The assistant goes through the same actions as your buttons, so undo, save, allowed ranges and the other rules hold for it just the same, and it cannot get round them.
- The few words that do not go through the model (undo, save and so on) also show a confirm card. That way, however you ask, there is the same pause before anything is done.

## Watch out

- **Think about where the data goes before you use it.** What you type, and the names of the project, its layers and their fields, go to the model service provider; coordinates, values and photos in the project do not, unless you type them yourself. For confidential work, do not use a service abroad.
- The model may misunderstand. Look at each step on the confirm card before you tap **Do it**.
- Under each step on the confirm card, the values it uses are written small, values only, separated by "·", the first 40 characters of each with **See all of it** for the rest; what is sent, deleted or changed in bulk is written out in full. For example "Field points · 12 · {"rock type":"limestone"}". In a step that changes a feature, the number on its own is the fid, the feature's number in the file, which you can see in the first column of the attribute table (chapter 7). Check that it is the one you meant.
- Steps that cannot be undone, such as deleting a layer or a field, are written on the confirm card too. Read them carefully before you tap.
