# ChatDeck 1.5 Android interface

The chat, history, Library and settings share a neutral light and dark theme. ChatDeck follows the system theme on a fresh install. In chat, the header opens the model switcher, and the composer’s plus button opens attachments, saved prompts and web search. The sidebar opens Library, which brings together bookmarks, prompts and image history.

## Screens

| New chat | Conversation | Chat history |
| --- | --- | --- |
| <img src="../screenshots/welcome.webp" width="220" alt="New chat and prompt starters"> | <img src="../screenshots/chat.png" width="220" alt="Dark theme with a formatted reply"> | <img src="../screenshots/drawer.png" width="220" alt="Search, pinned chat and recent conversations"> |

| Photo attachments | Library | Settings |
| --- | --- | --- |
| <img src="../screenshots/attachments.webp" width="220" alt="Photo previews above a draft"> | <img src="../screenshots/library.webp" width="220" alt="Bookmarks in Library alongside the Prompts and Images tabs"> | <img src="../screenshots/settings.webp" width="220" alt="Settings grouped by task"> |

[Quick model switcher](../screenshots/model-switcher.webp) · [Scheduled prompts](../screenshots/scheduled-prompts.png) · [Image history](../screenshots/images.png)

On a 320 dp-wide phone at 150% system text, the caption gets the full composer width, Settings values move below their labels, and the drawer keeps a calendar shortcut beside Settings. [Photo composer](../screenshots/attachments-large-text.webp) · [Settings](../screenshots/settings-large-text.webp) · [Usage](../screenshots/usage-dark.webp)

## UX audit follow-up

The numbers below correspond to the 17 findings from the 1.4.3 review.

| Finding | Behavior to verify in 1.5 |
| --- | --- |
| 1. Model selection for attachments | The picker and sender account for captions, documents and earlier messages. An image-only model can handle a photo-only request. A retained caption or text reply also requires Text. |
| 2. Media context estimates | Retained media shows an unknown token cost. The meter avoids showing a misleading fraction of total capacity. |
| 3. Pasted prompts | Saved prompts, scheduled prompts and image prompts flag oversized input before submission and allow editing. |
| 4. Rotation during setup | A custom provider or model edit survives rotation. Credential-bearing fields stay in memory. |
| 5. Backup scope | The export screen lists what the ZIP includes and excludes, and opens image history for separate export. |
| 6. Narrow model picker | The chat header opens a compact sheet of compatible models. The full provider catalog remains available, with a labeled Settings icon beside the title. |
| 7. Usage tabs | The tab labels fit or scroll when the phone is narrow or the user enlarges the system font. |
| 8. Schedule actions | Run and view-result actions stay visible. Secondary and destructive actions are in the overflow menu. |
| 9. Image Studio references | Each selected reference photo has a visual thumbnail and its own remove action. |
| 10. Inspecting photos | Tapping a chat photo opens a fullscreen viewer with pinch, pan, zoom buttons and reset. |
| 11. Bookmark previews | Saved text has a clean excerpt. Attachment bookmarks show a thumbnail or filename. |
| 12. Returning to a list | Opening a bookmark, scheduled result or linked request preserves the originating destination for Back. |
| 13. History selection | Filtering or rotating preserves selected chat IDs. The bulk action shows the total. |
| 14. Find in chat | Previous and Next traverse individual occurrences, including repeated terms within one reply. |
| 15. Task scope | The Chat tasks screen identifies current replies, title generation and compaction. |
| 16. Failed requests | The log displays a specific safe reason when available and links to the originating chat or schedule when it still exists. |
| 17. Speech recovery | If Android speech initialization fails, Speech settings offers Retry and device settings. |

## Verification

The Android API 34 screenshot runs use sample conversations, a sample model catalog and sample usage. They render the production Compose screens in light and dark themes. The phone layouts cover 393 dp at default text size and 320 dp at 150% system text.

The build passed all 237 unit tests and Android lint reported zero errors. Separate interaction checks imported a photo, opened the viewer, zoomed to the limit, reset the image and closed it. They also opened an attachment bookmark and added and removed an Image Studio reference.

A navigation check searched each Library tab, opened a bookmarked turn, and used Android Back to return to the same search and scroll position. Settings checks opened Assistants, Web search, Speech and About from their rows and returned from each screen.
