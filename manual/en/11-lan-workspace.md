# 11. LAN workspace

> Status: experimental, not yet checked item by item on a real phone.

Where there is no internet and no server, the leader's phone can be the team's server for a while. Teammates connect to the same Wi-Fi, or to the leader's phone hotspot, and can then join and sync, just as with a team on a server (chapter 9).

**This has not been tried on a real phone yet**; only part of it has been run on an emulator. Try it once at your base before you rely on it in the field.

## What you need

- The leader's phone is a 64-bit Android phone (arm64). Almost all phones today are.
- The leader turns on Wi-Fi or the phone hotspot. Teammates all connect to the same network.
- The leader's phone stays on charge: the server and the hotspot use a lot of battery.

## Leader: starting it

1. Open the project you want to share. It must not already be in another team.
2. On the map, tap **Menu** → **Project** → **LAN workspace**.
3. Tap **Start**. It shows **Starting…** and then runs. The notification bar keeps an entry: **Team server is running**, **Teammates nearby sync with this phone**.
4. Fill in your name in **Your name in the team**.
5. Tap **Put this project here**. The project goes in, with you as the leader.

<!-- Screenshot: the LAN workspace dialog, running, with the QR code, address, invite code and key -->

Once it is running, the dialog shows:

- a QR code;
- the LAN address, for example `https://192.168.43.1:8443`;
- **Invite code: xxxx**;
- **Key to check**.

With Wi-Fi and the hotspot off, it says **Turn on Wi-Fi or the hotspot first**. You can turn on the hotspot after starting: the dialog looks again every few seconds, and the address shows by itself.

Notes:

- **Your name in the team** can be up to 32 characters. Until it is filled in, **Put this project here** cannot be tapped.
- When the phone is on several networks at once, several addresses are listed, and the QR code uses the first. Use the address of the network your teammates are on.
- The address, invite code and key can be selected with a long press and copied for your teammates.
- The port is always 8443.
- The project goes in as a **Shared** team (chapter 9, "Kinds of team"). For another kind, change it on the team page after putting it in, as with a team on a server.
- The leader's own phone connects to itself (`127.0.0.1`), not over Wi-Fi, so when the leader changes network the leader stays connected; it is the teammates who lose it.

## Teammates: joining

First connect to the leader's phone hotspot, or to the same Wi-Fi as the leader. Then either:

### Scan the code (best)

1. Scan the QR code on the leader's screen with your phone's own camera.
2. GeoCrew opens **Join a team** with the address and invite code filled in, and the server already checked.
3. Fill in **Your name in the team** and tap **Join**.

### Type it in

1. On the home screen, tap **Join a team** at the top right.
2. Fill in the address and invite code from the leader's screen and **Your name in the team**, then tap **Join**.
3. **Check the server ID code**: compare it, character by character, with **Key to check** on the leader's screen, and only if they are the same tap **Same as the leader's**.

After joining, syncing, conflicts and chat are all as in chapters 9 and 10.

## Keeping the server running

The server runs inside GeoCrew. If the system stops GeoCrew, the server stops too, and **it does not start again by itself**.

1. The leader first allows GeoCrew **Background running** (no battery optimisation): on the home screen tap **Settings** at the top right, tap **Permissions**, and tap **Allow** next to **Background running** (chapter 1, "The permissions page"). Starting a LAN workspace does not ask for this; it is only asked the first time you record a track. So a leader who has never recorded a track needs to turn it on. Some brands have their own background settings as well; see the last section of each brand's page in the install guide on the website. (To be checked: whether, with only this allowed, the server keeps running with the screen off on each brand.)
2. After starting it, look at the notification bar: while **Team server is running** is there, the server is running.
3. If that entry is gone, or teammates all say they cannot sync: open GeoCrew and tap **Start** in **Menu** → **Project** → **LAN workspace**. The data and the key are still there, and teammates do not need to join again.

Whether swiping GeoCrew away in recent apps stops the server differs from brand to brand. (To be checked: try it on real phones.) The leader should not clear background apps. You can lock GeoCrew in recent apps so it is not cleared by mistake; how to lock it on each brand is in the last section of each brand's page in the install guide on the website.

## Stopping it

The leader taps **Stop** in the **LAN workspace** dialog. Once the server stops, teammates cannot sync. Their changes stay on their own phones and sync after it is started again.

## Afterwards: taking the data home

For now a LAN workspace cannot be moved to a server as a whole. Instead, **dissolve** the LAN team on the leader's phone first. The leader's project then becomes an ordinary project again, with all its data and photos, and back where there is internet the leader can share it with a team on a server. (Coming later: moving it across as a whole, with each person's points still counted as theirs.)

Before you pack up, **while the leader's server is still running**, do these in order:

1. Each teammate opens the project, taps **Sync now** on the team page, and waits until it says **Up to date**, with no **Changes the server refused**. With many photos, the full-size pictures take a while to send. After the team is dissolved, teammates can never send them again, so do not skip this.
2. The leader opens the project and syncs once too, and checks that the teammates' points and photos are all there.
3. To keep an extra copy, the leader exports the whole project (chapter 8, "Exporting the whole project", as GeoPackage), and copies the `附件/` folder from the project folder to a computer. Photos and files are not in the GeoPackage.
4. The leader taps **Dissolve the team** on the team page and confirms (chapter 9, "Dissolving a team"). The leader's project becomes an ordinary project again.
5. Each teammate syncs once more. They are told the team was dissolved, and the project stays on their phone as the kind of team says (chapter 9, "Removed from a team, or the team dissolved").
6. The leader taps **Stop** in the **LAN workspace** dialog.

Back where there is internet, the leader opens the project, taps **Share with a team** on the team page, and fills in the real server's address (chapter 9, "Sharing with a team"). Teammates then join with the new invite code. Points shared this way all count as the leader's on the server.

If the leader stops the server without dissolving the team, the project is still in the LAN team and cannot be shared with another team (**This project is already shared with a team**). Then **Start** the server again and follow the steps above. **Do not** use **Leave on this phone only** in place of dissolving; see chapter 9, "Leaving when the server cannot be reached".

## Notes

- **The server runs on the leader's phone**, and the data is on the leader's phone. If the leader's phone is switched off, runs out of battery or stops the server, nobody can sync.
- The server only answers phones on the local network, not the internet.
- The server's data is kept in GeoCrew's own files and is not in the phone's backup. If GeoCrew is uninstalled, or its data is cleared in the system settings, the LAN workspace is gone, and teammates can never sync again.
- Stopping the server does not delete any data. The next time it starts it is the same workspace, with the same key.
- While the server runs, GeoCrew keeps the phone awake with the screen off, for 12 hours at most. If it runs longer than 12 hours in one go, stop it and start it again. (To be checked: whether, after 12 hours, it stops with the screen off on a real phone.)
- When the leader changes Wi-Fi or turns the hotspot off and on, the address may change. The leader's own phone stays connected, but teammates' phones can no longer sync: each of them taps **Server** on the team page and enters the address the leader's phone shows now (chapter 9, "When the server's address changes"). With many people that is a nuisance: **once the LAN workspace is running, the leader should keep to the same network and keep the hotspot on.** (To be checked: whether the address changes on each brand when the hotspot is turned on again.)
- When the Wi-Fi or hotspot has no internet, some phones send traffic over mobile data instead and cannot reach the leader. If teammates cannot connect, they can first try turning mobile data off. (To be checked: whether this happens on real phones. GeoCrew will later tie the connection to this Wi-Fi; see the to-do list.)
- The web view (chapter 9, "Other things in a team project", "Looking at team data on a computer") does not work in a LAN workspace yet.
- A LAN workspace's server allows the team's AI service to be on the local network (chapter 12, "Using the team's AI service"), for example a model the leader runs on a computer at the base, and its address can start with `http://`: it is the server that connects to it, not the phones.
- The server comes inside the app, which makes GeoCrew's install file about 20 MB bigger.

## Why check the key

The server on the leader's phone signs its own certificate, without any outside body. Another phone on the same Wi-Fi could pretend to be that address. When a teammate checks **Key to check** once, GeoCrew from then on only trusts that phone, and no other device can pretend to be it. When you join by scanning the code, the key is in the QR code and GeoCrew checks it for you.

## Messages you may see

| Message | What it means and what to do |
|---|---|
| **This project is already in another team. Open a project of your own to start a LAN workspace.** | Use a project that is not shared yet |
| **This project is in the LAN workspace.** | The project is already in, but this time the invite code could not be got, so the dialog has no QR code. Close the dialog and open it again. If it is still the same, tap **Invite code** on the team page and have teammates type it in to join. There are two reasons this happens: asking your own phone's server for the invite code did not work, for example because the server had only just started and was not ready, which closing and opening again fixes; or you have handed the leader role to a teammate, and your role cannot manage members, so you cannot get the invite code; ask the current leader to show the code |
| **The server stopped. Start it again.** | Tap **Start** again |
| **This install of GeoCrew has no LAN server.** | GeoCrew on this phone has no LAN server, for example because the phone is not 64-bit (arm64). Use someone else's phone as the server |

(Coming later: GeoCrew turning on the hotspot itself, with its name and password in the QR code; finding nearby teams by itself.)
