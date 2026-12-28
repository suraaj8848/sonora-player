<img src="assets/icon.png" width="96" alt="Sonora icon">

# Sonora

A music player for **Android, Windows and Linux**. It plays your own files and music from YouTube, and keeps your phone and PC in sync over your own Wi-Fi.
No account, no adverts, no server.

**[Download](https://github.com/suraaj8848/sonora-player/releases/latest)** · **[Install and set up](SETUP.md)** · **[Build it yourself](docs/BUILD.md)** · **[Changes](CHANGELOG.md)**

<img src="assets/pc.jpg" width="97%" alt="Sonora on a PC with the player open">
<p>
<img src="assets/phone-library.jpg" width="24%" alt="Songs on the phone">
<img src="assets/phone-player.jpg" width="24%" alt="Player on the phone">
<img src="assets/phone-themes.jpg" width="24%" alt="Themes">
<img src="assets/phone-cover.jpg" width="24%" alt="Player in the colours of the cover">
</p>
<img src="assets/pc-equalizer.jpg" width="97%" alt="Equalizer">

## Main features
- **One app on three systems**: the same pages, themes and features on Android, Windows and Linux
- **Your own music and online music** in one library
- **Search** for songs, albums, artists, playlists, videos and podcasts, or paste a link
- **Downloads**: single songs, playlists or the whole library
- **Direct Wi-Fi sync** between phone and PC: encrypted, paired once with a QR code
- **Bring your playlists** from YouTube Music and Spotify
- **Equalizer** with bands, bass and presets
- **6 themes**, any colour, in light, dark or black

## Playing
- Lyrics, and video when you want it
- Likes, comments, and mixes of similar songs
- Crossfade, sleep timer, queue
- Trim the start and end of a song
- Skip the parts of music videos that are not music (SponsorBlock, off at first)
- Podcasts go on where you stopped
- Remember the sound for one song or one pair of headphones
- Downloaded songs keep playing when the internet drops

## Library
- Playlists, liked songs, saved albums and artists
- Drag to reorder, select several songs, pin playlists, choose cover pictures
- Find a song in your library by a line of its lyrics
- Daily mixes, forgotten favourites, new releases of saved artists
- Pause, resume and retry downloads; each song is stored only once
- Deleted playlists can be brought back for 30 days
- Import from links, CSV files and Google Takeout
- Wrong song? Pick another one with one tap, or repair a whole Spotify import
- Find duplicates in a playlist, other versions of a song included
- Import YouTube mixes with as many songs as you want, up to 500
- Saved YouTube playlists follow their owner, and stay readable when the owner deletes them
- Listening recap: top songs, artists and hours for every month and year
- Backup and restore in one file

## Phone and PC together
- Playlists, their order, likes and history sync by themselves while both apps are open
- Use the phone as a remote for the PC, or move the music from one to the other
- One phone works with several PCs
- Update with one button. Only versions signed by Sonora are installed

## Look and handling
- Classic, Cinema, Dusk, Studio, Gallery and Quiet
- Background colours from the cover of the song
- Pinch to magnify any place, and a setting for the size of the whole app
- PC: panels you can drag, tray icon, media keys, title bar in the colour of the page
- Phone: home screen widget, controls in the notification

## Optional: a free YouTube API key
**Sonora works without a key.** You can leave the box empty: playing, downloading, searching and syncing all work. A key adds this:

| | Box empty | With your own key |
|---|---|---|
| Views and channel pictures in song results | Looked up one by one for the first few results, only on Wi-Fi | Fetched together, also on mobile data |
| Views, likes and comments of a song | Read from YouTube's page, which can be slow or refused | Asked from Google directly, with the page as a backup |
| Search when YouTube refuses the normal one | One backup | Google's official search as an extra backup |

A key does **not** improve the sound, speed up downloads, remove YouTube's limits on playing, or open age-restricted songs.

### Create the key (about 5 minutes, no payment card)
1. Open [console.cloud.google.com](https://console.cloud.google.com/) and sign in with a Google account.
2. Create a project. Any name will do, for example `Sonora`.
3. Open the [YouTube Data API v3 page](https://console.cloud.google.com/apis/library/youtube.googleapis.com), check that your project is selected at the top, and press **Enable**.
4. Open [Credentials](https://console.cloud.google.com/apis/credentials) and choose **Create credentials → API key**.
5. Under **API restrictions**, choose only **YouTube Data API v3**. Leave the application restrictions at **None** and the service account box unticked. Press **Create** and copy the key.
6. In Sonora, open **Settings → YouTube API key**, paste it and press **Check and save**. "Key saved. It works." means you are done.

Do step 6 on each device, because the key is not synced. If Google rejects a new key, wait a few minutes and try again.

### Good to know
- **Free, with a daily limit:** by default 100 official searches and 10,000 units for everything else. Sonora uses 1 or 2 units for most requests. When the limit is reached, Sonora goes on as if there were no key.
- **Keep it private:** don't share the key or put it in a screenshot. Everybody should make their own. It is stored encrypted on the phone, and readable only by your user on the PC.
- **Google can see** that these requests come from your project. If you don't want that, leave the box empty.
- **To stop using it:** press **Remove key** in Sonora, and delete the key on the Credentials page.

## Privacy
- No account, no tracking, no server of its own
- Only devices you paired can connect, and only inside your network
- Your listening history and recap stay on your own devices
- Once a day, Sonora asks GitHub whether there is a new version
- Online music comes from YouTube, so YouTube sees which songs you open
- Lyrics come from LRCLIB. SponsorBlock and the number of dislikes are contacted only while their switch is on
- A [YouTube API key](#optional-a-free-youtube-api-key) is optional. It is stored on your device and sent only to Google

## What it cannot do
- Cast to a TV or speaker: the cast button controls Sonora on your PC
- Sync over the internet: both devices must be on the same Wi-Fi
- Read more than the first 100 songs from a Spotify link. Import longer lists as a CSV file
- Work online forever unchanged: when YouTube changes something, a new version may be needed. Your own and downloaded music keeps playing

## Please note
Sonora is a hobby project and has nothing to do with YouTube, Google or Spotify. Playing and downloading this way may be against YouTube's terms. Only download what you are allowed to.

## Licence
[GPL-3.0](LICENSE). Other people's work inside Sonora is listed in [THIRD-PARTY.md](THIRD-PARTY.md).
