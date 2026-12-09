# ChatDeck UI review

This gallery covers all 17 app destinations, the chat drawer, the tabs in Images and Usage, and the editors shown below. Select a screenshot to inspect the text at full resolution. The model names, prices, prompts, conversations, and activity are sample data created for the review.

## What changed

| Area | Problem found | Change |
| --- | --- | --- |
| Chat and history | First use offered competing setup actions. Toolbar actions displaced the conversation title on phone screens. Icon actions were hard to identify, and narrow drawer controls crowded one another. | The composer takes a new user straight to API key setup. The phone toolbar keeps search visible and groups export and new chat in an overflow menu. Shared icon buttons have long-press labels and 48dp touch targets. Drawer actions adapt to the available width. |
| Models and providers | Selected and unselected treatments looked alike. Providers continued to show setup instructions after a connection was available. | Model selection has a visible outline and a selected state for accessibility services. Connected providers come first. Provider actions wrap below the name on narrow screens or at large font sizes. |
| Assistants and saved prompts | Empty and filtered libraries offered little direction. Back could lose work in an editor. | Assistants and prompts have searchable lists and actionable empty states. Editors offer a choice when leaving unsaved changes. Template values survive configuration changes in regular chats and stay in memory in private chats. |
| Images | Back could leave the workspace during multiselect. Reusing an image could replace a draft, and history could briefly look empty while loading. | Back exits selection first. Replacing a draft and deleting images require confirmation. Saving a selected image can continue after returning from the Android file picker. An empty history offers a shortcut to Create. |
| Scheduled prompts | A user could leave an edited schedule accidentally. Changing a prompt could reset the timing of a recurring schedule. | Leaving a changed schedule opens a discard dialog. Editing the content keeps existing run times. The editor explains unavailable models and checks the chosen time when scheduling a new run. |
| Settings, appearance, and speech | Returning from a detail screen could lose the settings scroll position. Some option labels were much easier to hit than their controls. | Back restores the previous position. Font, theme, and playback controls use selectable rows. Appearance previews reflect the chosen text size. |
| Usage, backup, and activity | Chart intervals required precise taps. Feedback from file operations could appear offscreen. Notification actions could lead to a permission prompt the system would no longer show. | The usage chart has previous and next interval controls. Backup status appears near the controls and is announced to accessibility services. Active tasks and schedules link to Android notification settings when permission needs to be changed there. |
| Chat export and context | Fixed rows in dialogs left little room at large text sizes. Android activity recreation could interrupt a pending export. | Export options wrap, message labels toggle their checkboxes, and long context details scroll. Saving an export stages its contents in app-private cache while Android opens the destination picker. |

## Before and after

Both columns use the same 393dp phone width and the same sample data. The left column was rendered from commit `24dc981`.

[![Nine screens before and after the review](comparison.jpg)](comparison.jpg)

## Capture conditions

The gallery uses Robolectric native graphics on Android API 34 to render ChatDeck’s Jetpack Compose screens. The fixture supplies local data and selects each route. The standard app viewport is 393 × 852dp. The two narrow captures use 320 × 740dp and a 150% Android font scale. The dark chat uses ChatDeck’s 26sp text setting. The screenshots show app content. Android supplies the keyboard, notification prompt, and file picker separately.

## Verification

The debug and unsigned release APKs built successfully. All 154 project unit tests passed. Android lint reported zero errors and six warnings.

An independent Android API 34 walkthrough opened the app at its normal entry point, activated 47 visible controls, and made 31 screen assertions across all 17 destinations. It verified that the first-use action opens Providers, checked both outcomes of leaving an edited appearance setting, opened the provider catalog, switched through all three usage tabs, returned from empty image history to Create, and opened and closed the schedule editor. These checks used the production source with the Android runtime supplied by Robolectric.

The main text, secondary text, filled action labels, and selected-container text were checked against their assigned surfaces in both themes. The lowest contrast among the ten pairs was 5.45:1.

An Android 9 AOSP emulator also installed and launched the debug app. An Android system ANR blocked further navigation on that emulator. The launch capture predates the final first-use action change. [Android 9 launch capture](android-9-launch.webp)

Testing used local example data. Live provider billing, hardware camera and speech behavior, screen-reader audio, and device-specific file pickers still need hands-on device coverage.

## Screenshots

### First use

On a fresh install, the composer opens provider setup directly. With a connected provider, it offers model selection.

<a href="screens/first-use.webp"><img src="screens/first-use.webp" alt="A new chat with Add API key as the composer action" width="220"></a>

### Chat and libraries

| New chat | Conversation | Export chat |
|---|---|---|
| <a href="screens/launch.webp"><img src="screens/launch.webp" alt="New chat" width="220"></a> | <a href="screens/chat.webp"><img src="screens/chat.webp" alt="Conversation" width="220"></a> | <a href="screens/chat-export.webp"><img src="screens/chat-export.webp" alt="Export chat" width="220"></a> |

| Chat history | Bookmarks | Saved prompts |
|---|---|---|
| <a href="screens/drawer.webp"><img src="screens/drawer.webp" alt="Chat history" width="220"></a> | <a href="screens/bookmarks.webp"><img src="screens/bookmarks.webp" alt="Bookmarks" width="220"></a> | <a href="screens/saved-prompts.webp"><img src="screens/saved-prompts.webp" alt="Saved prompts" width="220"></a> |

| Template preview | Assistants |
|---|---|
| <a href="screens/template-fill.webp"><img src="screens/template-fill.webp" alt="Template preview" width="220"></a> | <a href="screens/assistants.webp"><img src="screens/assistants.webp" alt="Assistants" width="220"></a> |


### Models and connections

| Model picker | Selected model | Model details |
|---|---|---|
| <a href="screens/model-picker.webp"><img src="screens/model-picker.webp" alt="Model picker" width="220"></a> | <a href="screens/model-selected.webp"><img src="screens/model-selected.webp" alt="Selected model" width="220"></a> | <a href="screens/model-details.webp"><img src="screens/model-details.webp" alt="Model details" width="220"></a> |

| Models | Providers | Provider catalog |
|---|---|---|
| <a href="screens/models.webp"><img src="screens/models.webp" alt="Models" width="220"></a> | <a href="screens/providers.webp"><img src="screens/providers.webp" alt="Providers" width="220"></a> | <a href="screens/provider-models.webp"><img src="screens/provider-models.webp" alt="Provider catalog" width="220"></a> |

| Web search |
|---|
| <a href="screens/web-search.webp"><img src="screens/web-search.webp" alt="Web search" width="220"></a> |


### Images and schedules

| Create an image | Image history | Scheduled prompts |
|---|---|---|
| <a href="screens/images.webp"><img src="screens/images.webp" alt="Create an image" width="220"></a> | <a href="screens/images-history.webp"><img src="screens/images-history.webp" alt="Image history" width="220"></a> | <a href="screens/scheduled-prompts.webp"><img src="screens/scheduled-prompts.webp" alt="Scheduled prompts" width="220"></a> |

| Schedule editor |
|---|
| <a href="screens/schedule-editor.webp"><img src="screens/schedule-editor.webp" alt="Schedule editor" width="220"></a> |


### Preferences and data

| Settings | Appearance | Speech |
|---|---|---|
| <a href="screens/settings.webp"><img src="screens/settings.webp" alt="Settings" width="220"></a> | <a href="screens/appearance.webp"><img src="screens/appearance.webp" alt="Appearance" width="220"></a> | <a href="screens/speech.webp"><img src="screens/speech.webp" alt="Speech" width="220"></a> |

| Back up and restore |
|---|
| <a href="screens/backup.webp"><img src="screens/backup.webp" alt="Back up and restore" width="220"></a> |


### Usage and activity

| Usage overview | Estimated spend | Request log |
|---|---|---|
| <a href="screens/request-activity.webp"><img src="screens/request-activity.webp" alt="Usage overview" width="220"></a> | <a href="screens/spend.webp"><img src="screens/spend.webp" alt="Estimated spend" width="220"></a> | <a href="screens/request-log.webp"><img src="screens/request-log.webp" alt="Request log" width="220"></a> |

| Active tasks |
|---|
| <a href="screens/active-tasks.webp"><img src="screens/active-tasks.webp" alt="Active tasks" width="220"></a> |


### Dark mode and large text

| Conversation with 26sp chat text | Dark appearance preview | Providers at 150% system font size |
|---|---|---|
| <a href="screens/chat-dark-large.webp"><img src="screens/chat-dark-large.webp" alt="Conversation with 26sp chat text" width="220"></a> | <a href="screens/appearance-dark.webp"><img src="screens/appearance-dark.webp" alt="Dark appearance preview" width="220"></a> | <a href="screens/providers-compact-150.webp"><img src="screens/providers-compact-150.webp" alt="Providers at 150% system font size" width="220"></a> |

| Settings at 150% system font size |
|---|
| <a href="screens/settings-compact-150.webp"><img src="screens/settings-compact-150.webp" alt="Settings at 150% system font size" width="220"></a> |
