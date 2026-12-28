# Null Chat roadmap

Prioritized backlog. Work top-down; the daily run takes up to 3 items.
Priority: **P0** broken / security · **P1** high value · **P2** solid improvement · **P3** nice to have.
Effort: **S** < 2 h · **M** half a day · **L** a day or more (split into several PRs).

Audit of 2026-10-14; replanned 2026-10-22 (items 27–41); replanned 2026-10-28
(third audit, items 43–54); **replanned 2026-10-31** (fourth audit, items 55–66, evidence
in the dev log 2026-10-31 second run); **replanned 2026-11-04** (fifth audit, items 67–80,
evidence in the dev log 2026-11-04); items 81–85 added 2026-11-18. This round's theme is a
hostile or crowded mesh: what one modified phone, or a festival's worth of strangers,
can make this phone hold, drop or show. Bugs and abuse resistance come before features.

## Next milestone: cash the security work in

Ordered; this milestone comes before the rest of the open list.

- [ ] Decide the decision-log #3 question and keep chat data out of Google backup (restores panic wipe)
- [x] #76 Build identity from CI: versionCode and versionName from the run number, commit in Settings
- [x] #72 Retry `startAdvertising` each scan window through a testable scheduler
- [x] #78 part 1: README with screenshots, a mesh diagram and a threat-model link
- [x] docs/SECURITY_DESIGN.md: the threat model and the hostile-mesh hardening series
- [x] #79 Radar pulses attributed to bound peers only
- [x] docs/FIELD_CHECK.md: a scripted two-phone check (pairing, relay, image, rate-limit counters)
- [ ] A security case-study page on the portfolio that links the design doc

Later: #21 group channels, #22 voice notes, #54 Doze
measurement, #23 route strip after its privacy call.

## Open

| # | Item | Pri | Effort | Notes |
|---|---|---|---|---|
| 89 | **Dependency bumps** (Gradle 9.9.1, AGP 9.5.1, KSP 2.3.13, MockK 1.14.12, serialization 1.13.0): find the nondeterministic CI failure seen with them, then land them. | P2 | S | Open PR #112 |
| 87 | **`OutboundSender` split**: move the send-side glue out of `MeshCoordinator` (about 1200 lines) behind the existing JVM tests. | P3 | M | Tech debt |
| 54 | **Duty cycle under Doze**: no wake lock or alarm, so `delay` in the duty cycle may stall when the phone dozes. Measure on a phone first; fix only with evidence. | P3 | S | Needs phone evidence |
| 21 | **Group channels** with a shared key, invite by QR. | P3 | L | |
| 22 | **Voice notes** (≤10 s Opus over Fragmenter). | P3 | L | |
| 23 | **Route strip**: show relay chain on tap. Privacy trade-off — see the decision log. | P3 | M | |

**Waiting for alpha:** keeping chat history out of Google backup (the decision log #3).
The audit found it also undoes panic wipe and disappearing messages. It is an S-sized
change once decided.

## Done

| Date | Item | PR | Tag |
|---|---|---|---|
| 2026-10-14 | #1 Delivery receipts (ACK) | #2 | v2026-10-14-2 |
| 2026-10-14 | #2 Long text messages (up to 1000 bytes) | #3 | v2026-10-14-3 |
| 2026-10-14 | #3 Undecryptable message placeholder | #4 | v2026-10-14-4 |
| 2026-10-15 | #4 Instrumented tests in CI (API 34 emulator, 100 tests) | #7 | — (see the decision log, resolved) |
| 2026-10-15 | #5 Persist peers' agreement keys (Room 3→4) | #8 | v2026-10-15-2 |
| 2026-10-15 | #6 No plaintext direct messages (held until keyed) | #9 | v2026-10-15-3 |
| 2026-10-15 | #24 Release tags from CI (`release-tag.yml`) | #11, #12 | v2026-10-15-5 |
| 2026-10-16 | #7 Hop count on delivered messages (Room 4→5) | #14 | v2026-10-16-1 |
| 2026-10-16 | #8 Incoming message notifications (direct messages) | #15 | v2026-10-16-2 |
| 2026-10-16 | #9 Unread counts by local receive time (Room 5→6) | #16 | v2026-10-16-3 |
| 2026-10-18 | #10 Failed state + resend; queued rows expire with the queue | #17 | v2026-10-18-1 |
| 2026-10-18 | #11 Settings screen + display names (PROFILE packet, type 6) | #18, #19 | v2026-10-18-2, v2026-10-18-3 |
| 2026-10-19 | #12 Release build: R8 on, unsigned `assembleRelease` + APK size in CI | #21 | v2026-10-19-1 |
| 2026-10-19 | #14 part 1: copy and delete-for-me (tombstones stop replays) | #22 | v2026-10-19-2 |
| 2026-10-19 | #13 Dependabot (Gradle + Actions, weekly, grouped) | #23 | see log |
| 2026-10-20 | Dependabot Actions bumps re-applied (Node 24 majors) | #28 | see log |
| 2026-10-20 | #14 part 2: reply with quote (`> snippet` line, no wire change) | #29 | see log |
| 2026-10-20 | #15 Panic wipe (Settings → confirm → `clearApplicationUserData`) | #30 | see log |
| 2026-10-21 | #25 Toolchain bump: AGP 9.4.1, Gradle 9.8.1, Kotlin 2.4.21, KSP 2.3.12 + Dependabot #27 libraries | #31 | see log |
| 2026-10-21 | #26 compileSdk 37 + androidx (core 1.19.1, Compose BOM 2026.09.00, hilt-navigation-compose 1.4.0, Room 2.8.5) | #32 | see log |
| 2026-10-21 | #16 App lock (system fingerprint / face / screen lock, 60 s grace) | #33 | see log |
| 2026-10-22 | #18 Contact nicknames (local only, Room 6→7) | #34 | see log |
| 2026-10-22 | #17 Disappearing messages, part 1: local timer per chat (Room 7→8; in-process sweep, not WorkManager — see PR) | #35 | see log |
| 2026-10-22 | #19 Battery modes (automatic / normal / saver over `DutyCycle`) | #36 | see log |
| 2026-10-23 | #27 Sends survive leaving the chat (mesh scope; cancelled transfers fail the row) | #37 | see log |
| 2026-10-23 | #28 Bound received images (refuse over 14 KB; two-pass decode under 1024 px) | #38 | see log |
| 2026-10-23 | #29 Order by this phone's clock (`receivedAt`; future threads pulled back at start; no schema change) | #39 | see log |
| 2026-10-24 | #30 A link belongs to a peer only after a verified ANNOUNCE on it (`LinkBindings`) | #40 | see log |
| 2026-10-24 | #31 part 1: Delete chat (thread menu; own queued messages and the timer stay; tombstoned) | #41 | see log |
| 2026-10-24 | #32 Router: duplicates dropped before the Ed25519 check; inbound ttl clamped to 6 | #42 | see log |
| 2026-10-25 | #31 part 2: Block sender (Room 8→9; dropped before storing, not acknowledged, still relayed) | #43 | see log |
| 2026-10-25 | #33 App lock hides notification text ("New message" only, sender name too) | #44 | see log |
| 2026-10-25 | #34 Bundle the fonts (static 400/500 OFL subsets in `res/font`; Play Services font download removed) | #45 | see log |
| 2026-10-26 | Dependabot #46 re-applied (Tink 1.24.0, Gradle 9.8.2, test-only kotlinx-serialization 1.12.0) | #47 | see log |
| 2026-10-26 | #36 Message info (long-press → Info: state and hops, sender id, both clocks, timer) | #48 | see log |
| 2026-10-26 | #31 part 3: Forget contact (thread, row and queued sends removed; keys kept, since the id commits to them; not while blocked) | #49 | see log |
| 2026-10-26 | #35 `InboundHandler`: the inbound path out of `MeshCoordinator`, behind an `InboundStore`; 18 JVM tests | #50 | see log |
| 2026-10-26 | #37 Search in a chat (⋮ → Search; in memory, not `LIKE`, so case folds in every script; matches tinted and bold; ↑/↓ wrap) | #51 | see log |
| 2026-10-26 | #38 Share into Null Chat (`SEND text/plain`) and Forward (text): the peer list picks the chat, the text lands in its box, never sent unseen | #52 | see log |
| 2026-10-27 | #39 Disappearing messages, part 2: TIMER packet (type 7, sealed, store-and-forwarded); last change wins, ordered by the sender's clock with a 7-day replay window | #53 | see log |
| 2026-10-27 | #40 Carry others' mail: each new neighbour is handed up to 32 queued packets for other recipients (copies; newest first; never twice to the same neighbour) | #54 | see log |
| 2026-10-27 | #20 Two panes from 840dp window width (list a third, 320–420dp; chat or "Pick a chat" beside it; pairing and settings stay full-window) | #55 | see log |
| 2026-10-28 | #41 Export a chat (⋮ → Export chat → warning → system file picker; plain text, images as `[image]`, bubble times and delivery words) | #56 | see log |
| 2026-10-28 | #43 A failure in the mesh never crashes the app (scope handlers; inbound, key release, sweep and notifications caught per item) | #57 | see log |
| 2026-10-28 | #44 part 1: a packet whose sender we could not verify is relayed live but never held in the forward queue | #58 | see log |
| 2026-10-28 | #44b Evicted means failed: the full forward queue reports what its cap drops, and our own still-queued rows among them turn `failed` at once | #59 | see log |
| 2026-10-28 | #45 Held messages always leave: pending rows looked up per chat (no 100-row cap); one release pass over every keyed chat after start-up warm-up, so more than 64 restored keys strand nothing | #60 | see log |
| 2026-10-28 | #46 Online and "1 hop" from bound links only: the coordinator publishes `boundPeers` (links that proved their id); chat subtitle and peer list use it, the "devices in range" count still counts every link | #61 | see log |
| 2026-10-29 | #47 Fragment bounds (non-final chunks full size; total ≤ ceil(64 KiB / chunk)) | #62 | see log |
| 2026-10-29 | #48 `TransferTracker` forgets: completed transfers leave at once (ids remembered, bounded, for stragglers), newest 32 failures kept, stalled incoming dropped after 60 s | #63 | see log |
| 2026-10-29 | #49 part 1: strangers unheard for 7 days with no thread, message, verification, nickname or block are pruned at start; hop readings capped at 256 peers | #64 | see log |
| 2026-10-29 | #49 part 2: key directory pins kept peers and holds ≤ 1024 strangers (LRU); peer list shows kept, online or heard-within-the-hour peers only | #65 | see log |
| 2026-10-29 | #50 Mute a chat: `conversations.isMuted` (Room 9→10), menu toggle, "muted" in the subtitle, notifier skips muted threads | #66 | see log |
| 2026-10-29 | #51 Full-screen image: tap to open, pinch zoom 1–4x, pan within the overhang, double tap resets | #67 | see log |
| 2026-10-30 | #52 part 1: local timer changes are stamped; a contact's TIMER sent more than 15 min before our own change no longer undoes it | #68 | see log |
| 2026-10-30 | #53 Peer list order: online first by name, then most recently heard; the open chat's row is marked in two panes | #69 | see log |
| 2026-10-30 | Tech debt: stale `KeyManager` KDoc fixed; template `Example*` tests and the Hilt-bound `MainActivityPreview` removed (the list and chat keep their stateless previews) | #70 | see log |
| 2026-10-31 | #52 part 2: timer change lines in the thread (Room 10→11, `timer_changes`) | #71 | see log |
| 2026-10-31 | Tech debt: `releaseHeld` / `offerQueued` glue extracted to `sendHeld` / `markFlushed` with JVM tests | #72 | see log |
| 2026-10-31 | #42 Link challenge: LINK_PROOF signs the Nearby link token (needs two-phone check) | #73 | v2026-10-31-3 |
| 2026-11-01 | #55 Service crash loop without permissions: `MeshForegroundService` refuses to start (and asks not to be restarted) when an essential permission is missing or `startForeground` is refused | #75 | see log |
| 2026-11-01 | #56 Broadcast thread cap: the Everyone thread keeps the newest 2000 received messages and 100 received images by arrival time; trimmed rows are tombstoned and their files deleted | #76 | see log |
| 2026-11-01 | #57 Per-link inbound rate limit: `LinkRateLimiter` token bucket (burst 1000, 50/s) per endpoint ahead of decode and verify; drops counted in `droppedRateLimited` (needs two-phone check) | #77 | see log |
| 2026-11-02 | #59 Replayed ANNOUNCE/PROFILE: `PresenceFreshness` takes only a packet newer, by the sender's own clock, than the newest already taken (or current by ours), so a replay no longer marks a contact heard, resets the prune, moves its hop reading or reverts its name | #80 | see log |
| 2026-11-02 | #60 Notifications outlive deleted messages: the sweep, delete, delete chat, forget and block take the thread's notification down (`MeshCoordinator.withdrawn`); a message after a swipe counts from 1 again | #81 | see log |
| 2026-11-02 | #63 `_boundPeers` race: `LinkBindings.boundPeerIds` is published inside the bindings' lock by every change | #82 | see log |
| 2026-11-02 | #62 `(conversationId, receivedAt)` index on `messages` (Room 11→12; index only, no row rewritten; schema taken from CI's schema check) | #83 | see log |
| 2026-11-02 | #64 Orphan image files: delete and delete chat run in the mesh scope; once per start, image files no row points at (written before the start) are deleted | #84 | see log |
| 2026-11-02 | #61 Mesh on/off: Settings switch, Stop on the mesh notification, "Mesh is off" banner with Turn on; remembered across restarts (needs phone check) | #85 | see log |
| 2026-11-03 | #65 Tombstone cap 1000 → 5000 (received messages only, oldest first); the Everyone trim gets its own 1000-entry set so a crowd cannot push out the user's deletions | #86 | see log |
| 2026-11-03 | #66 Mesh health in Settings (forged, unreadable, over-rate packets and missed relays since start; Warning line when a phone nearby misbehaves); "Open settings" | #87 | see log |
| 2026-11-04 | #58 Greetings stop flooding on reconnect (copy of a recent greeting, link only) | #88 | see log |
| 2026-11-04 | #67 App lock turns itself off (with a toast) when the phone has no screen lock left, instead of locking the user out until they clear data | #89 | see log |
| 2026-11-04 | #69 Reassembled text over 2000 bytes (twice the send limit) is dropped instead of stored | #90 | see log |
| 2026-11-05 | #68 Pairing QR's agreement key is no longer trusted: only the signing key is taken from the code, the agreement key comes from a signed announce, and a code that disagrees with it shows "Codes don't match" | #91 | see log |
| 2026-11-05 | #75 Drafts kept per conversation: switching chats keeps the unsent text and quote (in memory, up to 50 threads); deleting the chat or forgetting the contact clears it | #92 | see log |
| 2026-11-05 | #73 One sender may hold at most 4 part-assembled messages, so it can no longer push out other peers' images half-way | #93 | see log |
| 2026-11-06 | #70 Pairing camera released with the screen; one save per scan | #94 | see log |
| 2026-11-06 | #74 Chat rows built on a background thread instead of the main thread | #95 | see log |
| 2026-11-06 | #71 Seen cache holds 20 000 ids (was 1000), so images in flight no longer evict other packets and late copies are not relayed again | #96 | see log |
| 2026-11-12 | #76 Builds carry the CI run number and commit; Settings shows "Build 1.0.N (N) · commit" | #98 | see log |
| 2026-11-12 | #79 Radar pulses only for links that proved their peer id, so a stranger cannot make a contact pulse | #99 | see log |
| 2026-11-12 | #72 A failed advertising start is retried each scan window (`ScanLoop`); "already advertising" counts as success (needs two-phone check) | #100 | see log |
| 2026-11-12 | Field check: docs/FIELD_CHECK.md, a scripted 30-minute check for two or three phones | #101 | see log |
| 2026-11-12 | Flaky unit test: a chat view model test no longer leaks into the next test | #102 | see log |
| 2026-11-12 | README: what it does, the mesh, security in brief, build (screenshots to follow) | #103 | see log |
| 2026-11-12 | docs/SECURITY_DESIGN.md: threat model, mechanisms with their pull requests, open gaps | #104 | see log |
| 2026-11-12 | #80 APK ships only the English locale (`localeFilters`); dependencies brought about 80 | #105 | see log |
| 2026-11-12 | #78 part 2: the app is called Null Chat everywhere; peer list, chat bar and composer text in strings.xml | #107 | see log |
| 2026-11-12 | #78 part 2: radar description, signal bars and image viewer text in strings.xml | #108 | see log |
| 2026-11-18 | #78 done: the "Everyone" label, chat subtitles, empty states and the attach button in strings.xml; previews use the same resources | #110 | see log |
| 2026-11-18 | #77 "Tell me when they are in range": chat menu toggle, one notification when the contact's link proves its id, at most once per 30 minutes (needs two-phone check) | #111 | see log |
| 2026-11-23 | #84 Plaintext direct-message cutoff: an unsealed direct message shows "could not be decrypted", an unsealed image is not stored | #116 | see log |
| 2026-11-23 | #83 Timer label and timer lines from strings.xml, with plurals (minutes, hours, days, weeks) | #117 | see log |
| 2026-11-23 | #82 Send failures as `SendFailure` codes; the chat maps each to a sentence in strings.xml | #118 | see log |
| 2026-11-23 | #85 Large-font UI tests: chat bar (timer, mute, alert) and peer row (long name, badge, unread) at 200% and 360dp | #119 | see log |
| 2026-11-23 | #81 In-range alert part 2: Settings lists watched contacts, each with "Turn off" | #120 | see log |
| 2026-11-23 | #86 Settings UI tests for in-range alerts: the empty line, and "Turn off" by the contact's name | #120 | see log |
| 2026-12-28 | README screenshots, rendered from the app's own screens by an instrumented test | #132 | see log |
| 2026-12-28 | #88 "Turn off" on the in-range notification, without opening the app | #131 | see log |
| 2026-12-28 | #87 `OutboundSender`: the sending path out of `MeshCoordinator` (1375 to about 1000 lines), with JVM tests | #133 | see log |
| 2026-12-28 | #89 Dependency bumps: build tooling and libraries (Kotlin held at 2.4 for Hilt), then androidx with compileSdk 37.2 | #130, #134 | see log |
