# stratus-app

The Stratus app: one Kotlin Multiplatform codebase for iOS and Android, whose
first job is backing up the camera roll.

Stratus is a self-hosted personal cloud that speaks protocols your existing apps
already understand, rather than shipping its own API. This app is held to the
same rule: it talks **standard WebDAV**, so it works against any WebDAV server —
Stratus, Nextcloud, a box running rclone serve — and it never calls anything
private to Stratus.

> **Early.** You can sign in to a server, walk its files, upload files into
> it by hand, choose which folders are backed up and watch what the backup is
> doing. On Android it runs in the
> background. **On iOS it now backs up too**: the camera roll goes out through a
> background transfer that the system finishes while the app is closed, and
> which has never been run by anybody on a real phone — see
> [#117](https://github.com/stratus-private-cloud/stratus-app/issues/117). The sections below
> describe what it is meant to be; this warning shrinks as that stops being
> aspirational.

## Trying it

The sign-in screen has **Try the demo**, which fills in the public Stratus demo
(`stratus-demo.dropdatabase.es`, `demo` / `stratus-private-cloud`). It is open
to anybody and emptied every hour, so it is for looking around and never for a
backup. Nothing is backed up until folders are chosen, so signing in to it
sends nothing.

## Why it exists

Automatic camera-roll backup is the thinnest part of Stratus, and on Android it
is already solved by somebody else: FolderSync points the camera folder at a
WebDAV target and does the job. The real gap is iOS, where there is nothing free
worth recommending — and iOS is also where the operating system fights hardest,
which is most of the work here.

## How it uploads

Plain WebDAV `PUT` has no way to resume. A four-gigabyte video on a flaky mobile
connection restarts from zero, forever, and no amount of retry logic fixes it.
So the app negotiates rather than assuming:

| Server | Transport | What you get |
|---|---|---|
| Any WebDAV server | `PUT` | photos and small videos, restart on failure |
| One that advertises [tus](https://tus.io) | `POST` + `PATCH` at an offset | large videos survive a dropped connection |

Baseline first, upgrade when offered: one `OPTIONS` at the start of each backup
pass decides which of the two runs, and a server that answers it with anything
else gets `PUT`. That keeps "works with any WebDAV server" true without giving up
resumable uploads where the server can do them.

## Uploading by hand

**Upload**, in the bar of the folder you are looking at, opens the system's
picker; what you pick lands in that folder under its own name, with backup on
or off. It goes through the same queue as the camera roll — the same
negotiation, so a large file resumes where the server offers tus, and the same
retries — and goes before it. On Android it carries on with the app closed; on
iOS the picked file is copied into the app first and leaves through the same
background transfer a backup does.

**A name that is taken is not replaced**: the file lands beside it as
`scan (2).pdf`, then `(3)`, which is how Stratus's own import folder numbers.
Over `PUT` the server is asked not to replace (`If-None-Match: *`); over tus,
which has no such header, the folder is asked first. Once an upload has a name
it keeps it, so a resumed one never moves.

It is shown where it is going and not on the backup screen: a row in the
folder, `Uploading… 40 %`, that becomes the file when it is there. The backup's
own count is the camera roll's alone. A file the server refuses for good stays
as a row saying why, until you take it away with its ×. On a Stratus it is
offered in Files and not in Photos, Music or Videos, which the server makes
itself and nothing can be put into.

## Sharing to Stratus

**Stratus is in the system's share sheet**: share photographs, a PDF, any file
from another app and it is uploaded, the way the web UI's share target does it
on a Stratus. Nothing is asked: it lands in `shared/<year>/<month>/` beside the
backup's folder — `files/shared/` on a Stratus, the same folder the web writes
to — the month made on the way. A taken name lands beside it as `(2)`, and a
share that brought no name is called after the moment it arrived,
`2026-11-22 18-04-31.jpg`. Text and links are not files and are refused.

On Android a line says where it went and it is sent at once, with the app
closed. **On iOS it is sent the next time Stratus opens**, or on its next
background pass: the share sheet runs in a process of its own that can only
leave the file for the app, and the App Group that carries it needs a signed
build, so none of it has run on a phone yet.

**On Android 11 and later the sheet also offers your recent folders**: the last
four you put something into by hand, by Upload or through one of these, appear
in the row of suggestions at the top of the sheet, as a chat app's recent
conversations do, and a share sent there lands in that folder instead. Android
decides how many suggestions it shows and in what order, mixed with every other
app's. They are on the icon's long-press menu too, after Files, Photos, Music
and Videos. Signing out withdraws them.

## Languages

English and Spanish. The app follows the phone: the first of its languages the
app speaks, and English where it speaks none of them. Both systems also offer
the choice for this app alone, under the app's own entry in Settings. There is
no switch inside the app.

What stays in English whatever the phone says: what a server answers in its
own words, the backup log, and the names of the folders a backup and a share
make.

## Platform reality

Worth knowing before judging the app for it:

- **iOS backup is opportunistic, never immediate.** iOS does not allow a
  long-running background upload loop. Transfers are handed to the system, which
  paces them — in practice while charging, on wifi, often overnight. This is the
  platform, not the app.
- **Android needs to survive the manufacturer.** Scheduled work plus a
  foreground service is the reliable shape; battery managers on some OEMs will
  still interfere.
- **A new Android phone starts signed out.** The app keeps itself out of
  Android's backup and out of a phone-to-phone transfer, so nothing it knew
  arrives on the new one. Sign in again and it reads the server to learn what
  is already there, rather than uploading the camera roll a second time.
- **Originals are uploaded as they are**, including HEIC and Live Photos. A
  backup that transcodes is not a backup. On Android that includes **where a
  photograph was taken**: Android strips the location from every photograph it
  hands an app unless the app holds "access media location", which it grants
  without asking once the photos are allowed. Versions before this one sent
  the camera roll without it, and what they sent stays that way.
- **It takes the phone's colours.** Light or dark follows the system setting,
  and on Android 12 and up the palette is the one Android derives from your
  wallpaper. Older Androids and iOS get Stratus's own.
- **Wifi only, until you say otherwise.** A camera roll is the one thing on a
  phone big enough to matter on a data plan, so "only back up on wifi" is on
  when you sign in; the switch is under **Settings → Backup**, beside the same
  screen that says whether the backup is working. It parks the sending and not
  the looking: a pass on mobile data still finds new photographs and queues
  them, and the backup screen says how much is waiting for wifi rather than
  going quiet. Turning it off starts a pass there and then instead of waiting
  for the next window.
- **On Android the backup is also a Quick Settings tile.** Add **Stratus
  backup** by editing the notification shade's tiles: it is on while the
  backup is set up, says what the backup strip says, and tapping it starts a
  pass rather than turning anything off -- or opens the app, where what needs
  you can be read, when there is no server, no photo access or files that will
  not upload, which are also when it shows off.
- **And a home screen widget.** It shows the backup's state over a photograph
  from an earlier year: one taken on this day if there is one, otherwise one
  from this month. Tapping it opens the app. The photograph comes from a
  Stratus's `photos/` timeline and its thumbnail, fetched once a day. Any
  other server gets the state alone, and so does a library with nothing from
  this month in the last ten years.
- **A screen saver of the library**, on Android: choose *Stratus photographs*
  in the system's screen saver settings and a phone or tablet on its charger
  shows the newest 200 photographs of a Stratus's timeline in a shuffled order,
  ten seconds each, with the date each was taken. What it shows is the
  server's picture of each, at the screen's width. Against any other server
  there is no timeline, and it says so.
- **A backup only ever adds.** Deleting a photograph on the phone does not
  delete it on the server, and deleting a file on the server does not delete it
  on the phone — the only way to remove one from the phone is the next point,
and only when you ask. A file you
  delete on the server also stays deleted: the next pass will not put it back.
  The one exception is reinstalling the app, which throws away what it knew; it
  then asks the server what it already holds rather than re-uploading
  everything, but anything deleted before that comes back once. **Check
  everything again**, on the Backup screen, does the same on purpose: it
  forgets what was decided, compares the whole library with the server and
  sends whatever is missing there — the way back for a photograph deleted on
  the server by mistake, and it asks first, since that includes the ones
  deleted on purpose.
- **Free up space, on Android 11 and later, when you ask.** The Backup screen
  checks which photographs and videos the server holds right now, byte for
  byte: each is hashed on the phone and compared with the server's ETag, which
  a Stratus makes a SHA-256 of what it stored. Those, and only those, can be
  moved to the phone's trash, where they stay for 30 days, after Android asks
  you. Nothing goes automatically, and nothing is deleted on the server. A
  server whose ETag is not a SHA-256 cannot prove it holds a file, so against
  one nothing is offered. Hashing a large library takes a while.
- **A certificate nothing vouches for is a question, on both platforms.** Most
  self-hosted servers present one, so the app shows you its fingerprint and
  asks — once, for that address. What it will not do is accept it quietly:
  the system's own validation runs first and unchanged, and only what it
  refused is compared against what you vouched for.

## In Files, and in every picker

On both platforms the library is a **storage location**: it appears in the
sidebar of the Files app and in every picker, beside Drive and whatever else
is installed. One entry per server you have signed in to. From there any app
can open a file out of Stratus, save one into it, and make, rename and delete
folders — without knowing that Stratus exists.

On Android a film opens by the part you watch rather than by downloading it
first: reads go out as HTTP ranges, and a run of them shares one request. iOS
materialises a file whole, which is what its File Provider asks for.

**It is not a mount.** Nothing appears under `/storage`, and an app that
insists on a real file path will not see any of this. What is promised is the
apps that use the system picker, which is most of them. Neither side
synchronises: there is no local copy of the tree, no offline editing and no
conflict resolution — they read when they are asked.

Nothing is asked of the server that WebDAV does not already answer, so it works
against any WebDAV server. The one Stratus-specific touch is the picture beside
an image or a video, which comes from the server's own thumbnail; anywhere else
the picker draws its usual icon. Those are asked for four at a time, and a
server that says it is busy is left alone for as long as it asked rather than
being sent a request per row — so a folder on a small server fills in over a
few seconds, and scrolling back to a row is what asks again.

## Building

No JDK, Gradle or Android SDK on your machine — only Docker, or a rootless
Podman standing in for it.

```sh
make doctor     # can this machine run it?
make toolchain  # build the toolchain image
make gradle ARGS=build
make test       # shared tests, native and fast
make conformance # the same client against a real stratus-backend
make e2e        # the whole app on an emulator, against a real stratus-backend
```

`make test` is the loop you live in. It runs `core`'s JVM tests in a plain JDK
image with no Android SDK, which means no emulation on an ARM machine: about 25
seconds against five minutes through the full toolchain. Reach for
`make gradle` when you need an actual Android artifact.

`make device-test` is the exception to how little this costs. Its system image
is too large to live in the toolchain image, so it is downloaded on first use
and kept under `.cache/` — about eight gigabytes of it, which `make clean`
discards along with everything else.

`make e2e` drives the whole app through its screens on that same emulator,
against a backend container the script starts and stops: signing in, browsing,
renaming and deleting, signing out, the permission dialogs, a backup
reaching the server, and the server going away mid-way — switched off, wedged,
cut halfway through an upload or a download, or the phone losing its network.
It needs KVM and an x86_64 host, so on an ARM machine it runs in CI only.

Three modules: `core` holds the protocol layer and its tests, `ui` holds the
Compose Multiplatform interface and produces the framework Xcode will embed, and
`androidApp` is the Android application. The shared tests run on `core`'s JVM
target, which ships nowhere and exists only so they are fast.

Two caveats `make doctor` will tell you about, and both are about the
architecture rather than about anything you can install.

The **Android SDK is published for x86_64 only**, so on an ARM machine the
toolchain image runs under emulation and needs binfmt registered once. And
**Kotlin/Native does not support `linux-aarch64` as a host at all**, so there the
iOS source sets are skipped rather than compiled and nothing checks them until
CI. On an x86_64 Linux machine both stop being true, and `make test` covers the
iOS sources too. Only *linking* an Apple binary needs macOS, which is why CI has
a job on a macOS runner.

If your machine is ARM, `.devcontainer/` describes a GitHub Codespace that is
not: opening one gives an x86_64 box with Docker, where both caveats disappear
and `make doctor` says so on first login.

### Podman in place of Docker

Every toolchain command here is a `docker run`, and Podman answers the same API,
so pointing the CLI at its socket is most of the work:

```sh
systemctl --user enable --now podman.socket
docker context create podman \
    --docker host=unix://$XDG_RUNTIME_DIR/podman/podman.sock
docker context use podman
```

The rest belongs in a `.env` beside the `Makefile`, which is read before any
default here and is not committed:

```
UID = 0
GID = 0
DOCKER_BUILD = podman build
```

`UID` and `GID` are `0` because rootless Podman maps container root to *your*
uid on the host — so asking for `0` inside the container is what leaves files
owned by you outside it, which is the whole reason the `Makefile` passes `-u` at
all. `DOCKER_BUILD` is there because Docker's CLI now routes `docker build` to
buildx, whose default driver leaves the result in a build cache that nothing
afterwards runs.

One check on the host is worth making before any of it:

```sh
podman unshare cat /proc/self/uid_map
```

A single line ending in `1` means your user has no subuid ranges — `/etc/subuid`
and `/etc/subgid` are empty — and the namespace is exactly one uid wide. Most
images then refuse to unpack at all, with `potentially insufficient UIDs or GIDs
available in user namespace`. Either add the ranges, which needs root once:

```sh
echo "$USER:100000:65536" | sudo tee /etc/subuid /etc/subgid
podman system migrate
```

or, where that is not yours to do, tell the storage driver to ignore the chowns
it cannot perform, in `~/.config/containers/storage.conf`:

```toml
[storage.options.overlay]
ignore_chown_errors = "true"
```

Every target works either way, and the `.env` above is the same in both.

## Searching

A magnifying glass in the bar finds a file or a folder by a **word of its
name**, anywhere on the server. It is standard WebDAV -- `SEARCH`, RFC 5323 --
so it needs nothing of the server that is ours, and the app asks the server
whether it has the method before offering the button at all. Almost no WebDAV
server does; Stratus does, so against anything else the glass is simply not
there.

Inside a folder it offers that folder as well as the whole server, and the
whole server is what it starts on. The folder is a scope the server honours
rather than a filter applied here, so what comes back is already about the
folder. A server that has `SEARCH` and refuses a narrower scope -- which
RFC 5323 allows -- is reported as the refusal it is, rather than quietly
answered with the whole library.

Three things it will not do, and each is the protocol or the index rather than
the app being shy. **Whole words only**: "holi" does not find "holiday". **The
name, not the contents**: a word inside a document finds nothing, because no
Stratus keeps an index of what is inside a file. And **there is no second
page** -- a search that found more than it will give says so, and the way to
the rest is a narrower word.

## Where the browser opens

On a Stratus signed in at its origin, the app is split the way the web UI is:
a bar at the bottom moves between Files, Photos, Music and Videos, each a
browser that stays inside its own collection, and Trash is in the settings
menu beside Backup and Server. On Android the same four are on the app icon's
long press, as the web app's are. In Files a photograph or a video has its
picture beside its name, the server's own thumbnail. Music draws an artist's
albums as a grid of covers, and **Photos and Videos are each one scroll of thumbnails, newest first
under a heading per month**, as the web's gallery is, rather than folders of
years and months to walk; older months load as you reach them, one listing
each, and a row of years above the scroll starts it at any of them, so 2015
is a tap and not every month since. Within a month they are in the web's order, newest first by when the
camera says they were taken, or by when the file arrived without that. A video's
tile says how long it is, where the server is a Stratus that has read it. **Where the server has
grouped the faces in them into people, Photos begins with a few of their faces
and the word People**: a face opens that person's photographs and the rest of
the row opens everybody, each drawn by the face the server picked, `?cover` on
their folder. Naming and merging people is the web's. It knows it is a
Stratus by the `Stratus-Version` header of one `OPTIONS`, or `Server: Stratus/…`
where no proxy has rewritten it.

Signed in at any other address, or against any other server, there is one
browser and it opens where it was pointed.

In Files -- and anywhere on another server -- the bar makes a folder where
you are, and a row's menu moves or copies it to another: a dialog walks the
tree to the folder meant. Several selected go together from the bar's three
dots. Nothing is ever replaced: a name already taken there lands beside it as
`(2)`. These are `MKCOL`, `MOVE` and `COPY`, so they work against any server
that has them.

A folder is listed folders first and by name, and the button at the end of
its path orders it by name, size or date instead -- choosing the one in force
turns it round -- or narrows it to the names with some text in them. Both are
done on the phone over the listing it already has, so they work against any
server; the order stays as you walk and the filter is for the one folder.

Holding a row or a tile selects it, and tapping others adds them; the bar
then deletes the lot, asking once. Each is deleted on its own -- one `DELETE`
each, so on a Stratus each is a line of its own in the trash -- and one the
server refuses does not stop the rest. The bar's three dots download the
files selected, one after another, or send them together to another app;
folders among them are left out, since a folder has no bytes of its own.

A row's menu has Details: its type, size, date, ETag and path, which is what
the listing already knew -- and on a Stratus the half its indexer read, asked
for when the dialog opens: when a photograph was taken or a recording made,
its dimensions, the camera, how long it lasts and where it was -- the nearest
town, which the server names from a table of its own, and the coordinates,
with a button that opens them in the phone's maps app. Nothing about the place
is looked up from the phone; the coordinates leave it only for the maps app,
when that button is pressed. The photo viewer has the same Details behind ⓘ. **A tile
in Photos or Videos has its menu in the bar**: hold it, and while it is the
only one selected the bar's three dots are everything a row's menu has --
download, send, cast, share a link, Details. The indexer's half is Stratus's own properties
(stratus-backend#502); any other server answers without them and the dialog
is what the listing knew.

**The trash restores and destroys** (stratus-app#179), on a Stratus: each
deletion's menu puts it back where it was taken from -- beside it as
`(2)` when that name has been taken since, as the web's Restore does -- or
destroys it after asking. It is a `MOVE` and a `DELETE` on the server's own
trash collection, standard WebDAV, so it needs a server that has them
(stratus-backend#602). What is inside a deletion is opened or copied out, one
file at a time.

## Looking at photographs

Tapping a picture, in Photos or anywhere in Files, opens it full screen in the
app, and a swipe goes to the next one in the folder -- in Photos, across the
months loaded so far; pinch or double tap to
zoom. What it shows is **the original**, downloaded and decoded by the phone
itself -- HEIC included -- so it works against any WebDAV server and costs a
download per photograph rather than a thumbnail. Its menu still opens the file
in another app, downloads it, shares a link or deletes it -- after asking, and
then it shows the next one rather than closing. Two limits: a picture over
64 MB opens in another app instead, and TIFF and camera raw files always do,
because Android cannot read them.

## Playing music

In 🎵 Music, tapping a track plays the album from there to the end; anywhere
else, a track's menu has ▶️ Play, which plays the folder the same way. A bar
above the sections shows what is playing, with ⏮️ ⏯️ ⏭️ ⏹️, and it carries on
with the screen locked, answering the lock screen and a headset -- a media
session in a service of its own on Android, the system's audio session on iOS.

The player is given signed links, the same ones a television is, so it needs no
password and works against any server that understands them. Two limits: **on
iOS a certificate only this phone vouches for is refused**, because the system's
player fetches with the system's trust and not the app's, and plays are not
counted on the server yet.

**On Android the same library is in Android Auto, on a watch and in the
Assistant.**
- **Where it appears:** a car's screen and a watch browse it the way they
  browse any music app: the artists, their albums and the playlists. **On a
  Stratus only** -- what plays is a signed link, so any other server has no
  library there and the car says so.
- **What plays:** choosing a track plays its album from there, or its playlist
  if that is where it was chosen.
- **By voice:** "play *something* on Stratus" plays what the server's search
  finds by that word, on a server that has search.

Nothing has to be set up for any of it; the phone needs only to be signed in.

## Watching a film

In 🎬 Videos, tapping a recording plays it full screen; anywhere else, a film's
menu has ▶️ Play, and 👁️ Open still hands it to another app. MP4 and QuickTime
-- what a phone records -- are played as they are, which costs the server
nothing; anything else is the server's HLS, which copies the picture across and
re-encodes only what the phone could not decode. On Android a file that turns
out to hold a codec the phone lacks is retried as HLS. Android's player is the
app's own, iOS's is the system's, with AirPlay and picture in picture. Starting
a film pauses the music. **A film closed half way is offered from there** the
next time -- Continue, or From the start -- unless it was left in its first or
last half minute. Where each was left is kept on the phone, for the last two
hundred films, and signing out forgets it; another phone or the web does not
know. Not yet: subtitles, and playing a film with the screen off.

## Sharing

A file's or a folder's menu makes a link anybody can open without an
account -- a file, or a folder and what is under it -- for a day, a week, a
month, or until you change your password.

No endpoint is asked to make one: Stratus hands the key it signs share links
with to whoever signs in, as a WebDAV property of its root, so the app signs
its own. A Stratus too old to have that property, and any other WebDAV server,
answers no key -- so sharing, casting and playing in the app are not offered
there rather than producing a URL nobody can open.
Nothing is written down either, which is what the choice of lifetime is for.
There is no list of what you have shared, no withdrawing one link on its own,
and renaming a shared file breaks its link.

**Send the file** is the other way to share, and it works against any server:
the file is downloaded and handed to whatever takes one -- a chat, an email,
Nearby Share -- through Android's share sheet or iOS's. It is the file and not
a link, so the person at the other end needs nothing, and a large video is
downloaded to the phone before it can go anywhere. On Android 14 and later,
where the file could be shared as a link, the sheet also has **Copy link ·
1 week**, which puts a week's link to it on the clipboard.

## Calendars and contacts

The app does not sync them; it sets up what does. **Calendars and contacts**
under Server opens [DAVx5](https://www.davx5.com) on Android with the server,
the user and the password already filled in, or its store page when it is not
installed -- against any server DAVx5 can reach. On iOS an app cannot add a
CalDAV account, so on a Stratus the row opens the server's own page in Safari,
which hands out a profile the system installs; against any other server it is
not shown.

## Casting

From a photograph's or a video's menu, send it to a Chromecast. It uses Google's
default receiver, so there is nothing to register and nothing to pay: what the
television fetches is a signed link that needs no account.

It works from your folders and from Stratus's own collections -- `photos/`,
`videos/`, `music/` -- where each file says where it lives in your tree. From
the trash and the playlists it is not offered.

A photograph is sent as the server's rendering of it, which is how a HEIC from
an iPhone appears on a screen that cannot read one. A video is sent as the HLS
Stratus makes of it, which a Chromecast plays whatever the phone recorded --
an iPhone's HEVC included, where the server re-encodes. Against a server that
does not do HLS the file goes as it is, so H.264 plays and HEVC needs a 4K
Chromecast. Music goes as it is, and to a television that does not list its
format — Opus and FLAC, usually — as the MP3 or AAC Stratus transcodes it
into. And a server whose certificate you
accepted on the phone is one the television cannot check, so the app says so
before trying.

The Cast SDK is part of Google Play Services. On a phone without them the app is
the same app, without the Chromecasts in the list. It is also the one
proprietary thing the app links, so the `foss` build -- see **Two builds**
below -- is made without it and lists the DLNA screens alone.

**DLNA televisions and speakers are in the same list, on Android.** They are
found on the wifi with SSDP and handed the same signed link, and since a
renderer says what it plays, what it gets is the first of the HLS, the file
or the server's JPEG that it lists -- and one that lists none of them is said
to rather than sent something it would show as black. A track goes as it is.
This works on a phone without Play Services too. A renderer too old to open
an `https` link -- no TLS 1.2, or no trust in Let's Encrypt, which is anything
on Android before 7.1 -- is handed one on your wifi instead, and the phone
fetches it from the server and passes it along while it plays, with a
notification saying so. That address answers only the renderer it was given
to, and only while something is playing.

While something plays, the bar at the bottom of the browser pauses and resumes
it, seeks, and turns the screen's volume up and down -- on a Chromecast and a
renderer alike, where the renderer offers it. On iOS it is written and finds
nothing yet: looking for renderers is multicast, which needs an entitlement
Apple grants on request, and it waits on that.

## Crash reports

Off until you turn them on, under **Settings**. Then a crash sends the error and
which phone it happened on to [Sentry](https://sentry.io), a service that is not
your server. Never a photograph, a screenshot or a password, but an error can
name a server address or a file — and on one address it also carries the backup
log below, which is filenames by the hundred.

Where they go is set when the app is built, by `SENTRY_DSN` in its environment.
A build without it — a fork, a build on your own machine — has no reporting and
no switch offering it. CI reads it from the repository variable of the same
name, and with a `SENTRY_AUTH_TOKEN` secret it also uploads the iOS debug
symbols that turn a crash into Kotlin function names. Android needs none while
its builds are not minified, which they are not.

## Which build is this

The APK at `latest` is replaced on every push, so **Settings** ends with the
commit it was built from and that commit's date — tap the row and the commit is
on the clipboard, which is the only reason to put it on a screen at all.

The **commit's** date and not the build's: a rebuild of one commit produces the
same APK, and what the row answers is how old the code is. Both come from git
on the machine that builds — `scripts/buildstamp.sh`, which the Makefile reads
for every container it starts and CI's iOS job reads for itself — so a build
made outside a git tree says `dev` and `unknown` rather than inventing
something.

## The backup log

A pass writes a line per file — what it sent and how much is behind it — which
is what says whether a backup is making progress or sending the same
photographs every six hours. Nothing else answers that: the Backup screen
counts what is left and never names a file.

It comes out in two places on Android. In logcat as it happens, under a tag of
its own, so `adb logcat -s StratusBackup` is the whole filter. And as **one
Sentry event per pass**, carrying every line of that pass, which is the half
worth having: a backup is watched over days and the phone is plugged into
nothing for most of them. That half needs crash reports switched on, since
that is what starts Sentry at all; with them off, logcat is all there is. On
iOS there is only the Xcode console — `:core` cannot reach Sentry, for the
reason the section above gives.

**It is off unless the server is `stratus.dropdatabase.es`**, which is one
developer's own instance. The lines carry filenames out of a camera roll, and
that is a reasonable thing to point at your own server and not at somebody
else's. There is no setting: the address is a constant in `BackupLog`, and a
fork that wants the lines changes it.

## Getting it onto an Android phone

One address, which never changes and needs no account:

**https://github.com/stratus-private-cloud/stratus-app/releases/download/latest/stratus.apk**

It is the current state of `main`, rebuilt and replaced on every push. Open it on
the phone and install, or `adb install stratus.apk`.

Every CI run that is given the signing key, on a branch or not -- one for a
pull request from Dependabot or from a fork is not, and makes no APK -- also
attaches the APK to itself under
[Actions](https://github.com/stratus-private-cloud/stratus-app/actions) — useful for trying a
change before it lands, though GitHub serves artifacts as a zip and only to
somebody signed in.

The phone will ask whether you trust an app from outside the store. It will not
ask you to uninstall the last one: every build from this repository is signed
with the same key, kept as a repository secret, so updates install over each
other and keep your session and your cache. A build made anywhere else -- a
fork, or your own laptop -- is signed with a throwaway debug key instead and
will not install over ours.

That key is for sideloading and nothing else. Google Play gets a key of its
own; see below.

## Two builds

The Android app is built in two flavors (stratus-app#288). **`play`** is the
one at the address above and on Google Play. **`foss`** is the same app without
Google's Cast SDK -- the only proprietary dependency there is -- for F-Droid,
which builds from source and refuses one; it is not published anywhere yet.
What it loses is the Chromecasts in the casting list, and nothing else: DLNA
screens are found by code of the app's own.

    make gradle ARGS=":androidApp:assembleFossDebug"

What a store says about the app is in `fastlane/metadata/android/`, where
F-Droid reads it: the title, the two descriptions, the icon --
`scripts/appicon.py` draws it -- and a file of release notes per version code
under `changelogs/`, written in the commit that raises the version. English
only, and no screenshots yet.

The recipe F-Droid builds from is `fdroid/dev.stratus.app.yml`, kept here and
copied to `fdroiddata` when it changes. The **F-Droid** workflow runs
`fdroid build` on it in F-Droid's own buildserver image, whenever the recipe
changes and by hand; it builds the tag the recipe names, not the commit it
runs on. A release adds its version to the recipe's `Builds`. The recipe has
F-Droid's scanner delete the Cast module's build file, which names Google's
SDK and which `foss` never builds.

CI builds both on every run and fails if anything of Google's finds its way
into the `foss` one. The two carry the same application id, so a phone holds
one or the other.

## Google Play

The app is going on Google Play as a beta first: on the internal testing
track today, so testers get updates from the store instead of sideloading
(stratus-app#89), and next as an open beta anybody can join from the store
listing, which waits on the Console's declarations (stratus-app#202).

A Play build is made by hand: run the **Release** workflow from
[Actions](https://github.com/stratus-private-cloud/stratus-app/actions/workflows/release.yml).
It builds a release AAB, signs it with the upload key, attaches it to the run
and sends it to the testing track chosen when it is run -- internal, closed or
open -- internal by default (stratus-app#92, #204). Closed and open are
reviewed by Google, so a release there is live once the review passes rather
than at once, and the track has to have been set up in the Console first. Its release notes
are the version's file under `fastlane/metadata/android/en-US/changelogs/`,
the one F-Droid reads, so both stores say the same thing.

The version is in the source, `version.properties`, so that anybody building a
tag -- F-Droid, in time -- arrives at the one Play was sent. A release is four steps:

1. raise `versionCode` and `versionName` in `version.properties`;
2. write `changelogs/<versionCode>.txt`, 500 characters at most --
   `scripts/release-notes.sh <last tag>` drafts it from the commits since;
3. tag the commit that lands as `v<versionName>`;
4. run the workflow on that tag. It refuses a commit that is not that tag.

CI fails a commit whose version has no notes, or notes that do not fit. Play refuses a version code it has seen, so running it twice for
one version fails at the upload.

The upload key is a repository secret, `STRATUS_UPLOAD_KEYSTORE_BASE64`, with
its password in `STRATUS_UPLOAD_KEYSTORE_PASSWORD`. It is not the key users
see: Play signs what reaches phones with a key of its own, so a lost upload
key is a reset requested from Google.

The upload to Play uses a Google Cloud service account, whose JSON key is the
secret `PLAY_SERVICE_ACCOUNT_JSON`. It needs the Google Play Android Developer
API enabled in its project and, in Play Console → Users and permissions, the
right to release to testing tracks for this app and nothing more.

## What cannot be promised on Android

Background work that is not in the foreground is killed by the battery managers
some manufacturers ship, however correct it is. Xiaomi, Huawei, Oppo and Samsung
each do it differently, none of them ask, and no amount of care in the app
prevents it — a transfer runs as a foreground service with a notification, which
is the strongest thing an app is allowed to do, and on those phones it can still
be stopped.

And from Android 12 that service is refused to an app nobody has open, which is
most passes. A pass refused one runs without it, in the ten minutes Android
gives any job, and the next one carries on where it stopped -- a video too
long for ten minutes goes up ten minutes at a time. A pass runs every
six hours and also a minute after a new photograph or video appears, so the
notification shows mostly when the app is open or a pass was asked for.

That notification needs permission from Android 13, and the app asks for it the
first time backup is turned on — once. Refused, the backup still runs; it is just
not shown, and the Backup screen is the place to see it.

Where that happens the honest answer is to say so rather than to look as though
the backup is running, and the app being the only thing in a position to notice
is why that matters. If a backup stops overnight on one of those phones, the
setting to look for is the one their launcher calls autostart or battery
optimisation.

## Licence

MIT. See [LICENSE](LICENSE).

## Related

- Workspace and shared principles: https://github.com/stratus-private-cloud/stratus
- Server: https://github.com/stratus-private-cloud/stratus-backend
