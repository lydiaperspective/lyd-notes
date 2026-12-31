# LYD Notes

Self-hosted Markdown notes with a native Android client and a same-origin browser workspace.

## What's in the first milestone

- Android (Kotlin, Jetpack Compose / Material 3): server discovery, account setup, sign-in, note search, creation, editing, Markdown formatting toolbar, preview, deletion, explicit save/sync and refresh, home-screen note widgets and an optional quick-note notification.
- Browser workspace at `/webui`: first-administrator setup, sign-up, sign-in, search, note editing, Markdown shortcuts, basic preview, save/sync and refresh.
- Python 3.12 / SQLite API, packaged as a rootless Podman-compatible container. No database service required.

The first account is the administrator; subsequent accounts are regular users. All users, including administrators, can access only their own notes. The admin role is reserved for future server administration. Both clients use the same API and database.

## Start the server with Podman

On a host with Podman and the Compose provider installed, using a normal user with UID/GID 1000:

```sh
git clone https://github.com/lydiaperspective/lyd-notes.git
cd lyd-notes
mkdir -p data
cp .env.example .env
podman compose up -d --build
```

The default bind address is **127.0.0.1**, port **8080**. To connect directly from your Android device on the LAN, edit `.env` first:

```dotenv
LYD_BIND=0.0.0.0
LYD_PORT=8080
LYD_ALLOW_REGISTRATION=1
LYD_SECURE_COOKIE=0
```

Prefer binding to your actual trusted LAN interface IP instead of all interfaces where possible. Allow the selected TCP port in your host firewall only for your trusted network. The example uses a UID/GID 1000 bind mount and SELinux relabel; adjust user mapping and data permissions if your host account differs.

Open `http://SERVER-IP:8080/webui` in your browser. On an empty database, create the admin account immediately, before making the service reachable by other users. On Android, type `SERVER-IP:8080` (or the full HTTPS address), check the connection, then create the administrator or sign in. If one client has already created the admin, use the same credentials in the other.

**Security:** HTTP sends credentials and notes without transport encryption. Use it only on a trusted private network during setup. For remote access use a trusted HTTPS reverse proxy (or a private Tailscale HTTPS service), retain the loopback bind if the proxy is local, and set `LYD_SECURE_COOKIE=1` when the browser connects over HTTPS. Do not expose an uninitialized server to untrusted networks. The first person who completes setup becomes admin. Registration can be disabled with `LYD_ALLOW_REGISTRATION=0` after accounts are created; recreate the container to apply environment changes. There is no default password.

The SQLite database (including WAL / SHM files) is in `./data`. Stop the container before copying the entire directory for a consistent backup; keep the backup private. Deleting this directory resets the server and destroys your notes.

## Optional automatic server updates

For a rootless Podman host, the [automatic-update deployment guide](deploy/README.md)
provides a systemd Quadlet template using the tested GitHub Container Registry
image. Once configured, Podman checks for new server/WebUI images and replaces
the container while keeping your existing data directory and account settings.
The original Compose source-build deployment remains supported.

## Android builds

The app needs Android 8.0+ (API 26), uses Kotlin 2.0.21, AGP 8.7.3, Gradle 8.9, Java 17 and compile SDK 35. Open the `android/` directory in Android Studio or run with Gradle 8.9 installed:

```sh
cd android
gradle :app:testDebugUnitTest :app:assembleDebug
```

The debug APK is at `android/app/build/outputs/apk/debug/app-debug.apk`. GitHub Actions runs the Android build and server tests in parallel and publishes the debug APK as a workflow artifact. The debug APK uses the separate package `com.lyd.notes.debug` and is not a production-signed release.

## Obtainium / signed releases

Add this source URL in Obtainium:

```text
https://github.com/lydiaperspective/lyd-notes
```

Obtainium uses the public GitHub Releases, not the debug Actions artifact. Each release includes one universal APK, `lyd-notes-vMAJOR.MINOR.PATCH-universal.apk`, plus `SHA256SUMS.txt`. The release package is `com.lyd.notes`; the same **lyd-dev** signing key must be reused for every release so Android can install updates without uninstalling.

Go to **Settings → Secrets and variables → Actions** in this repository and add the existing LYD keystore credentials:

| Secret | Value |
| --- | --- |
| ANDROID_KEYSTORE_BASE64 | Base64 of your existing lyd-dev keystore file |
| ANDROID_KEYSTORE_PASSWORD | Existing keystore password |
| ANDROID_KEY_ALIAS | lyd-dev (also the default if this secret is omitted) |
| ANDROID_KEY_PASSWORD | Existing key password; optional when identical to the store password |

The alternate secret names used by LYD Slice (`ANDROID_SIGNING_KEYSTORE_BASE64`, `ANDROID_SIGNING_STORE_PASSWORD`, `ANDROID_SIGNING_KEY_ALIAS`, `ANDROID_SIGNING_KEY_PASSWORD`) are also supported. Do not create a replacement key, commit the keystore, or paste passwords into issues or chat. Repository secrets need to be configured per repo unless provided through an organization.

To publish, update `release-version.txt` on main, push a new stable tag (e.g. `v0.1.1`), or manually run the **Signed Android release (Obtainium)** workflow from main with a new version. Version codes are computed as major × 1,000,000 + minor × 1,000 + patch, so versions should always increase. The initial target is `v0.1.0`. CI tests/lint, signs the release, verifies its signature and publishes only after the Android and server jobs succeed. A failed or already-existing tag is never overwritten.

## Android quick access (v0.1.2)

- **Pin a note:** Save a note, then tap **Pin to home screen** in the editor. Confirm the launcher's widget request. Alternatively, long-press your home screen, open the widget picker, add **LYD Note**, and select any saved note. Add multiple widgets to display different notes.
- A normal note widget shows a title and a plain-text Markdown excerpt. If the note contains Markdown checklists such as `- [ ] Milk` and `- [x] Bread`, the widget instead displays a scrollable, interactive checklist (up to 100 tasks). Tap a row to check or uncheck it without opening the app. Tap the title or footer to open the full original note.
- Checklist changes update the displayed checkmark immediately and are queued with Android WorkManager when the network is unavailable. The widget displays pending sync until the server confirms. Multiple taps on a note are processed in order. The worker rereads the current note and uses the existing versioned API, preserving all content other than the selected checkbox marker. If the list text/order changed remotely, the widget refreshes and asks for a fresh tap. If a network or server error persists, the change is reverted to the last synced state and the widget displays a retry message. The user can tap again to retry. Android may defer background tasks according to its battery policies.
- Resize widgets or use launcher reconfiguration (where supported) to pick another note. On save, delete, refresh, or successful sign-in, widgets update from the app's synced notes. They do not independently poll the server; checklist taps do fetch the latest note. Existing widgets are upgraded after opening the app and refreshing notes once.
- **Quick note notification:** In LYD Notes, open **Settings → Quick note notification** and allow notifications when prompted on Android 13+. Tap the silent ongoing notification to open a fresh draft, then save it to sync. Turn the switch off to remove it. Android controls whether ongoing notifications can be dismissed; the app restores the enabled notification when reopened, after reboot, and after an app update.
- A shortcut never silently discards an unsaved edit. Both features require a signed-in account. Logging out or changing servers clears local widget snapshots and cancels the notification. Widget snapshots are encrypted and tied to the device session; the launcher displays their contents openly, so don't pin sensitive notes. When the app is not running, a widget can show its last synced excerpt until the next sync or until the app detects session expiration.

## Sync behavior and limitations

This is an online-first milestone: **Save & sync** writes a note to the server immediately; **Refresh from server** fetches notes saved by another device. Save your work before closing the editor. Full offline note editing, local note caching (beyond widget snapshots/checklist queues), continuous automatic background sync, account management, rich-text WYSIWYG editing, attachments and end-to-end encryption are not implemented yet. The browser Markdown preview supports a basic subset; Android uses CommonMark. Notes are Markdown text stored in SQLite, not encrypted at rest. Both clients warn on unsaved edits when navigating away; if another device modified a note, the API rejects stale updates/deletes instead of silently overwriting them. Copy your draft before refreshing and resolve the conflict manually.

Passwords are salted and hashed with scrypt. Session tokens are randomly generated, hashed server-side, and expire after 30 days. Android encrypts its saved session token using Android Keystore; the browser uses a SameSite/HttpOnly cookie. Authentication attempts are limited per IP; for Internet-facing deployment, further hardening and independent security review are recommended.

## Development

```sh
python -m unittest discover -s server -v
node --check server/webui/app.js
LYD_DB=./data/notes.sqlite3 LYD_PORT=8080 python server/app.py
```

The development server binds all interfaces; use only in a trusted environment.

### API v1

All responses are JSON. Send `X-Lyd-Client: android` or `X-Lyd-Client: web` for mutations and `Content-Type: application/json` when sending a body. Android sends its session as `Authorization: Bearer TOKEN`; browser requests use the session cookie.

| Method | Path | Description |
| --- | --- | --- |
| GET | /api/status | Identify the service, version, setup and registration state |
| POST | /api/auth/setup | Create first administrator with username/password |
| POST | /api/auth/register | Create regular user with username/password |
| POST | /api/auth/login | Sign in with username/password |
| GET | /api/me | Current account |
| POST | /api/auth/logout | Revoke session |
| GET | /api/notes | List current user's notes |
| POST | /api/notes | Create note with title/body |
| PUT | /api/notes/{id} | Update title/body, supplying current version |
| DELETE | /api/notes/{id} | Delete note, supplying current version |

HTTP 409 signals an account/setup conflict or a stale note version.

## Expanded note workspace (development)

- New accounts accept passwords of eight or more characters; existing passwords remain valid.
- Android: pull down to refresh, long-press notes to pin to the top, archive, edit tags or delete; filter by archive and tags. The WebUI supports the same synced metadata.
- Android's Markdown-aware editor hides heading markers and styles headings and inline emphasis; a fenced code shortcut inserts an empty code block. Markdown is still the stored format. Inline syntax remains visible while editing. The table dialog can edit pipe-delimited tables at the cursor, add rows/columns, and resize columns. Widths are encoded in the valid Markdown separator dash count and interpreted by LYD Notes previews; other Markdown renderers may use their own widths.
- Both clients can attach compressed JPEG photographs; the Android editor shows thumbnails and its preview embeds photos. Photo access requires an authenticated account. Images are separate server objects and are included in backups; deleting a note does not currently remove its uploaded photos.
- Notes can link to other saved notes using `[label](/note/<note-id>)`; links open the target in preview. They are preserved in backups.
- Android has pen canvas notes with line/rectangle/ellipse tools, undo-last-stroke and two-finger pan/zoom/rotate. The WebUI also supports drawing, shapes, undo and view gestures.
- Android settings include on-device one-time, daily and weekly reminders with completion actions. Android's inexact alarms can be delayed, reminders are device-local rather than synced, and signing out removes them.
- Export and restore account backups in Android settings or the WebUI. Backups include archived notes, tags, canvas data and uploaded photos. Backups are **unencrypted JSON** (store privately); restore adds only missing notes, preserving IDs without overwriting existing notes. The API currently limits a backup to 32 MB. A conflicting ID belonging to a different account aborts the whole restore.
- Upgrade the server container together with the Android client to use these features. The database migration adds metadata columns without dropping existing notes. Account-password locks are enforced by the server: list results contain title and tags only (body omitted), writes and referenced photo reads require a 15-minute session-scoped grant, and bulk export requires password confirmation. Android can enroll an optional per-note biometric credential using the Android Keystore; the WebUI always uses the account password. Unlock grants are revoked on closing the editor or switching notes where the server is reachable. Locked notes are not end-to-end encrypted and server administrators can access the database. Previously displayed or offline cached copies cannot be recalled; widgets redact locked notes on their next sync. Exports include decrypted locked content and must be kept private. Unlocked text notes automatically save and poll every 700 ms while the editor is foregrounded. When the original version is stale, the server merges non-overlapping contiguous title/body edits and concurrent insertions at the same position. Overlapping changes stop automatic sync and preserve the open draft, with options to save a conflict copy or reload. Android stores unsynced ordinary drafts in encrypted session-scoped local storage and recovers them after reconnecting. This is conservative near-real-time synchronization, not CRDT collaboration or WebSockets; locked and canvas notes use explicit versioned saves, and WebUI offline drafts are kept only while the page stays open.

## Local folder mode (Android v0.3.0)

At first launch choose **Choose local notes folder** instead of connecting to a server. Select a shared, writable folder such as `Documents/LYD Notes` using Android's folder picker. The app stores the folder's persisted read/write permission and reopens it after restarting. In Settings, **Change storage** disconnects the current folder/account without deleting notes. Export a backup before switching if you want to migrate notes.

You can select the same shared directory in your preferred external folder-sync app (Syncthing, Syncthingy, etc.). LYD Notes does not install, configure or run an external sync service itself. Configure that service on each device with a shared folder ID and suitable send/receive permissions; point LYD Notes at the local replica on each Android device. Local mode requires no account, NAS, server, or internet connection. No broad storage permission is requested.

- Notes are ordinary UTF-8 top-level `.md` files, with a small YAML front matter storing the LYD title, tags, pin and archive status. Existing top-level `.md` and `.markdown` files are readable even without front matter. Edits to existing notes stay in their original files; new files use a readable title plus a stable UUID. Title changes do not rename files, so links remain stable.
- Canvas drawings use `.canvas.json` files; attached JPEGs use the `photos/` subfolder, and internal note links use relative filenames. Markdown text stays interoperable with general-purpose Markdown editors.
- While the editor is open, text updates are written to the folder and external file changes are detected. Non-overlapping changes can merge locally; overlapping changes preserve the draft and can be saved as a separate note. Syncthing conflict copies are shown as independent notes rather than discarded. Filesystem synchronization is eventual, and it does not implement server-side CRDT collaboration.
- Existing-file saves check for changes and retain a temporary `.lyd-recovery-*.bak` copy until replacement is verified. SAF providers do not guarantee atomic file replacement. Recovery files left after an interruption are preserved; they are not listed as notes. You can optionally add `.lyd-recovery-*` to your external sync app's ignore rules if you only want these temporary copies on the device.
- Local widgets, checklist toggles, quick-note notifications, reminders, archive, tags, canvas, photos and JSON import/export work without server authentication. Reminders are still per-device.
- **Privacy:** folder files (including photos and metadata) are plaintext and visible to apps and devices you authorize to access the folder. Password/biometric note locks require server mode and aren't simulated on plaintext files. Restore refuses a server backup containing locked notes rather than silently writing the protected content to disk. Backups are non-destructive; local restore validates records before creating files but a storage-provider failure may leave a partially restored set. The 32 MB backup limit remains.
- For external synchronization, select an actual shared local folder, not an app-private directory or a cloud-only provider. The folder mode only scans its top level (plus app-managed photos), not arbitrary nested note subdirectories.

## Adaptive editor (v0.4.0)

The Android workspace uses a two-pane layout at 700 dp and wider (notes list and editor), with a Focus option to hide the list. Compact windows use a full-screen editor. The editor's formatting and insert actions remain above the keyboard, and the note title, tags and content scroll as a document.

Type three backticks followed by a space at the beginning of a prose line, or choose **Insert → Code block**, to edit a fenced block as a separate monospace card. Code blocks have a language selector, basic syntax colors for common languages, adjustable indentation, automatic indentation on Enter, a hardware Tab shortcut, a copy action and a Continue below action. Code is saved as ordinary Markdown fences with language information; pasted fence markers are protected by lengthening the surrounding fence. Preview mode uses the same fenced blocks, and the WebUI also groups fenced code with a copy action in its rich document editor. The Android overflow menu can switch to raw Markdown source for advanced formatting or cross-block selection. This is a Markdown-backed block editor, not a complete WYSIWYG implementation; incomplete and nested fences may require the Markdown source view. Both local-folder and server sync use the existing Markdown format.

### Inline formatting fix (v0.4.1)

In the Android rich editor, inline code, bold, italic, strike and link-label pairs stay intact when typing spaces. Enter closes the span before the line break and, when splitting existing formatted text, preserves the formatting of the remaining text on the next line. Edge spaces in emphasis are kept outside the closing marker until the next word is typed so notes remain valid Markdown while syncing. Empty pairs are removed when leaving with Enter or backspacing. The raw Markdown source editor is intentionally unchanged.

## Rich document improvements (Android v0.5.0)

- App-attached photos render in place instead of exposing their Markdown URLs. Tap to view, or long-press and confirm to remove that photo reference. The shared JPEG is retained because another note or backup may still reference it. Unavailable photos show a retry placeholder.
- Enter continues bullet lists, numbered lists and checklists (new tasks are unchecked). Press Enter on an empty item to return to a regular paragraph. Fenced code and raw Markdown source remain literal.
- Pipe tables appear as editable spreadsheet-style grids in the rich editor. Tap cells to edit, add rows/columns, and drag the right edge of a column header to resize it. Widths are saved as ordinary Markdown separator dash counts, in 10 dp increments (80–480 dp); other clients may render these widths differently. No schema migration is required.
- Tap a linked note's label in rich text or read mode to open it. If autosaving, navigation waits; when unsaved changes need explicit action, the app offers to save before opening instead of discarding them.

## WebUI rich workspace

The browser uses the same notes and versioned API as Android. It loads notes on
sign-in and refreshes the list every few seconds while open, including newly
created, archived and removed notes from other devices. All notes and Archive,
tags and search are separate filters; the list shows the server-account note
count and distinguishes a connection failure from an empty account. Android must
be connected to the **same server and username**: local-folder/Syncthing notes
are not uploaded to the server automatically.

- Rich editing is the default, with Markdown source available as a toggle.
  Headings, lists, tasks, quotes, inline emphasis and code have Markdown
  shortcuts; Enter continues lists and an empty item exits the list. The
  block editor preserves unedited source. Advanced Markdown, selection across
  blocks and unsupported syntax can be edited in Markdown mode.
- Inline photos support removal by long press or Remove; linked notes open on
  click. Code blocks are editable with language, indentation, copy and exit
  controls (plain monospace in the browser, not syntax-highlighted).
- Tables use editable cells, add row/column actions and pointer/keyboard column
  resizing. Widths are the same Markdown dash-count convention as Android.
- Create and edit canvas notes with pen, line, rectangle and ellipse tools,
  undo, pan, zoom and two-pointer rotation. Canvas saves remain explicit.
- Pin, archive or delete via note actions; filter by tags; export and restore
  backups in Settings. Password-locked notes require the account password.
- Ordinary text notes sync on edit with conflict preservation. Unsaved browser
  drafts are retained in the open page, not durable offline storage. Locked
  notes use explicit saves. List refresh never replaces a dirty draft.
- Browser reminders are local to the current browser/account, with one-time,
  daily and weekly repeats, completion and deletion. The page must remain open
  for reminders to fire; notification support depends on browser permissions
  and HTTPS/localhost. Android reminders are separate, and neither is a
  guaranteed alarm. Android launcher widgets, biometric unlocking, native
  notifications and local-folder mode remain Android-specific.
- Reload the WebUI after updating the server. The browser regression test in
  `server/browser_test.py` exercises Android-to-browser list updates,
  editing/sync, Markdown shortcuts, links and canvas saving against a test API.

## Canvas studio (v0.6.1)

Open a canvas note and choose **Full screen** to hide the notes list,
app bar and system bars. Swipe from an edge to reveal Android system bars,
or use **Exit** in the tool rail or Android Back to return to the note.
The left rail can be collapsed or moved to the right. Draw with the stylus
(default) or enable finger drawing, use the pan tool or two fingers to
navigate, and use Fit or Reset for the viewport.

The studio adds pen, translucent marker, line, rectangle, ellipse and whole-stroke
eraser tools, undo/redo, custom hex and HSV ink colors, pen width/opacity,
optional stylus-pressure sensitivity and simple smoothing. Paper choices include
blank, ruled, dot and grid patterns, adjustable spacing, color and opacity.
Paper and stroke settings are serialized in the existing canvas JSON body;
legacy canvases still render as before. Pressure values are optional and depend
on hardware. The updated WebUI supports canvas fullscreen focus, a rearrangeable
tool rail, pressure/width/opacity, undo/redo and the shared paper styles.
The browser and Android continue to use explicit versioned canvas saves.

New optional fields (stroke width, opacity, pressures and document paper)
are compatible with the existing API's body format. Upgrade both clients
before editing new styled drawings: older editors may omit the new fields
when saving. The server validates the optional fields, without a database
migration. Preview and editing use the same paper and pen styles in the new
clients. Undo history and view transforms are editor-session-only; the drawing
and paper settings are saved with the note. Eraser removes whole strokes, not
partial pixels. Fullscreen layout and actual stylus pressure are dependent on
the Android device.

## Handwriting in text notes (v0.7.0)

On Android, use **Insert → Handwriting & drawing** (or **Pen** in the WebUI toolbar) to open the full-screen drawing studio from a normal note. The drawing is inserted below the active paragraph or block without deleting typed text. Tap **Save & close** on Android (or **Done** in the WebUI) to apply it; the rich text note will then sync normally (or use Save for a locked note). Tap the inline preview or **Edit** to reopen it; **Remove** deletes just that drawing. Cancelled edits do not modify the note.

The WebUI supports the same drawing blocks and full-screen drawing tools. Drawings are vector data with paper styles, pressure, colors, and strokes stored in a fenced Markdown extension (`lyd-drawing UUID`). They are included in normal backups and local-folder notes; older clients will show the fence as code. Update both Android and WebUI for inline previews and atomic same-drawing conflict detection. This supports distinct handwriting blocks rather than drawing directly over formatted text. Unapplied strokes are held in the drawing session until applied, not live-shared stroke-by-stroke.

### Biometric note unlock (v0.7.1)

On Android, enter the account password for a locked note, select **Enable biometric unlock on this device**, and confirm the system biometric prompt. The app only reports enrollment success after the server accepts the random device credential and Android saves the authenticated encrypted credential. Subsequent opens automatically prompt for biometrics; **Use password instead** remains available. If Android invalidates the key after a biometric change, or the server revokes the credential, use the password and enable it again. Biometrics require an enrolled strong fingerprint/face biometric supported by Android's authenticated Keystore; the browser UI still uses the account password. Signing out or changing the note lock invalidates this session's enrollment. Older stored credentials remain readable when their Android Keystore key is still valid.

Portrait canvas and handwriting editors now preserve the Android status and navigation areas, with display-cutout-aware padding plus 6 dp at the top and 8 dp at the bottom. Landscape full-screen drawing remains immersive.

The Android drawing studio keeps a labeled **Save drawing** (or **Save & close** for handwriting blocks) button in the bottom action bar, outside the collapsible tool rail. It remains available in both full-screen and normal canvas views.


## Compact Android workspace (v0.8.0)

- On phones, the notes list and editor use their own compact headers instead of a second app bar. On tablets and large windows the two-pane layout remains available, with an editor focus toggle.
- Search and the filter menu share a row. The filter menu contains archive and tags; the current filter and note count appear in the list header. A single **New** action offers text and canvas notes. Long-press a note or tap its overflow icon for actions. The list preserves search, filters and scroll position as you navigate.
- The editor has a single keyboard-adjacent action bar with fixed **Insert** (+) and **Save** controls. Bold, italic, strikethrough and paragraph style fit in the middle; only those formatting controls scroll in unusually narrow windows. Use the top overflow menu for Markdown source, tags, widgets and settings. Insert actions use a compact grid where space permits.
- The drawing rail is 56 dp wide, with 48 dp touch targets. Undo, redo and Save remain in the bottom bar even with tools hidden. More contains paper, pen settings, fit/reset view and toolbar position. **Touch** switches finger drawing on or off; phones start with finger drawing enabled and tablets remain stylus-first. Full-screen portrait mode still respects the status and navigation bars.

The changes are Android presentation-only; the existing storage, live-editing and WebUI formats remain compatible.
