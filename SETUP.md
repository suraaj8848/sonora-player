# Set up Sonora

Phone and PC work on their own. If you want both, install both and then [pair them](#4-pair-phone-and-pc).

## 1. Download
Open the **[latest release](https://github.com/suraaj8848/sonora-player/releases/latest)** and take the file for your device:

| File | For |
|---|---|
| `Sonora-0.8.0.apk` | Android 8 or newer. Almost every phone |
| `Sonora-0.8.0-old-32bit-phones.apk` | Only if Android says the first one does not fit |
| `Sonora-0.8.0-windows.exe` | Windows 10 or 11, 64-bit |
| `sonora_0.8.0_amd64.deb` | Debian 12, Ubuntu 22.04, Mint, Kali and newer, 64-bit |

## 2. Install on the phone
1. Open the `.apk` on the phone (Downloads, or the Files app).
2. Android asks whether this app may install apps. Allow it and go back.
3. Tap **Install**.
4. If Play Protect warns you, tap **More details**, then **Install anyway**. It warns because Sonora is not from the Play Store.

On first start, allow access to your music so Sonora can show the songs on the phone.

## 3. Install on the PC
**Windows**
1. Open the `.exe`.
2. "Windows protected your PC" appears, because the file has no paid certificate. Press **More info**, then **Run anyway**.
3. Press **Yes**, then **Install**.

**Linux**
```
sudo apt install ./sonora_0.8.0_amd64.deb
```
Run this in the folder with the file. Then open **Sonora** from the app menu.

Sonora reads your Music folder. Add more under **Settings → Music folders**.

## 4. Pair phone and PC
You do this once. Both must be on the same Wi-Fi.

1. PC: **Settings → Pair a phone**. A QR code appears. It works for 3 minutes.
2. Phone: **Settings → Sync with your PC → Scan the PC's code**.
3. Allow the camera and, if Android asks, **Nearby devices**. Without the second one, the phone cannot reach the PC.

From now on they sync by themselves while both apps are open. Music files stay on their own device.

## 5. Bring your playlists
| From | Do this |
|---|---|
| YouTube Music, one playlist | Paste its link into the search box |
| YouTube Music, all of them | On takeout.google.com choose only "YouTube and YouTube Music". Open the ZIP with **Library → Import from file** |
| Spotify, up to 100 songs | Paste the playlist's link into the search box |
| Spotify, longer lists | Export a CSV file with a tool of your choice, then **Library → Import from file** |
| A YouTube mix | Paste its link and choose how many songs you want, up to 500 |

**A Spotify playlist from before version 0.7.3 has wrong songs?** Open it, press **⋮ → Repair from Spotify** and paste its link. You see every change before anything is replaced. For a single song: **⋮ → Wrong song? Pick another**.

## 6. Make it yours
| I want to | Go to |
|---|---|
| Change the theme or colour | Settings → Theme, Colour, Appearance |
| Make everything larger or smaller | Settings → Size of the app (PC also **Ctrl** with **+** or **−**) |
| Make the X close Sonora on the PC | Settings → switch off "Keep playing when I close the window" |
| Hide downloads from other phone apps | Settings → Keep downloads inside the app only |
| See an estimate of dislikes | Settings → Show the number of dislikes |

### Backup
**Settings → Backup → Save a backup** makes one file with your playlists, likes, saved pages, history and settings. **Restore from a file** adds what is missing, on this or another device, and deletes nothing. Your API key and your music files are not in it.

A YouTube API key is **not needed**. A free one adds view counts and channel pictures sooner, and a backup search. [What it adds and how to create one](README.md#optional-a-free-youtube-api-key).

## 7. Update
Sonora looks for a new version once a day and shows **"Version … is ready"**. Press **Update**: it downloads the file, checks that it really comes from Sonora, installs it and opens again. Or press **Settings → Updates → Look for updates**.

- The phone asks once whether Sonora may install updates. Linux asks for your password, Windows for your permission.
- A paired phone can also get the new version from the PC.
- **Version 0.7.3 or older** cannot do this yet: install the newer file over the old one, one last time. Everything stays.

**Don't uninstall first**, or your playlists on that device are gone.

## Problems
| Problem | Do this |
|---|---|
| Phone and PC don't find each other | Open Sonora on both and use the same Wi-Fi. Guest Wi-Fi often keeps devices apart. Allow Sonora in your firewall |
| "YouTube is limiting requests" | Wait about ten minutes. Your own and downloaded music keeps playing |
| Online songs stop working for days | Look for a [newer version](https://github.com/suraaj8848/sonora-player/releases/latest) |
| No tray icon on Linux | Some desktops, such as plain GNOME, have no place for it. There the X closes Sonora |
