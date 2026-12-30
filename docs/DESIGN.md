# Design rules

Oriel looks and feels like an iOS app, modelled on [BitChord](https://github.com/kushagrasinghx/BitChord):
liquid glass, a floating tab bar, large titles, grouped lists, sheets and press-and-hold menus.
The bar is BitChord's feel and seamlessness: nothing jumps, nothing flashes, everything follows
the finger. A change that looks like Material, or like Android's YouTube app, isn't merged until
it looks like iOS.

Every visual change needs screenshots in the pull request, dark and light (see "Proof" below).

## Layout

- Page gutter is `PAGE_GUTTER` (16dp); pages of cards use `FEED_GAP` (8dp) at the sides and between
  cards alike. Don't invent other side margins.
- **Videos are cards** (`FeedCards.kt`) that belong to their picture: the panel under it takes a quiet
  shade of its colours (`CardTint.kt`) and the picture dissolves into it. One card at three sizes
  (`CardSize`), picked by the feed's layout. `Mosaic.kt` pairs videos into rows and keeps the pairs
  it made, so a feed that grows or loses a video doesn't reshuffle. Pinch a feed to change its density.
- Home has no title: its topics are a glass bar pinned at the top (`TopicBar`).
- Tab roots use a **large title** that collapses into the bar on scroll; pushed pages get a back
  chevron and a centered title. Use `PageScaffold`; don't build page chrome by hand.
- **Settings is one page of tiles** (`SettingsHub.kt`), each showing its setting as the thing itself (the
  feed in miniature, the parts skipped) and opening a sheet (`SettingsPanes.kt`). No long vertical
  pages, no wall of identical glyphs. A new setting goes in the sheet it belongs to
  (`SettingsSection`), not on the hub.
- Choices that cover part of the screen are **sheets** (`OrielSheet`): a floating card of panel glass
  (`glassSurface(panel = true)`) with a grabber and a `SheetTitle`, the page dimmed behind it. Their
  insides come from `SheetRows.kt`: `SheetSwitch`, `SheetRow`, `SheetUnfold` (a choice that opens in
  place), `ChoiceChip`, `SheetLabel`, `SheetNote`, `SheetActions`. Rows are parted by hairlines, with
  no boxes inside the box; text comes first and a glyph only where it says something.
  `SettingsGroup`/`SettingsRow` remain for tables of facts.
- A sheet is drawn in the app's own window (`SheetLayerHost`). Don't open a `Dialog` or `Popup` for
  anything that animates in: a new window costs several frames as it opens and again as it closes.
- **Never put glass inside content its own backdrop records**: it samples itself and crashes the
  renderer. Glass goes beside the recorded content, as in `PageScaffold` and `WatchContent`.
- Every glass surface has three modes: Liquid glass on (lens, rim light), off (frosted: a plain
  blur and a hairline), and Reduce transparency (solid). What's chosen on a bar lies under a second
  lens (`glassSurface(lens = …)`), moved without recomposing.
- Pages take their light from what they show (`Ambient.kt`), brightest at the top and gone as it scrolls.
  The watch page is lit by its video the same way: what's said about it sits on the page itself, not in grey boxes.
- **The watch page** reads down: title, channel, how many watched with the first line its author says
  of it, its chapters as pictures, a comment, what's next. What can be done with the video is on its own dock
  (`ActionsDock.kt`). The description, its transcript, the comments and a stream's live chat open as panels under the picture, which plays on (`AboutVideo.kt`,
  `Transcript.kt`, `Comments.kt`, `LiveChat.kt`). Panels are for reading: mostly opaque, body text at 23sp lines, replies in place; those that name a moment can follow the video. Writing one is a single line at the panel's foot (`CommentWriter.kt`), which rides on the keyboard.
- Confirmations are alerts (`AlertSpec`), not Material dialogs. Item actions are press-and-hold menus
  (`HeldContextMenu`) or the ⋮ sheet. A notice is a glass pill above the dock.
- Losing the connection never takes a page away: what's loaded stays, a notice says so once, and whatever
  shows "Try again" asks again by itself when YouTube answers (`Resume.kt`).
- Nothing scrolls under a status bar or the tab bar without the glass treatment; use the scaffold's insets.
- The tab bar is icons only, a pill centred above the bottom edge with the search circle beside it;
  each tab's name is its content description. While the reader scrolls on down a page it folds to
  the current tab's circle and the search circle at the two edges, and opens as they scroll up or tap it
  (`DockState`); without liquid glass and motion it only shrinks a little. With them, search opens as a field
  in the bar: drag the search circle left and it opens exactly as far as the finger goes, the page sliding in
  with it; drag the back circle right to push both out again (`SearchPull.kt`). Buttons follow a finger, they don't stretch after it.
- **Search** reads up from its field: the last search, or the words being typed, sit nearest to it
  (`SearchDeck.kt`), over the page's own light in the accent, which swells as the field is taken up.
- **Shorts** are a stack (`ShortsStack.kt`): the next slides over the one left, which sinks back under it
  and keeps its last frame until it's out of sight. The next plays from the moment the finger lifts.
  The picture fills the page from edge to edge, standing on the dock and losing at most about 3% off each
  side (`ShortFrame.kt`); what's left above and below carries it on, mirrored and soft, never black
  (`ShortSpill.kt`). Its channel, sound and one line of title lie over it on a shade; a tap on a longer title
  opens the rest.

- The collapsed player is a bar on the tab bar (`MiniBar.kt`), which tucks in between the circles when the
  tab bar folds. The picture keeps one size and is only moved there, in its layer. A floating window
  is the other choice, in Settings.

## Touch

- Every tappable thing has a hit area of at least **44dp**, even when it's drawn smaller. Grow the
  touch area, not the visual (an outer `Box` with the clickable, or `minimumInteractiveComponentSize()`).
- Every tap gives feedback: a press scale or dim (as `FilterChip` and `ActionTile` do), and the
  matching haptic from `rememberHaptics()` (`Tap`, `Select`, `ToggleOn/Off`, `Expand`…). No Material
  ripples on iOS-style surfaces.
- Gestures follow the finger the whole way and settle with a spring at the finger's speed:
  dragging sheets, the player, panels, reorder handles. A gesture that does nothing until release,
  then jumps, is a bug.
- Every gesture has an accessible equivalent (a button, a custom accessibility action, or a menu item).
- **Fullscreen**: up draws what's next over the picture (`FullscreenNext.kt`), down leaves, sideways seeks with the
  scrubber's preview. Up and down at the sides set brightness and volume only when that's switched on (`FullscreenDrags.kt`).

- **Player controls** share one set of margins (`ControlSpace`) and one surface, `playerGlass()`, tinted from the
  video's picture. Speed is a ruler wherever it's set (`SpeedRuler.kt`); a hold turns the same one. What a gesture
  already does gets a button only while TalkBack explores by touch. Settings and chapters open beside a wide fullscreen
  picture, and from below everywhere else (`PlayerPanel.kt`), and anything that can be undone says so in one place
  (`ControlNotice.kt`). Time runs left to right in every language.

## Motion

- Use the springs in `ui/theme/Motion.kt` (`SheetSpring`, `PlayerSpring`, `GlassSpring`,
  `MenuSpring`) and `EaseOutCubic`. Don't introduce new curves without a reason in the PR.
- Wrap animation specs in `motion(...)` / `fade(...)` so **Reduce motion** turns them into snaps.
- Pushes slide like iOS (whole page from the right, the old page drifts left and dims), and
  tabs slide the same way in the bar's order, from either side; Search is the last of them. Don't add Material shared-axis or fade-through transitions.
- Animate in the draw or layout phase where possible (`graphicsLayer`, layout lambdas), never by
  recomposing every frame. Read fast-changing state (scroll offsets, playback position, drag
  offsets) inside `graphicsLayer {}`, `drawBehind {}` or `Modifier.layout {}`, or derive the one
  thing composition needs from it.
- Never clip something large to a curve that changes by the frame (a layer's `shape`, `clipPath`): each
  frame makes and uploads a mask that size. `clipRim` cuts only the rim; plain rounded rects are fine as they are.
- An icon that changes on a button that stays is a `SwapIcon`; one that's turned on is a `FillIcon`
  or a filled `DockAction`; a mark or button that comes and goes takes `popIn()`. List rows take
  `feedItem()`, which also raises them into place where they follow placeholders.
- The tabs' pages are kept (`TabDeck.kt`), so switching to one or going back to it builds nothing. What a tab's page
  does over time belongs in `repeatOnLifecycle(STARTED)`: it's composed while away, too.
- Nothing that arrives on a transition is composed whole in one frame: pages build from the top
  (`PageScaffold`), and the watch page in steps.

## Type, colour, icons

- Titles in Hanken Grotesk (`Hanken`), text in Inter (`Inter`), through `MaterialTheme.typography`; don't set font families
  inline. Titles are heavier and tighter, as iOS's are.
- Colours come from the theme and `themePalette()`. Primary is white on dark and black on light,
  not a brand colour; red is for LIVE and destructive actions only. Support dark and light; test both.
- The **accent** (`accent()`, chosen in Settings, coral by default) marks state:
  a switch that's on, the tick on a choice, watch progress, an unread dot, and it colours the
  wash behind a page with no picture to take light from. Buttons, chips and the tab bar stay primary;
  tiles never take it. Over a video or artwork use `accentOnMedia()`. The player's scrubber stays
  white, since SponsorBlock's segment colours share its track.
- Icons: the SF-style line glyphs in `Glyphs.kt` first, then Material Rounded through `OrielIcons`.
  Never Material Filled/Outlined/Sharp mixed in, never YouTube's own icons.
- Glass: use the shared glass modifiers; it must degrade cleanly when Liquid glass is off and
  when Reduce transparency is on.

## Accessibility

- Every icon-only control has a content description. Selected and on/off states are announced
  (`selected`, `toggleable`, `Role`), not only drawn.
- Text respects the system font size; don't fix heights that clip larger text.
- Contrast: text on glass or on video gets a shade or scrim, as the Shorts overlay does.

## Proof

Run the screenshot tests (`./gradlew :app:testDebugUnitTest -Proborazzi.test.record=true`); images
land in `app/build/screenshots/`. Attach the before and after for every screen you touched, in dark
and light, to the PR. Add a screenshot test for any new screen or state.
