# Native daily screen: verified APP 3.0.1 baseline

This checkpoint rebuilds the daily-todo screen with Android Java Views. It does not
load the old HTML in a WebView, claim other-page visual parity, install an APK, or
change production records.

## Reference and comparison

The source is the verified deployed b242cd573ab05c2fae2d5af779d7275ca45c20ad frontend
under `reference-301/deployed-b242/public`, not the 951a0a1 branch frontend or the
rejected recent native render. The original 720 × 1570 phone photograph is
`reference-301/screenshots/639430b09a7c9d16a56e650f38318a5a.jpg` in the surrounding
workspace. The initial conversion assumption is 720 phone pixels ≈ 360 dp.

- Header: left workbench title and right circular gear. The separately rejected
  outer native 好多鱼 / 更多 row and routine synchronization badge stay removed.
- Page title: visible 每日待办, 26 sp, with the final mobile 24 dp top inset,
  48 dp heading area and 22 dp bottom spacing.
- Card: one continuous white 54% native drawable with a white 85% edge, 22 dp
  corners, 16 dp page margins and 16/20 dp inner horizontal/vertical insets.
- Date/actions: 今天 · YYYY-MM-DD on the left; 日历 / 管理常用 on the right.
- Entry: inline native EditText and 添加 button, 50 dp minimum height, 8 dp gap,
  12 dp input/button corners and the deployed accent #A44E38.
- Common items: real local templates, 14 dp chip corners, 8 dp gaps, and a smaller
  indivisible 今日已添加 status. At 320 dp the whole status can move to a second
  line. The current two equal-width columns reproduce the photographed phone
  arrangement. The web source uses intrinsic-width flex-wrap, so identical width
  behavior for every possible template label is not claimed.
- Completed items: native 完成后 selector, circular 22 dp marks in 48 dp touch
  targets, strike-through or hidden view, and dividers except after the last row.
  Checkbox changes retain item order, matching the old list.
- Bottom navigation: 待办 / 碎碎念 / 备忘录 / 提醒 / 图文, 76 dp bar height.
  The 图文 tab explicitly discloses that old data-overview/article-detail pages
  have not yet been ported to this native entry. It does not silently relabel
  the newer review or AI readers.

The backdrop uses the b242 130-degree palette, radial layers and final
rgba(249,247,245,.33) mobile-shell overlay. Android font metrics and native shader
rendering are not claimed to be pixel-identical to the original phone/WebView.

## Native structure and local behavior

A vertical native root owns the 64 dp workbench header, one ListView page and the
fixed bottom bar. A retained ListView header contains the large title, date/actions,
composer, common-item chips and display selector. A single card drawable follows
the page scroll behind controls and rows. No nested scrolling fake web screen is
used. Notes and memo controls remain native and retain their independent drafts;
this checkpoint does not assert their old-screen appearance.

`LocalFeatureRepository` is the catalog owner. Template use commits one normal
core todo, its outbox intent and its historical local association atomically.
Repeated taps and reopening the screen cannot create a second template/date use.
Adding a common item never consumes or replaces text in the ordinary composer.
The manager can create, rename, archive, recoverably delete and restore local
common items without waiting for a server identity or remote template request.

An old `TodoFeatures` completed-mode choice remains effective until the user
explicitly chooses a native-local mode. Creating an unrelated local template does
not implicitly select strike-through. Explicit native preferences survive restart
without overwriting the old remote-preference sidecar, upload consent or scope.
Existing transactional composer saves, copied-draft recovery and per-record
repeated-completion guards remain in place.

## Verification and render limits

`NativeWorkbenchActivityTest` includes 69 isolated checks: native widget events,
a real down/up touch on a quick chip, 320 dp measurement and minimum 44 dp controls,
API 35 system/IME inset dispatch, transactional saves, recreation and copied draft
recovery, repeated completion/use, offline template management, preference fallback
and explicit override, exports, trash and existing native navigation.

The final PNGs are under `validation/native-301-final-renders` in the phase2
workspace, with a JSON receipt beside each. They use real Android `View.draw` and
Skia in Robolectric GraphicsMode.NATIVE with synthetic data only. Receipts record
zero WebViews, the NoActionBar framework theme, root/window inset values and the
lack of actual device acceptance.

The JVM harness deliberately uses manifest=--none, so the UI test launcher now
sets the production AppTheme's framework parent
Theme.Material.Light.NoActionBar before onCreate. The comparison render dispatches
known zero system-bar/cutout/IME insets through the production root listener and
then draws the app-content root. It does not crop the image or remove production
safe-area handling. Separate API 35 tests still exercise nonzero status, navigation
and keyboard insets. These cloud renders are not an emulator/phone screenshot,
real keyboard acceptance, OS notification/background acceptance or signed build.
