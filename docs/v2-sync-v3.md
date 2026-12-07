# V2 -> V3 sync (chat-core)

V3 (`multiple-appid`) branched from V2 (`master`) at `bd2ab741` (Feb 2020) and V2 fixes were ported by hand, so the
status below is judged from the **code on `origin/multiple-appid`**, not from commit messages. List:
`git log --no-merges --format="%h %cs %s" $(git merge-base origin/master origin/multiple-appid)..origin/master`
(205 commits, 7 Dec 2026). Only `chat-core` matters: V3 has no `chat/` UI module, no sample app, and none of the
V2-only classes `QiscusAppComponent`, `QiscusSyncJobService`, `QiscusSyncService`, `QiscusNetworkStateReceiver`,
`QiscusNetworkCheckerJobService` (V3 uses a per-instance `QiscusCore` + `QiscusSyncTimer`).

| Status | Commits |
|---|---|
| ported in this PR | 31 |
| already present | 83 |
| not relevant | 86 |
| not ported (deferred) | 5 |
| total | 205 |

Deferred items need a decision before they are ported; see the notes in their rows.

| V2 commit | Date | Summary | V3 status | Evidence / reason |
|---|---|---|---|---|
| `0b0fb678` | 2026-12-03 | chore(release): bump chat-core version to 1.13.0 | not relevant | version bump only (V3 has its own version line) |
| `4de3f221` | 2026-12-02 | Add Phoenix realtime transport (mqtt \| both \| phoenix) | ported in this PR | Phoenix transport: `data/remote/phoenix/*` copied, wired per `QiscusCore` (QiscusPusherApi, QiscusCore, QiscusApi, parser, BackgroundForegroundListener) |
| `fbe72489` | 2026-07-23 | docs: bump chat-core version reference to 1.12.12 | not relevant | docs only |
| `d1c9eb1e` | 2026-07-23 | fix stale baseURL when setupWithCustomServer is called twice in succession | ported in this PR | /config subscription cancelled on repeated setup, MQTT disconnected before reconnect, previous mediator released (V3 builds a new mediator per setup; the stale Retrofit part does not apply) |
| `1a8bc1e9` | 2026-06-23 | fix NPE and SQLiteDiskIOException crash in QiscusDataBaseHelper | ported in this PR | `isDatabaseReady()` guards, disk check on the database dir, Toast on main thread, retry failure log |
| `5c82cc67` | 2026-06-23 | fix UnsatisfiedLinkError crash by upgrading jupukdata to 1.1.2 and bump version 1.12.11 | ported in this PR | jupukdata 1.1.2 in `dependencies.gradle` |
| `c6acb54d` | 2026-04-21 | remove tools/loki.py from tracking and add tools/ to .gitignore | not relevant | tooling (.gitignore) |
| `27c2986f` | 2026-04-21 | update readme | not relevant | README only |
| `d5d4e9e3` | 2026-04-21 | fix generateMessage crash when called before Qiscus user is set up during background init | not relevant | V3 `QMessage.generateMessage` does not read the current account (no crash path) |
| `43d5165f` | 2026-04-21 | fix TOCTOU race condition in QiscusNetworkStateReceiver when Qiscus init runs on background thread | not relevant | `QiscusNetworkStateReceiver` does not exist in V3 (no connectivity receiver) |
| `b794ce06` | 2026-04-21 | fix NPE in registerDeviceToken when LocalDataManager is null and bump up version 1.12.10 | ported in this PR | `registerDeviceToken`/`setFcmToken`/`removeDeviceToken` null-guard `localDataManager` |
| `141491f0` | 2026-04-17 | update version and add connection specs | ported in this PR | MODERN_TLS + COMPATIBLE_TLS, HTTP/2 + HTTP/1.1 on the API client (constructor and rebuilt client) |
| `0a04c1a1` | 2026-04-17 | fix QiscusNetworkStateReceiver crash when Qiscus not initialized and bump up version 1.12.9 | not relevant | `QiscusNetworkStateReceiver` does not exist in V3 |
| `d8a54165` | 2026-04-14 | fix memory leak on QiscusSyncJobService and QiscusSyncService | ported in this PR | `QiscusSyncTimer.destroy()` + synchronized scheduling; old timer destroyed on repeated setup |
| `b3ec4e15` | 2026-04-01 | update fix db lock | ported in this PR | clear() on the write connection under the lock, getMember cursor closed in finally |
| `fbe25235` | 2026-03-30 | fix db lock | ported in this PR | one open helper per database file, write lock, WAL in onConfigure, journal pragma skipped (singleton keyed by the per-app-id db name, not global) |
| `e5208596` | 2026-03-11 | fix  retry upload mechanism, fix crash, and add auth mqtt | ported in this PR | auth MQTT part already in V3 (a0b35b46); ported here: upload retry/HTTP errors, attachment url into empty payload, `hasSetupUser()` guard. NetworkStateReceiver/AppComponent parts n/a |
| `99d6ad16` | 2025-10-30 | improve upload and send file with auto retry | ported in this PR | upload/uploadFile/sendFileMessage/downloadFile retry + HTTP error handling (jupuk 1.5.9 bump n/a: chat-core does not use jupuk) |
| `256bb736` | 2025-10-22 | - update okhttp - add proguard lib jupuk, nirmana, and sdk - improve expired token flow | ported in this PR | profile check in the sync timer ported. Not ported: okhttp 5.2.1 (major bump, V3 stays on 4.11), proguard keep rules (chat-core has no consumer rules, minify off), try-with-resources cosmetic |
| `5bca2143` | 2025-10-08 | fix duplicate header and bump up version 1.12.4 | ported in this PR | `builder.header()` for the SDK headers |
| `bc655be5` | 2025-09-22 | prevent RTO 3x | ported in this PR | timeout/connect retry interceptor on API and LB clients (per-call counter instead of a static map) |
| `41784b20` | 2025-09-12 | fix refresh token 401 and add sync after call refresh token | ported in this PR | refresh-token 401 handling in the interceptor, sync after token refresh. Custom log formatter not ported (V3 keeps OkHttp's default logger + redaction); chat/ presenter n/a |
| `2c71fb92` | 2025-08-25 | fix issue refresh token | ported in this PR | unsubscribe old token topics before refresh, resubscribe after save (gradle wrapper bump n/a) |
| `eb1eae93` | 2025-07-15 | support 16KB Page size | already present | jupukdata >= 1.1.0 (now 1.1.2), 16 KB page size handled in V3 36726436 |
| `249f44da` | 2025-06-24 | fix status typing | already present | `QiscusPusherApi` typing AI uses `optInt("status") == 1` |
| `5d26a4b8` | 2025-06-17 | bump up version 1.11.0 | not relevant | version bump only |
| `9c49b19a` | 2025-06-17 | add event typing AI in library ChatUI | not relevant | chat/ UI module only |
| `c0bcf598` | 2025-06-17 | fix issue override token after update user | already present | `QiscusCore.updateUser` keeps the token when the answer has none |
| `de1b32ba` | 2025-06-10 | bump up version | not relevant | version bump only |
| `7ca7b521` | 2025-06-05 | implement feature typingAI | already present | `QiscusChatRoomTypingAIEvent` + typing AI handling in `QiscusPusherApi` |
| `2c1ad69b` | 2025-05-20 | bugfix crash and update library | already present | SQLiteDiskIOException handling present (V3 36726436). Not ported: AGP 8.7 / compileSdk 35 (toolchain only) |
| `018959ad` | 2025-02-18 | rolleback encryptDecrypt | not relevant | rollback of the DB encryption (0de6af8a); net effect: plain columns, same as V3 |
| `28e800c9` | 2025-02-11 | fix crash in decrypt - encrypt database | not relevant | DB encryption, rolled back by 018959ad |
| `991a058e` | 2025-02-04 | fix issue get db, crash, and issue security | not relevant | DB encryption + V2-only classes (AppComponent, NetworkCheckerJobService), rolled back by 018959ad |
| `c242ab94` | 2025-01-24 | remove unused permission read_media_image and read_media_video | already present | V3 manifest has no READ_MEDIA_IMAGE/READ_MEDIA_VIDEO |
| `3ab92bff` | 2025-01-23 | bump up version 1.9.0 | not relevant | version bump only |
| `e8dd6e03` | 2025-01-21 | improve (security): simplify set boolean value | not relevant | DB encryption helper, rolled back by 018959ad |
| `3a26c0b8` | 2025-01-21 | fix (security): fix set boolean value | not relevant | DB encryption helper, rolled back by 018959ad |
| `d1fd6687` | 2025-01-15 | fiz (security): change dummy to app id | not relevant | `QiscusAppComponent` encryption key, V2 only |
| `93a7e764` | 2025-01-15 | fiz (security): fix set custom key | not relevant | DB encryption custom key + sample, rolled back by 018959ad |
| `d8455f8f` | 2025-01-15 | fix result comment after send message | ported in this PR | type/payload/extras were parsed in V3; the sender with `user_extras` is now set on the sent message |
| `0de6af8a` | 2025-01-15 | feat (security): implement encrypt & decrypt for Qicus dataBase | not relevant | DB encryption, rolled back by 018959ad |
| `fe89bd0a` | 2024-12-20 | prevent crash when destroy in file qiscusNetworkChecker | not relevant | `QiscusNetworkChecker` does not exist in V3 |
| `7308171c` | 2024-12-10 | Bug fix Crash race condition in file QiscusNetworkCheckerJobService (onCreate) | not relevant | `QiscusNetworkCheckerJobService` / static init race are V2 only; logger already off the main thread in V3 `QiscusLogger` |
| `ff09cd4c` | 2024-11-06 | bump up version 1.8.3 | not relevant | version bump only |
| `ac78b0d9` | 2024-11-06 | update code in chatUI for fix PN not working | not relevant | chat/ and app/ only |
| `255d0794` | 2024-11-06 | update code deprecate backgroundForground listener and update param packageId for registerDeviceToken | ported in this PR | lifecycle observer, packageId overload, bundle_id/device_id already in V3; ported: `removeDeviceToken` now posts to `remove_user_device_token` (V3 called the register endpoint) |
| `0908d6a8` | 2024-11-06 | add file backgroundforground listenner for update library deprecated, and add file notificationClickReceiver for chatUI | not relevant | stub replaced by 255d0794; final `BackgroundForegroundListener` present in V3 |
| `1df967f3` | 2024-09-18 | add eventBus when success autoRefreshToken | ported in this PR | interceptor auto refresh posts 200 "Success" (startup path already did) |
| `11eb8e48` | 2024-07-30 | fix ANR issue | already present | logger off main thread in V3; NetworkChecker part n/a; toolchain already newer |
| `9b607dee` | 2024-05-08 | add sample flow refresh token | not relevant | app/ sample only |
| `fdf6e9f9` | 2024-05-02 | update flow expired token | ported in this PR | interceptor no longer posts the expired event while auto refreshing; 401 on refresh failure |
| `b426ae00` | 2023-11-20 | update readme | not relevant | README only |
| `7433cf7a` | 2023-11-20 | update appcompat | already present | appcompat 1.6.1 in `dependencies.gradle` |
| `8438c42d` | 2023-11-20 | update flow getProfile | already present | `QiscusApiParser.parseQiscusAccountWithoutToken` used by updateUser/updateProfile |
| `5a591566` | 2023-11-20 | prevent crash | already present | `clearUser` else branch and guarded logging in `connectComplete` |
| `8719e3c3` | 2023-07-28 | release to stable version | already present | SDK version header from `BuildConfig.CHAT_CORE_VERSION_STRING` |
| `869a9077` | 2023-07-27 | add config enable refresh token feature | already present | `enable_refresh_token` parsed and used by `clearUser` |
| `a2ed4d03` | 2023-07-25 | missed commit synchronized getEnableSyncEvent | not relevant | synchronized getter on V2-only `QiscusAppComponent` |
| `f13c7625` | 2023-07-25 | fix sync appcomponent | not relevant | V2-only `QiscusAppComponent` |
| `6ddc76e9` | 2023-07-25 | Clear local storage before calling api login if was login but not logout | ported in this PR | clear moved into the 5-argument `loginOrRegister` (the 4-argument one delegates to it) |
| `4eb5c825` | 2023-07-18 | move lib rxunfurl to sdk core | already present | `UrlsExtractorUtils`, `ImageDecoder`, `urlsextractor/*` in chat-core |
| `7abfea71` | 2023-07-17 | update Gson and okhttp version for fix issue CVE | already present | okhttp 4.11.0, gson 2.10.1 |
| `60239259` | 2023-07-13 | Fix Crash in Manggil when using the latest appCompat | already present | manggil 1.2.1-without-emoji |
| `a8b831d7` | 2023-07-11 | fix issue mqtt CVE-2019-11777 and reduce size sdk using manggil without emoji | already present | paho mqttv3 1.2.5, manggil without emoji |
| `06aa24c8` | 2023-06-22 | change manggil version | already present | superseded by 60239259 (present) |
| `ecb0b29c` | 2023-06-22 | change flow init app component | not relevant | V2 static -> QiscusAppComponent refactor; V3 is per instance |
| `80fe43d5` | 2023-06-13 | update implementation background thread and release beta version | not relevant | V2 AppComponent refactor; exact-alarm init and version header present |
| `dc963e93` | 2023-06-08 | fix all config | not relevant | lazy config only matters for the V2 singleton |
| `82298655` | 2023-06-08 | fix textUtils getApp | not relevant | V3 `QiscusTextUtil` uses `QiscusConst.getApps()` |
| `885275d3` | 2023-06-08 | support background thread | not relevant | V2 singleton refactor (background thread init) |
| `856fcc07` | 2023-06-06 | prevent a crash in mqtt when connecting and fix issue refresh token in some case | already present | `isValidToRefreshToken` empty check, `setWill` inside try, `restartConnection` catches RuntimeException |
| `050084bd` | 2023-05-24 | add mechanism to stop connect mqtt when failed connect 3x (prevent crash ANR mqtt) | already present | `reconnectCounter >= 3` stops MQTT in `connectionLost`/`onFailure` |
| `2d369a83` | 2023-05-02 | update code activityLifeCircle, improve connect mqtt and sync | already present | ProcessLifecycleOwner observer, sync from latest comment, LB fetch without buildClient |
| `a1a0ca22` | 2023-05-02 | support agp8 | already present | AGP 8 namespace, publish/artifactory |
| `f3652127` | 2023-02-28 | Update README.md | not relevant | README only |
| `13c65fcd` | 2023-02-28 | Update README.md | not relevant | README only |
| `d68bcd94` | 2023-02-28 | update sample for PushNotification and update firebase version | already present | firebase versions newer in V3 (sample part n/a) |
| `744c41a1` | 2023-02-17 | support android 13 permissions | already present | READ_EXTERNAL_STORAGE maxSdkVersion=32, POST_NOTIFICATIONS |
| `449e63e2` | 2023-02-16 | support android 13 | already present | compile/target 34, jupuk newer |
| `c3026b27` | 2023-02-14 | support enableJetifier = false | already present | rx/mqtt/eventbus libs without jetifier |
| `5ff0e63d` | 2023-01-17 | improve lib paho mqtt and update code sdk to support this library | already present | no exact-alarm checks in connect paths, mqtt android 1.2.0 |
| `17ba4bfb` | 2022-12-13 | Update README.md | not relevant | README only |
| `cb6267ff` | 2022-12-13 | prevent crash when get file jupukData | already present | `JupukData.getFileName()` inside try with `catch (Error e)` |
| `20ee890a` | 2022-10-25 | update code flow logout and bump up version 1.6.0 | already present | `clearUser()` calls logout API then `clearData()` |
| `0ebc3baa` | 2022-10-25 | improve exact alarm | not ported (deferred) | exact-alarm split present. Not ported: V2 `getMqttBrokerUrl()` always overwrites the cached broker with the configured one, which discards the LB node V3 keeps; needs a decision |
| `5eba1b2b` | 2022-10-24 | change default value autoRefreshToken | already present | `autoRefreshToken = true` default |
| `179ab903` | 2022-10-21 | add api logout and auto refresh token when expired | already present | logout API, auto refresh in interceptor |
| `99bdd360` | 2022-10-21 | add new handling for expired token | already present | token expiry fields, `QiscusRefreshTokenEvent`, date utils |
| `6985d867` | 2022-09-29 | bump up version 1.5.1 | not relevant | version bump only |
| `f74bfb0b` | 2022-09-29 | fix sync timer when open and close realtime manualy | already present | sync timer uses automatic heartbeat when realtime is enabled |
| `61dab1c8` | 2022-09-29 | fix crash EncryptedSharedPreferences | already present | MasterKey + catches around EncryptedSharedPreferences |
| `f12cd301` | 2022-09-20 | update readme.md | not relevant | README only |
| `9eb74416` | 2022-09-20 | update version | not relevant | version bump only |
| `938227ed` | 2022-09-13 | add func setAppInForground | already present | `QiscusCore.setAppInForeground()` |
| `3b77a637` | 2022-09-13 | expired token feature | ported in this PR | everything present except the refresh token reset in `LocalDataManager.clearData()`, ported |
| `0760fb9b` | 2022-08-18 | bump up version 1.4.4 | not relevant | version bump only |
| `896dc47d` | 2022-08-18 | prevent crash exact schedule alarm | already present | exact-alarm init, `initConnect` gated by enable realtime, sync timer branches |
| `a082afc4` | 2022-08-11 | bump up version 1.4.3 | not relevant | version bump only |
| `6ce6e339` | 2022-08-09 | migration jcenter | not ported (deferred) | mavenCentral present; `jcenter()` still in `chat-core/build.gradle` and `dependencies.gradle`. Not changed: build-only, removing it needs a clean-cache dependency check |
| `61a32527` | 2022-07-20 | prevent qiscusComment time is null when save to DB, will update to current time | ported in this PR | null timestamp fallback in add/update/addOrUpdate/getOlderCommentsThan |
| `dc36e92a` | 2022-07-14 | implement appconfig sync and syncEvent | already present | `enable_sync`/`enable_sync_event` parsed and used by the sync timer |
| `a35765f8` | 2022-06-21 | update doc version | not relevant | docs only |
| `62d6ec30` | 2022-06-21 | fix security issue | already present | EncryptedSharedPreferences + jupukdata migration |
| `880e9e92` | 2022-06-20 | support sonarqube file app, and chat | already present | sonarqube plugin on chat-core (app/chat parts n/a) |
| `513d8b7c` | 2022-04-19 | implement feature network connect interval and bump up version buildIn 2.31.3 - chatCore 1.3.37 | already present | `network_connection_interval` parsed; NetworkChecker scheduling n/a |
| `b28b2ae5` | 2022-03-16 | Prevent crash null pointer exception | already present | `QiscusSyncTimer.stopSync()` catches NullPointerException |
| `e96caae3` | 2021-12-16 | fix crash upload file when name file is 3 char | already present | `QiscusFileUtil` uses the "temp" prefix for names under 4 chars |
| `ea2c6a70` | 2021-11-02 | support android 12 | already present | compile/target 34, mqtt android 1.2.0 |
| `ca876858` | 2021-08-31 | fix issue progress upload not working when enableLog is false | already present | `CountingFileRequestBody` only skips the first writeTo (the logging one) when `isEnableLog()` |
| `c7178a23` | 2021-08-12 | handle close realtime connection without affecting sync interval 30s and bump up version 1.3.33 | already present | `QiscusSyncTimer` keeps scheduling sync whether realtime is open or closed |
| `203cd50b` | 2021-08-09 | remove feature audio record and bump up version buildIn 2.31.0 | not relevant | chat/ only |
| `575ff5f8` | 2021-08-03 | bump up version qiscusCore 1.3.32 | not relevant | version bump only |
| `c94f9514` | 2021-07-27 | remove unused manifest in library QiscusCore | already present | V3 manifest has no RECORD_AUDIO/CAMERA/LOCATION |
| `99f6184b` | 2021-07-27 | implement feature open and close realtime connection (manually) | already present | `openRealtimeConnection`/`closeRealtimeConnection`/`getStatusRealtimeEnableDisable` + pusher guards |
| `f2d406d7` | 2021-07-27 | update jupuk version | already present | jupuk 1.5.5 (newer) |
| `9e191fae` | 2021-06-23 | Update README.md | not relevant | README only |
| `86924125` | 2021-06-22 | update firebaseMessaging v22.0.0, and firebaseCore : 19.0.0 | already present | firebase 21.1.1/23.1.2, `FirebaseMessaging.deleteToken()` |
| `26fdcc89` | 2021-06-21 | set timer to null when stop service and add handler in service | already present | `QiscusSyncTimer.stopSync()` nulls the timer inside try |
| `7063660f` | 2021-06-16 | fix issue get runtimeException on stop service | not relevant | V3 has no sync service to stop |
| `e9ec079f` | 2021-05-03 | Update README.md | not relevant | README only |
| `0f59b81b` | 2021-04-29 | bump up version buildIn 2.30.20 and chat core 1.3.30 | not relevant | version bump only |
| `a3887c79` | 2021-04-29 | remove manage external storage in manifest | already present | no MANAGE_EXTERNAL_STORAGE in the V3 manifest |
| `bddd2724` | 2021-04-29 | update jupuk version 1.4.2 for remove manage external storage in manifest | already present | jupuk 1.5.5 (newer) |
| `058ed5c4` | 2021-04-29 | handle VN in some case cant start recording | not relevant | chat/ audio recorder only |
| `c3a3a06c` | 2021-04-27 | Support android 10 & 11 when access media file (download / upload) | already present | `QiscusFileUtil` uses app-specific dirs on API 29+ |
| `38bd58f6` | 2021-04-22 | Update proguard-rules.pro | not relevant | app/ proguard only |
| `3f8be0a4` | 2021-03-30 | Update README.md | not relevant | README only |
| `6bfbc1ee` | 2021-03-30 | remove duplicate manifest | already present | RECEIVE_BOOT_COMPLETED declared once |
| `7847a5e0` | 2021-03-30 | migration library from bintray to artifactory and add new param in getFileList | already present | artifactory publishing, getFileList params |
| `025d9230` | 2021-01-25 | update readme | not relevant | README only |
| `9445a15f` | 2021-01-25 | handle android 30 when save local storage and bump up version 1.3.27 | already present | `QiscusFileUtil` storage handling for API 30 |
| `a78bc4f5` | 2021-01-25 | implement feature edit message | already present | `updateMessage`, `QMessageUpdateEvent`, `/update` topic |
| `7efbc37c` | 2020-12-16 | prevent crash when change network connection before client setupAppID | not relevant | V3 has no network state receiver |
| `82365439` | 2020-12-01 | prevent crash in logger when no message | already present | `QiscusErrorLogger` catches NullPointerException |
| `8b1efeab` | 2020-11-20 | implement feature roomType when call api getAllChatRooms and bump up version 1.3.24 | already present | `room_type` in getAllChatRooms |
| `1b85ac70` | 2020-11-03 | update gradle 4.1.0 | already present | AGP 8.5, version header from BuildConfig |
| `f52bb3ba` | 2020-10-12 | bump up version 1.3.22 | not relevant | version bump only |
| `6ccb976b` | 2020-10-12 | fix crash null when getToken and getEmail | already present | null-safe `QAccount.getToken` |
| `ffe6e880` | 2020-10-09 | prevent crash if client not setup fcm or using other lib | already present | IllegalStateException caught around FirebaseMessaging |
| `cd1bb83d` | 2020-10-09 | update readme | not relevant | README only |
| `bb01a9c1` | 2020-10-09 | bump up version 1.3.21 | not relevant | version bump only |
| `07189cd1` | 2020-10-09 | change remove token from null to empty string and prevent failed login when configureFCM in sdk | already present | token reset to "" and synchronous FCM configuration |
| `d3184353` | 2020-10-09 | implement api getRoomUnreadCount() | already present | `getRoomUnreadCount` |
| `48d34a58` | 2020-09-23 | bump up version 1.3.20 | not relevant | version bump only |
| `2b547cb3` | 2020-09-23 | fix crash timer | already present | `QiscusSyncTimer` try/catch + cancel/purge |
| `0cf3c0e1` | 2020-08-25 | bump up version 1.3.20-rc.2 | not relevant | version bump only |
| `fd0b9112` | 2020-08-25 | prevent sent message type reply from system_event | ported in this PR | `postComment`/`sendMessage` refuse a reply to a system_event message |
| `84d2e430` | 2020-08-12 | add param room_type in search message and bump up version 1.3.20-rc.1 | already present | `room_type` in searchMessage |
| `1fafadc3` | 2020-08-03 | update readme and index .md | not relevant | README only |
| `370e57bc` | 2020-08-03 | bump up version 1.3.19 | not relevant | version bump only |
| `3a48fedc` | 2020-08-03 | add extras user in api rooms_info, and fix userId in searchMessage | ported in this PR | member extras and searchMessage userId were present; ported: actor extras in deleteComments/deleteMessages |
| `b845e6b7` | 2020-07-30 | add file_type params in getFileList | already present | `file_type` in getFileList |
| `2d95207b` | 2020-07-30 | update readme for chat sdk version | not relevant | README only |
| `10e28bbe` | 2020-07-29 | bump up | not relevant | version bump only |
| `a57de9ce` | 2020-07-27 | fix user presence timestamp | already present | presence timestamp `* 1000L` |
| `e3db3e7f` | 2020-07-22 | update readme QiscusCore version | not relevant | README only |
| `efb6e318` | 2020-07-22 | update sample repo | not relevant | README only |
| `497c114a` | 2020-07-17 | update default mqttLB url | already present | default MQTT LB url realtime-lb |
| `af3a8307` | 2020-07-17 | bump up version 1.3.17 and change default realtime to jogja | not relevant | default broker; V3 has its own default (realtime-bali) and /config overrides it |
| `1eb3d005` | 2020-07-17 | change flow sync and syncEvent, make sync first, before call syncEvent | ported in this PR | sync_event runs after the comment sync completes |
| `64d97795` | 2020-07-17 | update params and api url getFileList  and searchMessage from backend | already present | file_list/search endpoints and params |
| `d940a8d0` | 2020-07-07 | Update SDK version in readme | not relevant | README only |
| `bbe535c4` | 2020-07-07 | fix param rooms_id using string and bump version 17-beta.2 | already present | room ids sent as strings |
| `97499b62` | 2020-07-07 | bump up version 1.3.17-beta.1 | not relevant | version bump only |
| `198538e3` | 2020-07-07 | implement feature searchMessage and getFileList | already present | `searchMessage`/`getFileList` + parsers |
| `ced91c13` | 2020-07-03 | roleback using jsonObject for userExtras in comment | ported in this PR | model/parsing present; DB persistence ported with 8a11f6ff (`user_extras` column, db v20) |
| `4a209d85` | 2020-07-03 | update db to 19 for migration | not relevant | repairs V2's broken 17->18 schema, which V3 never had |
| `f200e463` | 2020-07-02 | fix nameValue pairs in getAccount() and fix migration db | not ported (deferred) | MQTT `user_extras` present. Not ported: manual JSON save/load of the cached account (V3 stores `QAccount` with Gson); changing the stored format needs a migration of existing installs |
| `eb11230c` | 2020-06-25 | make sure the timer reference is null | already present | timer reference set to null |
| `dd8cfd38` | 2020-06-16 | bump up version 1.3.16 | not relevant | version bump only |
| `5a421837` | 2020-06-16 | prevent crash when connect realtime | already present | `buildClient()` falls back on NullPointerException |
| `8a11f6ff` | 2020-06-16 | implement userExtras in comment | ported in this PR | `user_extras` column in the comments table (db version 20, `qiscus.db_from_19_to_20.sql`); messages read from the db no longer get the message extras as sender extras |
| `7f876d8e` | 2020-06-09 | bump up version 1.3.15 | not relevant | version bump only |
| `c93a841b` | 2020-06-09 | fix check style | not relevant | formatting only |
| `69d8a86a` | 2020-06-09 | improve enable realtime from appConfig | ported in this PR | config-driven realtime start was present; ported: `restartConnection()` disconnects a live MQTT connection when /config disabled realtime |
| `081974fd` | 2020-04-21 | bump up version 1.3.14 | not relevant | version bump only |
| `0a02cbca` | 2020-04-21 | set to public  for api getUserPresence | already present | `getUsersPresence` public |
| `ab568cc5` | 2020-04-20 | change Qiscus Account parser to manual parsing | not ported (deferred) | parser side present; `LocalDataManager.getAccountInfo()` still Gson, same deferral as f200e463 |
| `9bd21b2b` | 2020-04-17 | update sample repo | not relevant | README only |
| `a9438be6` | 2020-04-15 | bump up version 1.3.13 | not relevant | version bump only |
| `9fda811a` | 2020-04-15 | fix checkstyle | not relevant | formatting only |
| `c0698d94` | 2020-04-15 | increase version okHttp for fix issue crash | already present | okhttp 4.11.0 (newer) |
| `332a88c8` | 2020-04-15 | remove unused logger | already present | log removed |
| `5943b114` | 2020-04-15 | change default broker mqtt Url | not relevant | default broker superseded (V3 default realtime-bali) |
| `f7b6c43e` | 2020-04-15 | implement feature getUserPresence and add header when call mqttBaseUrl | already present | `getUsersPresence`, LB client with headers |
| `0a83839c` | 2020-03-31 | implement feature join and leave channels | already present | join/leave channels |
| `ccd3aec3` | 2020-03-24 | handle crash okhttp | ported in this PR | `QiscusAndroidUtil.isValidUrl` for base_url/broker_lb_url from /config, Retrofit rebuild guarded |
| `cd81401c` | 2020-03-17 | bump up version 1.3.12 | not relevant | version bump only |
| `ae5dbd05` | 2020-03-13 | remove unused libs and remove some code | already present | unused libs and realtime check removed |
| `230a66f4` | 2020-03-13 | add function to stop sync service and remove realtime checker | not ported (deferred) | realtime checker removal present. Not ported: public `stopSyncService()`/`startSyncService()`; the V3 flag is static (shared by all app ids) and `QiscusSyncTimer` has no stop API, so this needs a per-instance API design |
| `b7a65c39` | 2020-03-10 | bump up version 1.3.11 | not relevant | version bump only |
| `85262521` | 2020-03-06 | Revert "change to default appID and defaultUser sample" | not relevant | app/ sample only (reverts dd63d75c) |
| `81884c5b` | 2020-03-06 | improve api load_comment handle messageID = 0 | ported in this PR | 0 -> null was present; ported: `last_comment_id` is a `Long` (the primitive threw NPE on 0) + overloads without message id |
| `37d7e2aa` | 2020-03-05 | add feature getChannels and getChannelsInfo | already present | `getChannels`/`getChannelsInfo` |
| `dd63d75c` | 2020-03-02 | change to default appID and defaultUser sample | not relevant | app/ sample only, reverted by 85262521 |
| `d9cd7678` | 2020-02-27 | update version | not relevant | README only |
| `92741730` | 2020-02-26 | bump up 1.3.11-beta3 | not relevant | version bump only |
| `167cad91` | 2020-02-26 | fix check style | not relevant | formatting only |
| `6dd3a9fb` | 2020-02-26 | improve firebase and change version to 20.1.0 | already present | firebase versions newer in V3 |
| `43854ee4` | 2019-12-20 | Update README.md | not relevant | README only |
| `aaf1c3b5` | 2019-11-20 | update chat SDK version | not relevant | README only |
| `8e2ae2df` | 2019-10-31 | Update README.md | not relevant | README only |
| `753b14f4` | 2019-10-31 | merge from develop | already present | API names from develop present in V3 QiscusApi/QiscusPusherApi/QiscusCore |
| `6a6395c4` | 2019-05-08 | Fix returning null when fetching chat room by Id from db | already present | `getChatRoom(long)` returns the room (close in catch, no finally return) |
