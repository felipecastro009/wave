# Changelog

All notable changes to **Wave** are documented here.
This project adheres to [Semantic Versioning](https://semver.org/lang/pt-BR/).

## [Unreleased]

## [v1.0.0-beta.26] - 2026-12-31

### Library
- **Recent listening history in the All hub.** A new **History** shelf appears above **Artists** in the same circular layout (up to 16 recent tracks, excluding podcasts) so songs played from playlists without an album stay easy to revisit. Hidden when empty.
- **Hybrid artists (most played + saved).** The Library now merges artists you actually listen to (`UserTasteProfile`, 7d/180d dual decay) with your saved and subscribed artists from YouTube Music, without requiring a database migration. Artists without artwork show a circular initials avatar.
- **Subscribed artists are no longer dropped.** `accountArtists` now combines `FEmusic_library_corpus_artists` and `FEmusic_library_subscriptions` (deduplicated by ID), instead of ignoring subscriptions whenever the corpus returned even a single artist.
- **Hybrid albums (recent listens + saved).** Recent albums from your local listening history (excluding podcasts) now appear ahead of saved albums in the **All** hub and the **Albums** tab.
- **Scope chips on Artists and Albums.** Both tabs now offer **All · Most played · Saved** chips with play counts for listened artists.

## [v1.0.0-beta.25] - 2026-12-31

### Library
- **New Hub "All" layout with shelves.** Instead of dumping hundreds of playlists and albums in one vertical list before showing artists, the "All" tab now displays **Artists** (circular carousel), **Albums** (cover carousel with artist name only) and up to 4 **Playlists**, each with a **See all** button that jumps straight to the corresponding filter chip.
- **Unified shortcut bars and consistent filter headers.** Liked songs, Downloads and Local files use three matching full-width bars on "All" so titles and subtitles stay readable. Switching to **Playlists**, **Albums**, **Artists** or **Podcasts** keeps the same header typography and spacing and scrolls cleanly back to the top without transition glitches.
- **Compact 2-column Folders.** When folders exist, they appear in a 2-column grid (with a dashed "+ New folder" slot when the count is odd). When no folders exist, the section stays hidden and folder creation remains available from **+ New → New folder**.
- **Consistent track row height.** Search, album, playlist, artist and queue track rows now share a single 64 dp minimum height, 10 dp label gap and the named `RadiusTokens.row` (16 dp) radius.

### Under the hood
- **Listening event engine (Phase 1).** Database schema 7 adds provenance fields (`endReason`, `playOrigin`, `surface`, `sessionId`, `accountScope`, `recordingKey`, `queuePosition`, `sourceRank`, `strategyId`) and short-lived queue impressions to evaluate listening quality and recommendations locally.

## [v1.0.0-beta.24] - 2026-12-27

### Account
- **A better source no longer hides a play from your history.** The rule was "only audio from the YouTube Music player counts", which also dropped every play served by a paid source: the track was the account's, the audio was not. What decides now is the track — when it comes from YouTube Music, the play counts whichever source delivered the audio. The one thing that stays out is a file you imported into the device, which is a different recording; those plays are still counted, and still marked as local audio in the app.

## [v1.0.0-beta.23] - 2026-12-27

### Account
- **A track you downloaded still counts in your YouTube Music history.** Plays reached the history again after 1.0.0-beta.21 — except for the tracks that were downloaded, including the ones kept offline from your liked songs. The app asked whether the audio had come from the YouTube Music player, and a download plays from the file, so every listened download was dropped while the very same track reached the history whenever it streamed. A download is the app's own copy of that track, and a play from it is now treated as a YouTube Music play. Audio that came from somewhere else — a file you imported, a paid third-party source — still never reaches the account's history, and it is still counted and marked as local audio in the app.

### Radio
- **The radio knows your taste from the first track after opening the app.** The profile was empty until the insights screen had been opened once, because nothing else collected it; a cold-started radio ranked against an empty profile. It is now read from the database at startup, off the main thread, and a radio started first waits for it instead of ranking against the placeholder.
- **Artists with accents stop scoring zero.** The engine looked up the folded name (no accents, no case) while the history stored the raw one, so "Zé Ramalho" never matched its own plays and lost its familiarity weight. Both sides now fold the same way, and history already on the device is fixed on read, without a migration.
- **Duos and featured artists stop scoring zero.** The profile filed the whole credit while the ranker looked it up by the first name only, cutting at `&`, `,` and `feat.` — so the billing most of the library uses lost its familiarity weight. History, exclusion and ranking now agree on the whole credit, and a duo the catalog lists as one string or as two artists lands on the same key.
- **A radio you started can no longer replace the track you chose later.** Asking for a radio and then choosing something to play drops the request instead of installing itself over your choice — and the request now survives the track ending, which used to cancel it.
- **Blocking a duo blocks the duo, and only the duo.** The exclusion was stored by the full name and compared against the first name, so a blocked duo kept playing while the screen showed it as blocked. The singer's solo work stays available.
- **Blocking an artist holds in autoplay too.** The exclusion compared the folded name against a raw list, so it worked in the radio and silently failed in autoplay.
- **An artist you blocked stays blocked after you reopen the app.** Stored blocks were read back through a second fold, which emptied names made only of symbols and broke names whose own spelling contains a standalone "e" — "R.E.M." became `r m`, which matches nothing — so those came back and played again. A block is now folded once, when it is saved.
- **A collaboration is filed under one name however the catalog spells it.** `&`, `feat.`, `ft.` and the same name listed twice now land on the same artist, so its plays add up instead of splitting.

### Your data
- **"Export JSON" says exactly what it exports, and exports it.** The file is read from the database at the moment you ask — not from a screen snapshot that could be empty on a cold start or still name artists you just cleared — covers the whole stored history rather than the period on screen, and declares that in `scope` plus the retention caps in `limits`. Artist names come back the way they are spelled. If the history cannot be read, the file says `error` instead of reporting zero plays.
- **Tracks you rejected stay out of your export.** The calculation behind the file used to miss your rejections on a cold start, so an artist you had rejected could come back in the numbers you were handed.
- **The export counts every listen you have stored.** The history count came from the 50-row page the app shows on screen, so anyone past 50 listens was handed a file under-reporting their own history.

### Listening insights
- **A short listen no longer reads as "no history".** The screen hid the whole summary behind an empty card whenever the period's listening time rounded down to zero minutes, even with a track and an artist listed right below. The play count decides now, and the time reads "<1m" when a listen happened but did not reach a minute.
- **Artist names keep their accents.** The most played tracks list showed `ze neto cristiano` instead of `Zé Neto & Cristiano`.

## [v1.0.0-beta.22] - 2026-12-27

### Notes
- **This is a reliability release.** Most of what changed is under the hood — the sync engine and the offline-likes batch went through several rounds of independent review that turned up real defects, and they are fixed here. The items below are the ones you can see; the rest is the app behaving the same way more often.

### Offline likes
- **Cancelling the download of your liked songs actually ends it.** The batch could carry on after a cancel, because the cancel went around the queue that owned it; asking to cancel now goes through that queue, and a second start no longer runs alongside the first one.
- **Unliking a track takes it out of the batch that is already running.** The batch kept the list it started with, so a track you had just unliked still got downloaded.
- **The batch follows the account you are in.** Switching accounts no longer lets the previous account's request keep downloading.
- **A page that fails to arrive offers a retry** instead of ending the collection short.

### Playlists
- **Removing a track from a playlist in your account removes the row you picked.** A playlist can hold the same track twice; the screen now carries which copy you tapped all the way to the account, and the confirmation read asks about that copy instead of about the track. Before, the app removed every copy at once — and, with a second copy left in the playlist, it could report a removal that had worked as a failure.

### Diagnostics
- **The shipped build records the download trail and hands it over.** "Export diagnostics" used to come out of a release build nearly empty; the trail is now compiled into the release, carries no URL, address, token or cookie, and is redacted again as it is read back from disk — including IPv6 addresses.
- **A crash survives the process.** The trail of a crash is written in time to be read on the next launch, instead of living only in the memory that died.

### Library
- **Upgrading keeps everything.** The database version 6 migration is now proven against a real database file written by the previous version — installed, upgraded, and read back — instead of only against a test that could not fail.


## [v1.0.0-beta.21] - 2026-12-27

### Account
- **Your plays reach your YouTube Music history again.** The app asked the service for the block of tracking URLs it needs to register a play without quoting the player revision, and the service answers that with HTTP 200 and no tracking block at all — so every play was quietly dropped, and retried forever. It now asks the way a browser asks, and reports a play as one play: the entry, the "this actually happened" ping a few seconds in, and how much of the track was heard.
- **A play that started from a card on Home or Search now counts.** Those cards arrive without a length, and the app read a missing length as a one-second track: the entry closed after 0.85 s of audio and the history refused it. A missing length is now treated as missing, and what decides is what was heard.
- **The player's own track length is what the app decides with.** The player always knew how long the loaded stream was; it just never told the parts that needed it, so history, the end-of-track close and Last.fm all worked from metadata that was often empty.
- **Scrobbling works for tracks whose length is unknown** — four minutes heard is a scrobble, which is Last.fm's own rule for that case.



## [v1.0.0-beta.20] - 2026-12-27

### Notes
- **This release carries the same app as 1.0.0-beta.19.** Nothing in the build changed between the two: the only commit added here is the project record of that release, with the measured proof and the artifact hashes. If you are already on 1.0.0-beta.19 you have this app.
- **A playlist with more than 100 tracks no longer stops at the first page**, which is what 1.0.0-beta.19 brought: every page after the first arrives without a shelf around it, and the app used to discard it and call the playlist finished. Measured on a 191-track playlist — 100 rows on the first page, then 91 more — and confirmed in the app, where the playlist went from showing 100 tracks to showing all 191.


## [v1.0.0-beta.19] - 2026-12-26

### Playlists
- **A playlist with more than 100 tracks no longer stops at the first page.** Every page after the first arrives without a shelf around it — the service answers the continuation with the member rows listed bare — and the app only knew how to read membership from inside a shelf, so it took the first 100 rows, discarded the next page and declared the playlist finished. Measured against the service on playlists of 191 and 201 tracks: the exact same rows the app was throwing away. Rows that are not members (a bare suggestion carries no playlist marker) are still refused, and a titled suggestions shelf carried beside them is still not read, so the playlist shows what it holds and nothing it offers.


## [v1.0.0-beta.18] - 2026-12-25

### Playlists
- **A playlist created from the picker no longer starts out marked as broken.** The account got the playlist and its track — both were there — and the app then declared that same playlist interrupted and refused every later write to it, offering a retry that led to a conflict about a disagreement that did not exist. Right after the create, the service sometimes answers the first read of the new playlist with a page that carries no playlist at all, and the app read that as a write that went unanswered. The read now asks again before deciding, the confirmation that follows a write gets the same treatment, and two sides that already hold the same tracks are no longer a conflict whatever the stored baseline says.
- **Add to playlist now lists the playlists in your YouTube Music account.** The picker used to read only the playlists stored on the device, so anyone whose playlists live in the account — which is most people using a YouTube Music client — opened it on an empty list and read that as a broken button. Account playlists appear under their own "YouTube Music" subtitle and the track is written straight to the account, confirmed by the response that names the added track rather than by a plain success status. A playlist the app already keeps in sync is still listed once, as a local playlist, so the same destination never appears twice. A local file, which has no counterpart in the account, is never offered one.
- **The picker says what happened when nothing did.** An empty picker explains that a typed name is what you create a playlist from, and a refused write stays visible in the sheet instead of closing as if the track had been added — dragging the sheet down while a write is in flight no longer hides the message either.
- **The picker has a search field that also names the new playlist.** One field at the top of the sheet filters both sections as you type — accent- and case-insensitive, so "caja" finds "Cajá" — and the same text becomes the name when you create a playlist, so the create button is never a separate empty box hidden under a long list. A search that matches nothing says so, instead of looking like an account with no playlists.
- **The keyboard no longer closes the add-to-playlist sheet.** Tapping the text field dismissed the sheet in under a second and the keyboard never came up. The sheet was not being dismissed, it was being destroyed: the picker is hosted by the player, the player lives inside the floating footer, and the app hid that whole footer whenever a keyboard was visible — so the keyboard rose, the footer went away, and the sheet went with it. The footer now stays while it hosts the sheet that asked for the keyboard, the sheet's content is capped below the window height so the list scrolls instead of pushing the sheet off screen, and the sheet opens fully expanded so its buttons are visible from the start. Verified on a device with the keyboard up, including the harder path from the player's ⋮ menu.
- **Deleting or unlinking a playlist no longer does nothing.** Both used to refuse in silence once the playlist's sync had been interrupted — the app holds a playlist back after being killed mid-write, so an unaudited change is never written over — and nothing ever released that hold: the bulk retry skipped it, every cancel path skipped it, and the conflict screen that could have resolved it was blocked by the same hold and never appeared at all. One process death during a sync wedged that playlist for good, with no message and no way out but clearing the app data. The hold is now released by an explicit decision about that playlist: delete, unlink, retry, or picking a version in a conflict. Retrying is the one that cannot always run — if the interrupted write was the creation of the playlist itself and no id came back, the account may already have it, so rather than risk a second copy the screen says so and points at delete and unlink. The playlist screen says when its sync stopped and offers the retry, and a removal that could not happen says why instead of looking like a dead button. A bulk retry still leaves holds alone on purpose: an account-wide retry is not a decision about any one playlist. A deletion interrupted mid-write is the one case that keeps no screen of its own, and it is still pending.
- **A playlist whose sync was interrupted says so.** Adding tracks to it looked like it worked while the account write was dropped without a word — which is what a broken "add to playlist" looks like from the outside. The playlist now shows that its sync stopped and offers the retry.
- **Choosing the account's version in a conflict now imports it.** The dialog asked which version wins and then wrote the local copy over the account regardless — the opposite of the answer, and it cost the account the tracks only it had. The import still confirms a destructive answer twice before applying it, because an empty page that arrives by accident looks exactly like one that was emptied on purpose.
- **A retry that cannot run says why.** When the app was killed while creating a playlist, the account may already have it and no id came back, so the retry would risk a second copy. That case gets its own message and the two answers that resolve it without guessing — delete or unlink — instead of a button that quietly does nothing.

### Offline likes
- **Liked songs can be kept on the device.** A block under the liked-songs header turns the collection into files (Opus, about 4.8 MB a track) so the likes play without a connection.
- **Downloading the collection that already exists is its own button.** It used to be reachable only by turning on "download new likes", which meant consenting to tomorrow's automation to get today's collection. The switch now arms only future likes.
- **A new like joins the queue on its own**, and only after the local favourite and the account agree — a like the account rejected never downloads anything. Unliking drops it from the queue and keeps the file.
- **Opening the app catches up on what is missing**, and with the mode off it makes no request at all.
- **The network is observed instead of read once.** Turning the mode on over mobile data, or getting Wi-Fi back mid-batch, used to leave the card on "waiting for Wi-Fi" with no way out. The batch now resumes by itself when the connection it needs arrives.
- **The card says how much is left, not how big the collection is.** "1629 of 1630" while it runs and after it stops, and a single "All downloaded" line with no button or bar once nothing is missing.
- **The download action is a circle beside the title** that carries its own state — download, progress, done, or waiting for Wi-Fi — instead of a full-width button shouting over the collection it belongs to.
- **Pause while the batch runs; cancel appears once it is paused** — side by side the two read as the same action, and cancelling keeps every finished file anyway.
- **The liked collection is stored on disk**, so it opens filled instead of paying about 65 page requests on every cold start.
- **A scrubber reaches the end of a long liked list.** It appears from 80 items up, shows the letter under your finger (or the position when the list is not alphabetical), and TalkBack gets it as an adjustable value.
- **Fixed a crash on every launch** while the mode was on: the catch-up started before the model had finished initialising.

### Playback
- **A downloaded track plays from its file.** Choosing Lossless used to make the app hunt for a network source first, even for a track already on the device; offline that was the entire wait.
- **Searching lossless for a downloaded track is now a preference**, off by default, in Settings → Quality and sources → Preferences.
- **Without a connection the ladder stops asking the network**, which cost 1.4–3.0 s on every track change in airplane mode.
- **Only a network that actually delivers the internet counts as connected.** A Wi-Fi portal or a dead uplink has transport and no internet; the app used to treat that as online.
- **Try again now asks again.** The retry used to re-resolve and receive the verdict of the attempt that had failed — the negative cache, the stored reason, the source cooldown — so the same error came back. A change of track still leaves every cooldown alone.
- **A transient source failure no longer becomes a permanent "Unavailable"**, with a reason about lossless when what was missing was audio.

### Downloads
- **Every download leaves a trace, and the trace can leave the phone.** The build that runs on the phone recorded nothing about a download, so a track that refused to download could not be diagnosed at all. Each exit of the path writes a line — source, format, HTTP status, bytes, and the reason a source was refused — with no URL, IP or token in it. This build compiles that off in `release`, so the lines only reached logcat; from the next version the shipped app keeps them and Settings → Quality and sources → Preferences → Export diagnostics shares the file.
- **The percentage no longer rounds up to 100% before the last track**, in the likes card, the track row and the playlist batch alike.

## [v1.0.0-beta.17] - 2026-12-24

### Playback
- **Lossless is no longer refused over a few seconds of difference.** The catalog matcher used to reject any recording whose length differed from the source upload by more than 3 seconds. On the measured case that threw away the correct track — same title, same artist, exact match — because the YouTube upload is a shorter edit than the album cut, and the app fell back to Opus with the track sitting in the catalog. Duration is now a ranking signal, which the matcher already had, instead of a second gate on top of it. As a consequence, a track whose length is more than 20 seconds away is still refused: past that point the score drops below the exact-match floor on its own.
- **A failed lossless hunt no longer waits for the compressed lookup after giving up.** The compressed source is now requested alongside the lossless hunt as soon as it reaches the network, so when the budget expires the fallback is already in hand instead of only then starting. On the device that turned 4.5–6.2 s of waiting into 2.8 s.
- **The stream probe reads 8 KB instead of 256 KB** for FLAC, Ogg and MP3, whose signatures live in the first few hundred bytes. An MP4 container is still read at 256 KB for a faststart file, and pays a 512 KB tail on top when its movie box sits at the end, because neither box is in the first few bytes. **`manifest.json` is fetched alongside the search** instead of before it.
- **A source that just lost the stream is no longer asked again in the same attempt**, so recovery goes to a different source instead of repeating the one that failed.

### Lyrics
- **The lyrics timeout now cancels the request.** A blocking socket read used to ignore the timeout, which turned the 8 s budget into a floor as long as the connection's own 10 s read timeout — 16 s in the worst measured case, with two requests in series.

### Playlists and discovery
- **Spotify imports match tracks in parallel**, bounded to three at a time, with the playlist order preserved and progress counted once per track. A 50-track import used to be 20–30 s of strictly sequential lookups.
- **AI search suggestions run their lookups in parallel**, bounded to two, instead of one after the other.

## [v1.0.0-beta.16] - 2026-12-23

### Library
- **Playlist folder cards match Downloads and Local files.** Folder cards now use the same vertical card layout (`22 dp` radius, `116 dp` minimum height, generous padding) as the **Downloads** and **Local files** shortcuts, keeping the editorial **FOLDERS** header, smart mosaic (`1 / 2 / 3 / 4+`, never showing empty gray slots), and the quick-play button in the top corner.

## [v1.0.0-beta.15] - 2026-12-23

### Player
- **Add to playlist is now one tap from the player footer.** The three footer pills are now **Lyrics · Queue · Playlist**, opening the playlist picker directly without shrinking the song title or the cover on smaller screens. **Sound & transitions** stays available in Settings and now also sits inside the player's **⋮** menu.

### Library
- **Local playlist folders.** Group local and YouTube Music playlists into local folders stored in Room (`accountScope`, `ON DELETE CASCADE`), without modifying YouTube Music. Deleting a folder never deletes its playlists, a playlist can belong to multiple folders, and references to playlists removed from YouTube Music are flagged with a one-tap cleanup button.
- **Editorial header and compact smart mosaic cards.** When empty, a subtle dashed strip invites you to create the first folder. With folders created, the **FOLDERS** section uses compact 2-column horizontal cards whose cover adapts automatically to 1, 2, 3 or 4+ playlists — never showing blank gray placeholder rectangles.
- **Equal-height Library shortcuts.** **Downloads** and **Local files** now always match in height even when subtitles wrap to different line counts.

### Fixes
- **Restored queue artwork stays attached to each track.** The playback checkpoint used to strip the cover URL before saving, so reopening the app showed the bundled placeholder across tracks until a new search ran. Checkpoints now keep the URL and older checkpoints repair remote covers automatically from the track ID.
- **Playlist suggestions no longer mix into playlist members (from beta.13).** Documenting the fix that landed in `v1.0.0-beta.13`: YouTube Music playlist parsing now restricts membership to the playlist shelf itself, and remote track removal is available from the track menu.

### Languages
- Added localized labels and CLDR plural forms for the **Playlist** footer pill and **Playlist folders** across all 31 languages, passing the full translation coverage gate.

## [v1.0.0-beta.14] - 2026-12-23

### Updates
- **The update sheet no longer hides its own button.** It opened at the sheet's half-height anchor while its content was taller than that, so the primary action and both secondary ones sat below the cut with nothing on screen saying there was more to scroll. The sheet now opens fully, its content decides the height, and that height is capped by the window so the column scrolls instead of overflowing.
- **The release notes can be read in full.** The block was clipped at six lines with an ellipsis in the middle of a sentence — exactly the thing someone opens the sheet to read. It scrolls now, and a soft edge shows where the text continues instead of an edge cutting through the letters.
- **One GitHub action instead of two.** On a build that does not install in place, the primary button already reads **View on GitHub** and the row underneath offered the same destination again. The duplicate is gone.
- **The sheet reads correctly in right-to-left layouts.** The notes come from the release page and are usually in English; laid out with the screen's right-to-left direction, the full stop opened each line and the bullet closed it. Each paragraph now follows its own direction, the size unit stays beside its number instead of jumping to the far side, and the subtitle keeps the title's edge in both directions — measured in Arabic and in English at four sizes, because fixing one direction had already broken the other twice.

### Languages
- **786 strings that were still English in 30 languages are translated.** Whole screens had never been translated: the offline state and its explanation, the empty library ("Bring your collection to Wave", "Connect account"), the insights delete confirmation, the queue ("Up next", "Save queue as playlist"), and settings ("Dynamic colors", "Genres", "Moods", "Sound"). Each language keeps the register its file already used, and product or format names stay as they are.
- **A test now covers the whole translation surface.** `MissingTranslation` only fires when a key is absent, never when it is present and still in English — which is how two areas of the app shipped untranslated and were only found by looking at a screenshot. Every visible key in all 31 languages is now checked for presence, English text, format placeholders, plural forms, a stray apostrophe and invisible direction marks. Words that genuinely are the same in a language are listed one language at a time, so a new key or a new language is covered the day it lands.

### Known limitations
- **This build was validated on emulators, not on a phone.** The suites, the update sheet in both directions and the optimised build are green; the physical pass — the update sheet over an existing install, the update from the previous version with the same signature, and a walk through the newly translated screens — still has to happen before the release is published.

## [v1.0.0-beta.13] - 2026-12-23

### Identity
- **Every mark in Wave now comes from the same drawing.** The launcher icon had moved to the Sheet artwork while the in-app mark, the notification icon, the widget art and the splash symbol were still built from the old three-ribbon drawing — so the icon on the home screen and the mark inside the app were two different logos, and the notification was a third. The launcher foreground is now the single master: the in-app mark, the white notification silhouette, the widget artwork and the native splash symbol are generated from its exact ellipses, at sizes chosen to keep the weight each one had. A test compares the five vectors ellipse by ellipse, because a redrawn curve here produces a logo that is almost right, which is the worst kind.
- **The ribbon geometry is gone.** `WaveRibbonGeometry`, its test and the four ribbon-only colours nobody drew any more were deleted rather than left behind as a second source of truth.

### Opening
- **The cold start opens the way the icon looks.** It used to begin from the ribbon drawing, so the system splash handed over to a different shape. The opening now starts from the launcher artwork: the mass compresses, the three layers fan open, each pair splits into twelve ellipses, the crest and the body settle into bands, the deep layer becomes water that fills the bottom and rolls outward while the app dissolves underneath. The native splash symbol is regenerated from the same geometry, so the first drawn frame is identical to the vector the system shows before it.
- **The full opening is for a launch that deserves it.** Only a cold start from the launcher gets the whole gesture: warm starts, notifications, the widget, media search and history get the short bridge, and recents restore, onboarding, fixtures and reduced motion get neither the gesture nor the wordmark. The screen stays untouchable until the app is composed.

### Settings and updates
- **Updates have a page of their own.** They were four loose rows inside the *About* card: two switches, another switch and a row with a chevron that opened a sheet — and nothing anywhere answered "which version am I on, which channel, and when did it last check". *About* now has a single **Updates** row that shows the current state in its subtitle and opens a page with the version, the channel, a **Check for updates** button, the time of the last check, the flow itself when there is something to show, and the two automatic-update switches.
- **The channel is read from the build, not chosen.** The beta toggle asked the user to describe the build they were running, and the answer could disagree with it — a stable install could opt into betas and a beta install could stop saying it was one. A build whose version carries a prerelease suffix follows prereleases; a stable build follows stable. The toggle and its stored preference are gone.
- **The same update flow no longer appears twice.** The sheet and the page share one body, so the states — downloading, verifying, a hash or signature failure, the install permission, the ready APK — are written once.

### Languages
- **The Qobuz add-on block is translated into all 31 languages.** It had been written in English and copied into every locale file that way, and the explanation ended in English on every phone that was not Portuguese, Spanish or Arabic.
- **The update sheet is translated into the 27 languages that had it in English.** Downloading, verifying, the five failure kinds, the install permission, the ready APK and the buttons. The vocabulary stays native per language, and `SHA-256`, `APK`, `GitHub` and `Wi-Fi` stay as they are.

### Under the hood
- **A layout gate now covers the phone widths, both directions and large text.** The five main screens are rendered in 175 combinations — 320, 360, 384, 411, 432, 448 and 480 dp, at font scales 1.0, 1.5 and 2.0, in left-to-right and right-to-left — and the run fails when content is pushed outside the window, a control is smaller than 40 dp, two controls overlap, or a screen draws almost nothing. The gate also renders a deliberately broken screen and requires the checks to flag it, so a harness that stopped measuring fails instead of passing. All 175 combinations pass; between 360 and 480 dp the app stretches rather than rearranging, which is what the range is meant to do.
- **A screenshot tool renders the same widths to PNGs** for looking at the state before changing it. It asserts nothing and is not part of the suite.

### Known limitations
- **This build was validated on emulators, not on a phone.** The automated suites, the layout gate and the optimised build are green; the physical pass — cold start from the launcher on the ColorOS build, the notification icon against the system tray, the updater page over an existing install — still has to happen before the release is published.

## [v1.0.0-beta.12] - 2026-12-23

### Privacy and security
- **Offline mode is now a property of every client instead of a side effect of a test helper.** The gate that blocks network calls was installed inside `qaAudit()`, an extension meant for QA instrumentation, so every client that remembered to call it was protected and nothing enforced that they did. No client was actually missed — the risk was structural: a new client, or a build that stripped QA code, would have silently lost the protection with no test to notice. Every outbound client now goes through one shared builder that installs the gate on its own, and a test fails the build if a client appears without it.
- **The player cipher configuration is pinned to a reviewed commit and validated before it is cached.** It is fetched from a third-party repository that nobody signs, and it drives the signature timestamp and the signature expression used to build stream URLs — so whoever could push to that repository changed what every install executes on its next refresh. The fetch now points at a fixed commit, and Wave validates the parsed shape of the file itself: the schema version, the player hashes, the signature expression grammar, the class name grammar, the timestamp and the aliases are all checked, and anything else is discarded and the built-in configuration is used instead.
- **The installer re-checks the update before launching it.** The APK's hash was verified when the download finished, but the install step only checked that the file sat in the updates folder. The hash is now checked again against the one held for that download, immediately before the installer is launched; a mismatch wipes the staged file and shows the existing failure state.
- **The hidden WebView used for playback tokens can no longer read files or content providers.** It loads a bundled page, runs remotely served code and exposes a JavaScript bridge back into the app, and file access was left at the platform default — which is still enabled on Android 8 and 9. File access, content access and cross-origin file access are now off.
- **A Muzo CDN host is checked as an address, not as text.** The allowlist that decides which host may receive the stored Muzo key matched four text prefixes, so link-local addresses, carrier-grade NAT ranges, IPv6 unique-local addresses and IPv4-mapped IPv6 forms all passed. Classification now runs on the parsed address, and the remembered hosts are bounded instead of accumulating for the life of the process.
- **The Muzo key is no longer handed to any UI caller in the clear.** The credential manager now returns a masked form (`tes…3456`) for display, and the settings screen reads the raw value only through a dedicated accessor while its reveal toggle is on.

### Sleep timer
- **The sleep timer no longer dies with the screen.** The countdown used to live inside the screen's own state, while playback deliberately outlives it: set a 30-minute timer, swipe Wave out of recents, put the phone down, and the music kept playing because the timer had been silently cancelled with the screen. It now runs where playback runs, so it survives the app being swiped away, and it pauses what is actually playing rather than what the UI last saw. The remaining time is saved, so a timer still has most of its time left if Android restarts the app in the background, and a wall clock that moves backwards cannot make the timer longer than what was set. The countdown, the player sheet and the podcast timer pill all read the same value, unchanged.

### Accessibility
- **The loading placeholders and the download rings respect reduced motion.** Three animations kept animating with reduced motion switched on: the track skeleton and the two circular download indicators. The skeleton rows also stop animating when they are off screen or the app is in the background, announce themselves as loading to a screen reader, and the queue and the readiness screens now share one placeholder instead of two.
- **A screen reader can now tell which chip is selected.** The quality and language chips in the welcome setup, the crossfade selector, the quality selector in **Quality & sources** and the Smart Radio mode and seed lists announced a radio button without ever announcing its state — the selection was carried only by a check icon, which a screen reader cannot read. They now publish selected and checked state properly, with the same look.
- **The mini player no longer says "Pause" while a track is still preparing**, matching the expanded player.
- **Starting, preparing and failing are announced** instead of passing silently. The announcement is scoped to those states, so a track change does not turn the dock into chatter.
- **Two controls reached the 48 dp minimum:** the Qobuz addon info button and the clear button on the selection bar. Their glyphs are unchanged.
- **Two chevrons now mirror in right-to-left layouts**, like every neighbouring row.
- **The mini player says "Preparing audio…" instead of a bare "Loading…".** While a track's stream is still being resolved the dock fell back to the same text used for a loading list, so the artist and codec line vanished into something that said nothing about the song being on its way. Every one of the 32 languages has its own wording for it.

### Empty states and confirmations
- **A list that came back empty is no longer a dead end.** On Home's releases shelf and on remote album and artist pages, an empty answer was drawn as a small grey line with no title and no way forward — including when the request had actually failed without saying so. Both now use the same notice as a real error, with the **Try again** action those screens already had. The short grey source labels stay where they belong: for notes that really are only notes.
- **Removing one download asks first.** The trash icon on a broken download in **Download health** deleted the file on a single tap, while removing everything in Settings already asked for confirmation. It now opens the same confirmation dialog, so the destructive action looks and behaves the same wherever you find it.

### Under the hood
- **The welcome setup and Settings now use the shared spacing and radius scale.** Both screens hard-coded 201 spacing values and corner radii next to a token set the rest of the app already follows. The values were mapped one to one, so nothing moved on screen; the four card radii in Settings with no matching token were left exactly as they were rather than being rounded into an existing one.
- **The dock label uses its named style.** The dock label re-declared a text style that already existed under a name of its own, and that named style was used nowhere. It now uses it, so the dock's label has a single definition.

### Player and layout
- **German fits the "Queue" pill again.** On a 360dp phone the footer pill left about 59dp for its label, and `Warteschlange` needs about 80dp, so German users permanently saw `Wartes…`. A label that does not fit now drops to icon-only and the pill keeps its height, its width and the row's rhythm, with the label moved into the control's description for screen readers. English is unchanged.
- **Queue tabs and the podcast speed and sleep pills survive a large font.** At font scale 2.0 the tabs truncated hard, and the speed pill — fixed at 60dp on both axes with no ellipsis — clipped its last glyph with no sign of it. Both now cap the font scale like the footer pills already did, grow instead of being pinned to a fixed height, and show an ellipsis when the text still does not fit.
- **The welcome setup's main button no longer clips its label** at a large font scale; it was the only fixed-height button left in that step.

### Playback and audio sources
- **The source order you choose is the order you keep.** Putting Qobuz above YouTube Music was meant to be a default and a one-time migration, but the rule was re-applied on every load and on every reorder — so dragging YouTube Music back above Qobuz was silently reverted and the old arrangement was even written back to disk. A new install still starts with Qobuz above YouTube Music, an order saved before the change still gets migrated once, and after that the arrangement is yours.
- **A track rescued from a stalled start now says why lossless was skipped.** When the player gives up on a start and re-resolves without hunting lossless, it still reports the quality you chose while handing back a compressed stream — and the audio info dialog showed no reason at all, exactly on the path that exists because something went wrong. It now names the provider failure that triggered the bypass. If that bypass still lands a lossless stream, no reason is shown, because nothing went wrong.
- **"Lossless only on Wi-Fi" no longer fails behind a VPN.** A VPN replaces the active network, and its capabilities never report Wi-Fi, so a user on Wi-Fi with a VPN running was told lossless was restricted to the network — the opposite of what they configured. The tunnel's underlying connection is now taken into account. A VPN over mobile data still restricts lossless.

### Lyrics
- **Translation no longer needs a Gemini key.** The translate control appears for any song with lyrics and works out of the box: a public endpoint with no key, no account and nothing to configure translates the song into your app language. A Gemini key, when present, is still used as an optional upgrade. Answers are cached on disk (bounded, and cleared by Android like any other cache), a song that is already in your language shows no translation at all, romanized lyrics are retried in their own script rather than coming back untouched, and any failure simply leaves the original lyrics in place.

### Playback and audio sources
- **The compressed stream is fetched alongside the lossless search, not after it.** With **Lossless** selected, Wave used to spend the whole start budget hunting lossless and only then ask for compressed audio, so a slow addon made you pay both waits in series — the five-and-a-half-second band measured on a real device. The compressed resolve now starts at the same moment as the hunt: if lossless wins inside its budget its answer is used and the compressed one is dropped; if the budget runs out, the answer already on its way is returned. The compressed attempt never spends credits, is never started when a local file or download comes first, and is skipped for background prefetch. Expected worst case drops from ~5.5s to ~3.5s; a fast lossless start is unchanged at ~2.2s.
- **A start that produces no audio at all is now rescued.** The stall watchdog only existed after a stream URL was loaded, so a start whose own resolution hung — typically after tapping next while a previous resolution was still in flight — had no observer at all: a preparing spinner, no duration, past fourteen seconds. Wave now watches every start: eight seconds with no stream re-resolves the track without hunting lossless, and four seconds more without audio reports a real failure, so the existing error card with **Retry** appears instead of silence. A late answer from a track you already skipped past can no longer load its audio or clear the current track's preparing state.
- **A track can no longer freeze forever while Lossless is chosen.** Four separate defects compounded into the freeze seen on a real device — a new track, position 0:00, a pause button that claimed playback, no codec badge, no error, one case stuck past 100 seconds. The start budget could not cancel the network call it wrapped, the compressed fallback pass ran with no bound at all, nothing watched a start that never advanced on a stable connection, and the player never said it was still preparing.
- **The start budget now cancels for real.** Every source used by the lossless ladder ran a blocking request inside a coroutine, and a blocking request ignores cancellation — so a "2 second" budget measured 5.6s and 9s, and sometimes never returned. Requests are now cancellable, and the budget is enforced whether or not the source cooperates, so it is a ceiling rather than a floor.
- **One deadline for the whole lossless search.** Sources used to get their own full budget, so the playhead waited for their sum; now the ladder shares a single deadline and whatever compressed answer is already in hand is returned the moment it expires.
- **The compressed fallback is bounded too.** The second pass is the one that reaches YouTube Music, and an unbounded search plus three stream candidates plus a ranged probe is what could hold the player for over a minute. It now has its own ceiling, and a slow provider can no longer starve the provider after it.
- **Every start is watched.** A stall watchdog used to arm only when the network changed, so a stuck start on stable Wi-Fi had no observer. Wave now watches each start, and if the playhead has not left 0:00 after a few seconds it re-resolves the same track once without hunting for lossless; if the track still does not start, the failure is reported instead of hidden.
- **The player says it is preparing.** While a track's audio is still being resolved the main control shows progress rather than a pause button that claims playback, the mini player reads as loading, and a real failure keeps the existing error card with **Retry**.
- **A Qobuz rate limit no longer strands playback on Opus.** A `429` — or the addon's own quiet window — was being counted as a provider failure, so a few skipped tracks escalated the cooldown to five minutes even after the addon had recovered. It is now treated as flow control: the source rests for exactly the window it asked for, returns as soon as it accepts requests again, and its absence is no longer cached as a verdict about the track.
- **High quality no longer asks the addon for FLAC.** Only an explicit **Lossless** preference requests lossless from the Qobuz addon; **High** now gets a stable compressed stream instead of a lossless request that could fall back mid-queue.
- **Quality & sources is honest about where lossless comes from.** The Qobuz row reads `FLAC · Hi-Res · Community addon` and carries an inline explanation that lossless comes from a free shared addon, what happens when it refuses requests, and that Wave returns to it automatically once it accepts again.
- **The same rate-limit rule now covers Muzo.** A `429` from the paid catalogue is flow control too, so it rests for the window the service asked for instead of escalating a failure count and surfacing as a provider error.
- **Muzo can repair a stream it already sold.** Playback recovery may spend one paid lookup on the first attempt to restore a track the user is already playing, and an expiring paid URL is refreshed from cached variants; speculative prefetch still never spends credits.
- **One spending permission instead of two.** Allowing Muzo credit spending now also allows the lossless paid lookup. The separate "allow paid lossless lookup" switch and its status line are gone, and revoking the single permission still closes both paths immediately.
- **A slow lossless provider can no longer stall the start of a track.** Each network source now gets a 2-second budget to prove it has lossless before the player is released with the compressed fallback. Previously the whole ladder ran under plain HTTP timeouts — manifest, search and up to three stream candidates at 10s each, then the paid catalogue at 25s — so a degraded provider held the playhead for tens of seconds before landing on the very same fallback. The budget bounds waiting, not the source: nothing is marked as failed, local files are never bounded, and background prefetch is exempt so a slow-but-healthy provider can still warm the next track.
- **A fallback chosen under time pressure is not cached as final.** When the lossless ladder runs out of budget the compressed answer is cached for 60 seconds instead of the full remote TTL, so a later play asks for lossless again rather than staying on Opus.
- **The catalog addon can no longer play a different recording.** That source resolves audio by searching a title and an artist, and nothing in its answer proved the bytes were the requested song — so a same-name track could play under the right artwork. Now only an exact title, artist and length match is considered, and the stream itself is read before it is trusted: a ranged read of the file header gives the real container and the real duration. If the bytes are lossy, or the length belongs to another recording, Wave falls to YouTube Music, which resolves by id.
- **The addon is a lossless source, nothing else.** A compressed catalog answer has no advantage over YouTube Music, so it is no longer accepted; that also removes the class of wrong matches that carried no quality benefit.

## [v1.0.0-beta.11] - 2026-12-22

### What's new
- **New launcher icon:** Updated adaptive and monochrome launcher icons with the stacked three-layer cyan, blue, and navy wave artwork on a light gradient squircle.
- **Qobuz prioritized above YouTube Music:** `Qobuz` now appears above `YouTube Music` by default in **Quality & sources**, and existing saved orders migrate automatically.
- **Preferred quality in onboarding:** Choose **Automatic**, **High**, or **Lossless** right inside the welcome setup (placed above App language, available with or without a Google account).
- **Home layout default:** **Featured Today** now sits above **Jump back in** by default, with a one-time migration that preserves manual reordering.
- **Refreshed README & Light Mode showcase:** Reorganized README in a cleaner scannable layout with audio source comparison table, SHA-256 verification steps, FAQ, updated badges, and real Android 15 Light Mode captures.

### Accessibility, architecture & polish
- Added `heading()` semantics to section titles, polite `liveRegion` loading announcements on `ShimmerBox` and empty states, and `loading` strings across all 32 supported locales.
- Long player titles wrap up to two lines when reduced motion is enabled while keeping marquee scrolling when animations are on.
- Unified typography (`WaveDisplayPlayer`, `WaveTitleSection`, `WaveBodyCompact`, `WaveLabelDock`, `WaveMono`) and spacing (`SpacingTokens`) tokens, switched numeric insights counters to Outfit tabular figures, and applied active-track palette tinting in `TrackDetails`.
- Modularized settings state holders (`HomeLayoutState`, `AppearanceSettingsState`, `SoundSettingsState`, `ScrobbleState`), typed global routing (`WaveRoute`), organized 44 UI/state files by feature directory, and centralized `WaveWindowClass` responsive thresholds.
- Preserved the existing floating navigation bar, mini-player, artwork thumbnails, and core playback engine unchanged.

## [v1.0.0-beta.10] - 2026-12-21

### What's new
- Slide between Home, Search and Library with a floating selection indicator. The mini-player folds into a small cover as you scroll and expands into the full player with a continuous artwork transition.
- Open Podcasts from Search or Library. Your unfinished episodes come first in Podcasts. Home shows them only when you were listening to a podcast.
- Start a radio mix from your favorites, explore new music or combine up to five songs. Search for a track by a line from its lyrics.
- Explore popular songs, latest releases and favorites on artist pages. Long-press to select multiple tracks and choose artists to avoid in recommendations.
- Check offline downloads for incomplete files. Enable synced lyrics in media notifications on supported devices.

### Playback and accessibility
- Improve stream recovery and transitions between tracks.
- Mirror the navigation bar and mini-player in right-to-left layouts. Add translations for radio, lyrics, downloads and artist pages in 29 more languages.
- Keep the latest seek target during playback recovery and distinguish media transport failures from decoder and output failures.
- Clarify the volume transition setting and separate detected audio input from unverified physical output.
- Normalize known audio without amplifying tracks with missing loudness data.
- Restore scoped playback checkpoints in a paused state, and block app network requests in offline mode.

## [v1.0.0-beta.9] - 2026-12-17

### What's New
- **A new Wave identity:** the adaptive/monochrome icons, notification mark, in-app WaveMark and cold-start opening now use the three-ribbon symbol and its cream, bright blue, cyan and navy palette.
- **More reliable playback:** seek recovery keeps the last target and pause state, uses at most two app-coordinated attempts per incident, preserves Lossless and never creates an extra paid lookup.
- **NewPipe as the final recovery attempt:** when a native YouTube seek fails with a media/range transport error, the last bounded app-level attempt uses NewPipe directly instead of rotating to another native client. HTTP status failures still rotate native clients first; everything remains inside the same two-attempt recovery budget.
- **Settings without a Google account:** the Home header no longer turns into a login prompt for signed-out users. It opens Settings (theme, audio sources, downloads, privacy, EQ and more), while Google sign-in stays optional inside Settings.

### Design
- **Three-ribbon identity:** the app icon, monochrome/adaptive icon, notification mark, and in-app WaveMark now use the folded three-ribbon master artwork with the sampled cream, bright blue, cyan, and navy palette.
- **Synchronized cold start:** Android 12+ system splash and the Compose opening share one normalized vector geometry, so the first frame matches the native splash without a wordmark or a second splash. The ribbons expand into one wave and reveal the already-composed Home. Android 8–11 gets a matching static launch bridge that is removed after the first draw, and reduced motion skips the opening.

### Playback reliability
- **Seek recovery:** playback now keeps the last seek target, preserves pause/queue state, handles transient HTTP/range/network failures with a bounded two-attempt app budget, and only renews that budget after stable playback or a deliberate retry. Rejected media URLs are evicted from recovery, normal cache and prefetch paths.
- **No extra paid lookups:** recovery, retries, seeks and prefetch never request paid Muzo network calls; existing free/cached URLs and the two-pass Lossless policy are preserved.
- **NewPipe fallback:** YouTube audio resolution can use the pinned NewPipeExtractor v0.27.1 as a last resort, with a dedicated isolated transport, timeout, single-flight deduplication and offline tests. After a non-HTTP native failure, the final recovery attempt prefers NewPipe directly. NewPipe is not a new source and never claims lossless quality.

### Lossless and sources
- **Two ordered Lossless passes:** with Lossless selected, Wave first searches eligible lossless sources in the user's order; compressed audio is considered only in a second pass when alternate sources are allowed. YouTube Music does not end the lossless search, prefetched compressed audio cannot bypass an earlier lossless candidate, and recovery/prefetch never create new paid requests.

## [v1.0.0-beta.8] - 2026-12-16

### What's New
- **Automatic YouTube Music sync:** optionally keep your liked songs, playlists, and eligible listening history in sync with your YouTube Music account. Sync is opt-in, and existing accounts remain in control of their preference.
- **More ways to listen:** Wave now supports a configurable audio-source system with local files, downloads, YouTube Music, and optional Muzo Data, with fallback and clear quality reporting.
- **A clearer Settings experience:** playback, sound, podcast speed, sleep timer, downloads, storage, privacy, activity, integrations, and account sync are organized into focused sections with real availability and authentication states.

### Playback and Audio
- **Configurable audio sources:** choose your source order and use Automatic, High, or Lossless quality preferences where the source supports them. Network and Wi-Fi restrictions are respected, and playback falls back when a source is unavailable.
- **Real quality and safer resolution:** Wave identifies the quality actually being used, caches resolutions, and avoids duplicate provider requests while a lookup is already running.
- **Local music and downloads:** indexed local tracks are matched against your library and remain playable offline. Downloads continue to use the existing storage and recovery flow.
- **Muzo Data is optional:** a personal Muzo key enables the integration only when you configure it. Muzo can consume credits, so Wave requires explicit consent before making a paid request and never enables credit use during an update.
- **Palv remains unavailable:** Wave does not ship a Palv client until an official independent-client integration is authorized.

### YouTube Music Sync
- **Opt-in setup:** the global sync preference is available during onboarding and in Settings; it stays off until you explicitly enable it.
- **Library sync:** likes and unlikes, playlists, and eligible listening history use an operation outbox, survive offline periods, and retry after reconnection.
- **Account safety:** operations are isolated per account, conflicts are handled before applying changes, and private sessions are respected. Redundant manual publish actions were removed in favor of the sync status and retry controls.
- **Cache-aware**: account library reads use the existing cache and invalidation rules instead of repeating unnecessary requests.

### Motion and Performance
- **Player motion refinements:** opening and closing the player no longer forces the Home navigation to do the same composition work on every animation frame, making the transition smoother and keeping the Home responsive.
- **Cover continuity:** adjacent covers are prepared before track changes, and the player uses a tonal transition instead of a generic note icon while a real cover is loading.
- **Stable gestures and navigation:** the mini player, floating navigation, play/pause controls, haptics, reduced-motion handling, and right-to-left layouts were refined together for more predictable interruptions and reversals.

### Design and Usability
- **Settings organization:** Playback compact, Quality and sources, Sound and transitions, Podcast speed, Sleep timer, Downloads and storage, Privacy, Activity and integrations, and account sync now live in clearly separated sections.
- **Contextual states:** source availability, authentication, download state, and Muzo consent are shown as real states instead of generic switches or duplicate actions.
- **32 languages and RTL:** the new interface text is localized across the supported languages, including right-to-left layouts.

### Fixes
- **Muzo credit safety:** explicit consent is required before a credit-consuming request; disabled sources are never queried, and fallback order preserves paid-source isolation.
- **Library consistency:** liked state now stays consistent across the player, Home, and Library, and local history remains first when filling Listen again.
- **Cache and request correctness:** global matching, source resolution, and account library reads share in-flight work and respect invalidation instead of launching duplicate calls.
- **Playback recovery:** stream recovery and download state handling were tightened for interrupted or unavailable sources.

### Known Limitations
- Wave uses an unofficial YouTube Music integration. Changes to the service can affect sign-in, catalog access, or playback. Wave is independent of Google and YouTube.
- Some catalog, playback, and sync features depend on your account, region, or the availability of the source. Lossless playback depends on the source providing it; Wave does not promise Hi-Res or bit-perfect output.
- Muzo Data is optional and requires your own key. A request can consume credits only after your explicit authorization in the app.
- Palv is not available in this release.
- Optional episode summaries and lyric translation require your own Gemini API key; transcript search works without a key.

### Installation
Wave requires Android 8.0 or later. Download the APK from the Assets section of this release and install it on your phone. If you are updating over an existing build, Android requires the same signing certificate. Back up local data before switching builds; Wave does not migrate data from other apps or from a build signed with a different certificate.

## [v1.0.0-beta.7] - 2026-12-16

### Home and library
- **Listen again:** finds up to five recent tracks, keeping local history first and filling the remaining slots from the connected account. Studio, live, acoustic, remastered, and remixed versions stay distinct, with the last played version first.
- **Liked songs:** loads the complete liked-songs collection page by page and keeps the liked state consistent across the player, menus, and Library.
- **Local music and insights:** play music stored on your phone and review listening time, favorite artists, and busiest hours on the device.
- **Home polishing:** the Listen again module now uses a tonal card for the latest track, aligns its artwork and menus with the rest of Home, and hides itself when there are no recent tracks.

### Playback and queue
- **Recording-aware radio and queue:** recommendations preserve distinct versions of the same song and avoid unavailable tracks, podcasts, blocked artists, seeds, and repeats of the current batch. Autoplay checks the live queue and recent session history before adding tracks.
- **Stream and audio reliability:** improved stream recovery and prefetching, with real loudness normalization for more consistent playback.
- **Optional audio tools:** SponsorBlock, Listening Insights, and Last.fm / ListenBrainz remain available from Settings, with credentials stored using Android Keystore encryption.

### Experience and languages
- **Refreshed Wave presentation:** a new ascending-wave icon, adaptive and notification assets, and a cold-start launch animation that hands off to Home. The player, mini player, and navigation keep their existing artwork-driven look.
- **Design and accessibility polish:** improved lyrics contrast and weight, clearer search and Library pending states, correct podcast episode routing, reduced-motion handling, and a more consistent floating navigation dock.
- **Settings and setup:** the welcome guide now asks for theme, catalog region, and language in that order. The unused player cover-style selector was removed; App theme and Playback remain in their existing sections.
- **32 interface languages:** all Wave strings and the new interface text are available across the supported locales, including right-to-left layouts.

### Installation
Wave requires Android 8.0 or later. Download the APK from the Assets section of this release and install it on your phone. If you are updating over an existing build, Android requires the same signing certificate. Back up local data before switching builds; Wave does not migrate data from other apps or from a build signed with a different certificate.

### Limitations
Wave uses an unofficial YouTube Music integration. Changes to the service can affect sign-in, catalog access, or playback. Wave is independent of Google and YouTube. Optional AI episode summaries and lyric translation require your own Gemini API key; transcript search works without a key. Some catalog and playback features depend on account availability and region.

## [v1.0.0-beta.6] — 2026-12-14

### Redesign ("Mistura"), Dark Mode & Floating Dock
- **Warm Obsidian Dark Mode (`#0F0E0D`):** replaced cold slate-navy dark surfaces (`#111318`/`#252932`) with warm obsidian graphite (`#0F0E0D` / `#1C1A18` / `#2B2825` / `#F2EFE9`) across app surfaces, floating dock, and window background so dynamic album artwork shines without clashing.
- **Compact Icon-Only Floating Navigation & Centered Mini Bubble:** sleek `240 dp` floating pill with `24 dp` icons, `52 dp` concentric circular active indicator, spring-settled 1:1 horizontal drag scrubbing + threshold haptics, and symmetric centering with the Cider-style `56 dp` cookie bubble (`12 dp` gap).
- **Theme-Adaptive Artwork-Driven Player & Mini Player:** edge-to-edge top artwork with smooth gradient fade, 30sp bold title + Like action, unified wavy `ExpressiveProgress` across the collapsed bubble, mini player, expanded player, and lyrics, and adaptive palettes derived from the current cover art (light palette in Light mode, dark palette in Dark mode). Video mode was removed for a 100% audio-focused top bar.
- **Choreographed Mini → Player Transition:** shared-cover expansion (`cubic-bezier(0.23, 1, 0.32, 1)`), interruptible drag-to-dismiss (40% settle threshold), animated collapsed footer padding, and full `reducedMotion()` support.
- **Fullscreen Editorial Lyrics & Queue:** redesigned fullscreen lyrics (34–36sp bold active line) and fullscreen *"Up Next"* queue with 48dp covers and drag handles.
- **Line A Navigation Surfaces (Home, Podcasts, Search, Library) & Detail Consistency:** borderless *"01 Listen again"* rows, `128 dp` *"02 Stations for you"* carousel, real YouTube Music Explore categories in Search, inline Library search + `+` menu, and unified detail typography.

### Podcasts Experience Upgrade
- **Inbox-Style Podcasts Home:** *"01 Continue listening"* tonal card with **`Resume · X min`** remaining pill and **`AI Summary`** shortcut, *"02 Your shows"* horizontal row, and *"03 New episodes"* promoted above discovery with interactive counter filter chips (*All*, *In progress*, *Downloads*).
- **Editorial Episode Detail Screen (`PodcastEpisodeDetailScreen`):** artwork-tinted header, clickable show link, full show notes (`episodeContext`), chapters, Gemini AI Summary, and timed transcript excerpt search in one screen.
- **Fixed-Size Podcast Player Footer & Transcript Search Fix:** consolidated podcast player controls (`✦`, `1x`, `🌙`/`15m`, `☰`) into fixed-size buttons that never resize when tapped, and migrated transcript excerpt search to a fullscreen `Dialog` with `imePadding()` so opening the keyboard never dismisses the sheet.

### Music Intelligence (Phase 0) & Playback Continuity
- **Persist & Restore Last Playback State:** Wave now remembers your last played track, queue window, and progress across app restarts, restoring the Mini Player paused and ready to resume immediately.
- **YouTube Music Related Tab (`MPTRt*`):** activated `relatedBrowseId` parsing and LRU caching to enrich recommendations and radio pools beyond standard `RDAMVM` watch lists.
- **Room `v1 → v2` Behavioral Telemetry & Feedback:** non-destructive migration adding `play_events` (completion ratio, early skips `< 30 s`, repeats, time-of-day buckets) and `track_feedback`, plus **"Don’t recommend"** in the track menu and **"Private session"** toggle in Settings (all 32 locales).
- **`DiversityEngine` v1:** canonical clone deduplication (`Ao Vivo`, `Acústico`, `Remaster`, `part.`, `Karaoke`, `Slowed`), 4-track artist cooldown, disliked/early-skipped filtering, and 2-track *Frozen Horizon* in `Autoplay`.
- **External Play/Pause Sync & Regional Catalog (`gl`):** `Media3Transport` syncs notification/headset/Android Auto play/pause via `onPlayWhenReadyChanged`, and catalog region applies directly to YouTube Music requests.

### Quality, Performance & Cleanup
- **Zero Lint Errors (`lintDebug` = 0):** resolved all 9 pre-existing lint errors (Android Auto `MEDIA_PLAY_FROM_SEARCH`, `BuildConfig.DEBUG` log guards, and 100% translation coverage across all 32 locales).
- **Performance & Dead Code Removal:** removed 1,250+ lines of dead video-mode & pre-Mistura code, fixed `AudioEffectsController` and `PlaybackServiceBridge` release leaks, throttled download progress updates to 120 ms, and hoisted `StateFlow` collectors out of `LazyColumn` items.

## [v1.0.0-beta.4] — 2026-12-10

- Retry automatic queue suggestions when the first response yields no playable additions.
- Filter repeat recommendations in radio and autoplay while keeping distinct live and acoustic editions and manually queued entries.
- Show a YouTube Premium label beneath the Home greeting when the subscription is confirmed.
- Put full album descriptions below the track list and refine artist and collection controls.
- Update the APK download, Google sign-in instructions, and screenshots in the README.

## [v1.0.0-beta.2] — 2026-12-10

### Performance
- **Instant InnerTube Cold Start (~995 ms faster):** removed the blocking `GET https://music.youtube.com` HTML bootstrap (`ensureBootstrap()`) on startup. `InnerTubeClient` now fires its first HTTP/2 `POST` immediately using dynamic UTC `clientVersion` and captures `visitorData` from `responseContext.visitorData`, falling back to HTML bootstrap lazily only on HTTP 400.

### Versioning
- Adopted strict **Semantic Versioning (`MAJOR.MINOR.PATCH-prerelease`)** starting with `1.0.0-beta.2`.

## [v1.0-beta] — 2026-12-09

### Design & Visual Craft
- **Zero Colored Focus-Ring Borders:** stripped all `1.5dp` colored active borders and tinted accent outlines across Home shelves, AI Discovery, Editorial Feature, Station cards, Wave strip, Search top results, and Podcasts — replaced with calm neutral hairlines so dynamic artwork colors never clash.
- **Cleaner Surfaces & Zero Redundancy:**
  - Moved *"Remove from playlist"* inside `TrackMenu` (removing the exposed destructive `X` button next to `⋮` in local playlists).
  - Removed duplicate artist label overlay on `SpotifyStationCard` so full-bleed artwork breathes cleanly.
  - Replaced the bordered `"OFFLINE"` text pill in Playlists/Search/Podcasts with a quiet `16dp` `DownloadDone` glyph matching Album rows.
  - Excluded featured `topSong` from repeating as item #1 in Search results, removed decorative non-state dots in `StudioScreenHeader`, and made Community cards elastic (`heightIn(min = 74.dp)`).

### Motion & Gesture Engineering
- **Interruptible, Velocity-Aware Horizontal Swipes:** upgraded MiniPlayer and Player artwork track-skip swipes with `VelocityTracker` (fast flicks skip immediately) and cancellable settle `Job`s on `onDragStart`.
- **Silky `AdaptiveCollapsingHeader`:** eliminated per-pixel text relayout and the 85% alignment snap jump with a smooth Apple Music–style `graphicsLayer` crossfade between hero title and docked toolbar title.
- **Unified `MotionSystem.easeOut` & `tweenSpec()`:** strong ease-out curve (`CubicBezierEasing(0.23f, 1f, 0.32f, 1f)`) with automatic `reducedMotion()` compliance across `MiniPlayer`, `Player`, and `TrackSurface`.

## [v0.9-alpha] — 2026-12-09

### Security Hardening
- **Explicit `INTERNET` Permission in Main Manifest:** moved `android.permission.INTERNET` to `app/src/main/AndroidManifest.xml` so release builds never rely on transitive library manifests.
- **Strict `UpdateChecker` URL & Body Validation:** disabled redirects, capped response reads to 256 KB, and strictly validated `html_url` against `https://github.com/felipecastro009/wave/releases*`.
- **Internal Widget Action Receiver:** moved `ACTION_TOGGLE` / `ACTION_NEXT` / `ACTION_PREV` out of exported `WaveAppWidgetProvider` into a non-exported `WaveWidgetActionReceiver` (`android:exported="false"`).
- **Hardened `OfflineDownloadManager` & `SpotifyPlaylistImporter`:** enforced `googlevideo.com` host allowlist, `followSslRedirects(false)`, 250 MB download cap, manifest filename validation + canonical-path checks, `.part` temp cleanup in `finally` and `init`, debug-gated logs, and 2 MB cap + `open.spotify.com` host verification on Spotify imports.
- **Synchronized AndroidKeyStore & Safer Android Auto:** `@Synchronized` read/write/clear + `.tmp` cleanup in `KeystoreSessionStore` and `GeminiKeyStore`, and stopped `WavePlaybackService.onAddMediaItems` from passing raw caller-supplied `MediaItem` URIs directly to ExoPlayer.

### Design, Typography, Accessibility & i18n
- **Redesigned "Voltar a ouvir" (Direction DJ):** clean `Neutral.container` surface with hairline border, crisp `64dp` square artwork (no murky gradient over cover art), elastic `heightIn(min = 84.dp)` for 1.3× font scale, and ≥ 4.5:1 contrast across Light and Dark themes.
- **Better Autoplay ∞ Placement:** moved out of the crowded Queue TopBar into a dedicated contextual card with toggle switch right below *"Up Next"*.
- **Accessibility & Typography:** raised touch targets to `48dp` (Home avatar, Hero play, Fullscreen exit pill + removed duplicate TalkBack label), darkened Light Station green top (`#1B6B56`) for WCAG AA, replaced 33 straight apostrophes (`\'`) in FR/IT strings with typographic `’`, added `tnum` to live Spotify progress, removed hardcoded Portuguese words from Home recap subtitles, and added friendly empty-playlist copy across all 7 locales.

### Motion, Performance & Bug Fixes
- **Fixed Search Backspace Bug:** switched parallel YTM search to `supervisorScope`, bumped debounce to `280ms`, initialized `ytmLoading` accurately, and prevented empty/cancelled searches from poisoning `searchCache`.
- **Zero-Jank Podcasts & Battery Savings:** hoisted `downloaded` / `downloadingProgress` `StateFlow` collectors out of `itemsIndexed` (with O(1) `associateBy` progress lookup), paused occluded `ExpressiveProgress` wave when Queue or Fullscreen Video covers the Player, added stable track-scoped keys to `LyricsScreen`, added `reducedMotion()` guards on `Cover`/`PlaybackArtwork`/`save-morph`, and added `imePadding()` + `verticalScroll()` to `SpotifyImportSheet` and `AddToPlaylistDialog`.

## [v0.8-alpha] — 2026-12-09

### Added
- **Two-Way YouTube Music Account Sync:**
  - Liking/unliking songs syncs directly to YouTube Music (`like/like`, `like/removelike`), and your real YouTube Music Liked Songs (`FEmusic_liked_videos`) now load automatically in **Library → Favorites**.
  - Following/unfollowing artists syncs subscriptions (`subscription/subscribe`, `subscription/unsubscribe`).
  - **Spotify Importer → YouTube Music:** optional toggle *"Also save to my YouTube Music account"* (`playlist/create`) when signed in.
- **Infinite Autoplay ∞ + Official YTM Lyrics Fallback:**
  - New **Autoplay ∞** toggle in the Queue header: when the last track in the queue starts playing (with Repeat Off), Wave automatically enqueues YouTube Music's official *Up Next* radio recommendations so music never stops.
  - `LyricsScreen` now falls back to official YouTube Music lyrics (`MPLYt_*` via `next` + `browse`) whenever LRCLIB has no match.
- **Live Search Autocomplete:** real-time suggestions via `music/get_search_suggestions` as you type in **Search**.

### Changed & Fixed (InnerTube / VisionOS Protocol Audit)
- **Dynamic Mixes/Radios (`RD*`):** routed non-`RDCLAK` `RD*` playlists to `next(playlistId)` instead of `browse("VLRD...")`.
- **Liked Songs (`LM`) & Episodes for Later (`SE`):** supported via `VLLM`/`VLSE` in InnerTube instead of falling back to anonymous NewPipe.
- **Faster Parallelism & Cancellation Hygiene:** parallelized `themeFeed()` and `curatedRecommendations()`, stopped `runCatching` from swallowing `CancellationException` into wasted NewPipe fallbacks, and enabled authenticated personalized `search()`.
- **Bootstrap & Context Hardening:** added `Cookie: SOCS=CAI` to `ensureBootstrap()`, dynamic UTC fallback `clientVersion`, request-scoped HTTP 400 visitor retry (fixing sticky `plainContext`), and thread-safe locale-aware `VisionOsClient` with anonymous fallback.

## [v0.7-alpha] — 2026-12-09

### Added
- **Infinite Scroll & Auto-Batching Pagination:** playlists, albums, podcast shows, search results, and artist discographies now load automatically as you scroll (zero manual *"Load more"* buttons), with YouTube Music playlists chaining continuations to deliver **25–30+ tracks per batch**.
- **Search Playlists in "All" Tab:** searching under the default *All* filter now fetches matching YouTube Music playlists in parallel with songs, albums, and artists.

### Changed
- **Zero-Flash Back Navigation:** cached Search results (LRU per query), Home feed, account history, and moods/genres in `MusicModel` so returning from any item is instantaneous, plus a 5-minute TTL on `RESUMED` Home refreshes.
- **Complete Track Overflow Menu Everywhere:** *Open Album*, *View Artist*, and *Download / Remove Download* are now consistently available across local playlists, remote playlists, albums, mixes, stations, genres, and podcasts.
- **Unified Play/Pause & Live `OFFLINE` Badges:** synced active Play/Pause state and row tap-to-pause across Mixes, Stations, Genres, Podcasts, and Track Details, wired real `OFFLINE` pills and determinate download progress rings across all screens, and raised Artist popular songs display from 10 → 25.

### Fixed
- **Hero Artwork Flash:** `RemotePlaylistScreen` now renders cached cover art (`paletteRecord?.artworkUrl`) immediately while the track list loads, preserving smooth shared-element transitions.
- **Synced Lyrics Drift:** `LyricsScreen` now uses `model.realDurationSeconds` instead of a hardcoded 180s fallback when track metadata omits duration.
- **Active Track Highlight:** switched Search and Library active-track checks from full `Track` equality to `track.id` matching.

## [v0.6-alpha] — 2026-12-09

### Added
- **Spotify Public Playlist Importer (`SpotifyPlaylistImporter`):** paste any public Spotify playlist link in **Library → Import from Spotify** to match tracks on YouTube Music and save them directly as a local playlist — zero Spotify API keys or OAuth required.
- **Batch Offline Downloads & Offline-Only Mode:** download entire albums and playlists with a single tap from the editorial action bar (with live progress ring and `OFFLINE` track pills), plus a new **Settings → Offline mode** switch that restricts playback strictly to local files.
- **Audio Crossfade (`TransportPlaybackEngine`):** configurable smooth volume crossfade (`Off` / `3 s` / `5 s` / `8 s`) between consecutive tracks in **Settings → Playback & Audio**.
- **Browsable Android Auto Library (`WavePlaybackService`):** upgraded to `MediaLibraryService` exposing browsable *Favorites*, *Recent*, and *Downloads* folders on Android Auto head units.

### Changed
- **Premium Visual Finish (Design Engineering Pass):**
  - Unified `WaveChip` (`38dp` pill with high-contrast active state and tactile press) across Home, Podcasts, Library, and Settings.
  - Redesigned `SpotifyStationCard` to `152×152dp` full-bleed artwork with frosted `R1 · RÁDIO` badge.
  - Upgraded Album, Playlist, and Artist screens with deeper tonal backdrop washes, `-0.025em` editorial display tracking, frosted back button, hairline track cards, and `OFFLINE` monospace badges.
  - Replaced oversized empty card in Podcasts *Popular Shows*, removed duplicate Settings subtitles, themed Material 3 `Switch` controls, upgraded Bottom Nav to `Icons.Outlined`/`Icons.Rounded`, raised floating nav veil to `0.94f`, and fixed Portuguese `"0 faixas"` plural.
- **Motion Discipline (`emilkowalski/skills`):** instant sibling tab switches (`EnterTransition.None`), asymmetric `--ease-out` screen transitions (`240ms` enter / `180–190ms` exit), and removed the 14s infinite breathing halo loop in the Player.
- **100% Localization Parity (7 languages):** all new strings translated across EN, PT-BR, PT-PT, ES, FR, DE, and IT.

### Fixed
- **R8 Release Update Checker:** replaced `kotlinx.serialization` private DTO in `UpdateChecker` with R8-safe `org.json.JSONArray` and added ProGuard `@Serializable` keep rule.
- **Google Account Label:** removed `(debug)` suffix from `ytm_account` across all 7 languages.

## [v0.5-alpha] — 2026-12-09

### Added
- **Live Audio Quality Badge in Player:** sleek Direction DJ monospace pill (`OPUS` / `AAC` / `OFFLINE · M4A`) centered between the timestamps below the wavy progress bar.
- **Advanced Audio Controls (`AudioEffectsController`):**
  - **Audio quality selector** (*High* / *Normal* / *Data saver*) applied directly to stream extraction.
  - **Native Equalizer presets** (*Off*, *Studio*, *Bass*, *Vocal*, *Acoustic*) via Android `Equalizer`.
  - **Skip Silence** (native ExoPlayer) and **Volume Normalization** (`LoudnessEnhancer`).
- **Direction DJ Home Screen Widget (`WaveAppWidgetProvider`):** adaptive light/dark 4×1 player widget with Previous / Play-Pause / Next controls.
- **Android Auto Support:** registered `automotive_app_desc.xml`, `MediaBrowserService`, and `MEDIA_PLAY_FROM_SEARCH` over `WavePlaybackService`.
- **Real Hardware Screenshots in `README.md`** (Home, Player, Search).

## [v0.4-alpha] — 2026-12-09

### Added
- **Real Offline Downloads (`OfflineDownloadManager`):** tracks now download atomically to local on-device storage (`filesDir/audio/`), play offline-first with zero network usage, appear in **Library → Downloads**, and show total disk usage with one-tap clear in **Settings → Playback & Audio**.
- **R8-Optimized Release Build (`proguard-rules.pro`):** enabled R8 code minification, resource shrinking, and ART profile optimization — shrinking the APK from **30 MB → 5.9 MB** and boosting Jetpack Compose scroll/animation smoothness.
- **GitHub Releases Update Checker (`UpdateChecker`):** new **Settings → About → Check for updates** row that checks GitHub Releases for newer versions and links directly to the release page.

### Changed
- **Fluid Navigation Grammar (`MainActivity.kt`):** eliminated the `AppScaffold` inset jump when opening Settings, added smooth `AnimatedVisibility` slide on the floating bottom bar/mini-player, and refined sibling tab transitions.
- **100% Localization Parity (7 languages):** `334/334` strings + `2/2` plurals + `7/7` login strings across EN, PT-BR, PT-PT, ES, FR, DE, and IT.

## [v0.3-alpha] — 2026-12-09

### Added
- **Player Cover Style (`Studio` | `Immersive`):** new selector in **Settings → Appearance** letting you pick between the centered framed Studio cover (default) and an edge-to-edge full-bleed Immersive cover melting into the dominant surface color, with top contrast scrim and clean handoff to `16:9` video mode.
- **Gemini API Info Tooltip:** added an interactive `(i)` button in **Settings → Advanced & AI** explaining what the optional Gemini API key currently unlocks (live lyric translation, Home discovery, podcast summaries, and AI-assisted search).

### Changed
- **Cleaner Screen Eyebrows:** removed repetitive `· STUDIO` suffixes from Podcasts, Search, Library, and Welcome headers across all 7 languages (`325/325` strings at 100% parity).

## [v0.2-alpha] — 2026-12-09

### Added
- **First-run Welcome & Setup (`OnboardingScreen`):** 3-step Direction DJ onboarding introducing Wave, live-preview theme switching, instant language selection, and optional Google / YouTube Music sign-in (also replayable from **Settings → About → Welcome guide**).
- **Animated Launch Entrance:** native Android 12+ splash matched to the Direction DJ palette (`#ECEADF` light / `#111013` dark) handing off into a tactile Wave mark pulse animation with concentric acoustic rings.
- **Smart Home Shelf Fallbacks:** *Fora do óbvio*, *Vídeos de Música*, *Descobertas diárias*, and *Lançamentos* now gracefully fall back to curated InnerTube data so enabled modules stay populated even without a Gemini key or when YouTube Music’s first home page omits a shelf.

### Changed
- **100% Localization Parity across all 7 languages:** completed 151 missing strings and 1 plural in European Portuguese (`pt-PT`) and localized all studio headers and onboarding screens (`320/320` strings + `2/2` plurals + `7/7` login strings in EN, PT-BR, PT-PT, ES, FR, DE, IT).
- **Stable Radio Station Order (`R1`–`R6`):** playing any station no longer reshuffles it to position `R1`.
- **Aligned Releases Row:** equalized *Lançamentos* album cards to `142dp` so baselines align cleanly across the row.

## [v0.1-alpha] — 2026-12-09

### Added
- First public alpha release of **Wave** for Android (`minSdk 26`).
- **Direction DJ Visual System** and **Wave mark** adaptive/monochrome app icon.
- YouTube Music playback via Media3 `ExoPlayer` + `MediaSessionService`, synchronized `16:9` music video mode (with fullscreen), and optional YouTube Music account sync.
- Modular Home with drag/toggle shelf customization, dynamic artwork-tinted Now Playing with depth push-back Queue, synchronized Lyrics (plus optional bring-your-own-key Gemini translation), Podcasts tab, and Room-backed local playlists.
