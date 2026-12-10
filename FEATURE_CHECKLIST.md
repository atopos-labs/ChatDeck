# ChatDeck feature checklist

This checklist tracks gaps from the [RikkaHub Android 3.3.4 audit](https://github.com/rikkahub/rikkahub/releases/tag/3.3.4) against ChatDeck at `848d1e0`. Check off a feature once it works through its normal entry point in the Android app. For provider-dependent features, verify with a supported provider and check how the app handles an unsupported model.

All 9 P0 and 30 P1 items passed Android app checks. Provider checks used local HTTPS fixtures. The dictation check launched the system recognizer and used a simulated transcription to verify insertion into the draft.

ChatDeck already ships pinning, message search with snippets and jump-to-result, basic Markdown, retry, separate-chat forks, and Light, Dark, and System themes. The checklist covers extensions to those features where applicable. [ChatDeck README](README.md)

## Chat and media

### Attachments

- [x] **P0** Attach images from the gallery and send them to a vision-capable model.
- [x] **P1** Capture and crop camera photos before sending.
- [x] Attach audio and video to compatible Gemini models.
- [x] **P0** Attach files through the Android picker and preview attachments before sending.
- [x] Select multiple photos or files in one picker trip and see the total attachment size before sending.
- [ ] Draw a sketch and attach it to a message.
- [x] **P1** Extract text from PDF, DOCX, PPTX, and EPUB files for model context.
- [ ] Run OCR on images using a configurable OCR model.
- [x] Offer to turn long pasted or composed text into a plain-text attachment.

### Voice

- [x] **P1** Dictate text into the composer.
- [ ] Run a hands-free voice conversation, with an option to keep listening while the AI speaks.
- [x] **P1** Read individual replies aloud and optionally autoplay new replies.
- [x] Choose an Android text-to-speech voice and playback speed.
- [ ] Configure an additional cloud speech provider.

### Message editing and versions

- [x] **P0** Edit a sent user message and generate a new answer from that point in the conversation.
- [ ] Edit an assistant reply, including its reasoning text when available.
- [x] **P0** Delete individual messages.
- [x] **P1** Keep regenerated replies as alternatives and switch between them inline.

### Conversation organization

- [x] **P1** Create, rename, and delete chat folders, and move chats between them.
- [x] Archive or restore multiple chats from the drawer, search the archive, and preserve folders and pins.
- [ ] Move a chat to a different assistant.
- [x] Sort conversations by creation time or latest activity.
- [x] **P1** Select and delete multiple conversations at once.
- [x] Bookmark and unbookmark individual messages and browse them in one place.
- [x] **P1** Index local messages for full-text search with relevance, newest-first, and oldest-first sorting.
- [x] **P1** Filter chat and message search by assistant.
- [x] Find matching messages in the open chat and jump to earlier turns from a prompt outline.

### Composer and background work

- [x] **P0** Save a separate draft for each conversation and restore it after restart.
- [x] Retry temporary failures in chat and scheduled prompts with bounded backoff. Recover an interrupted text reply once and return unsent chat prompts to the draft.
- [x] Save reusable quick messages and insert them into the composer.
- [x] **P1** Generate and regenerate chat titles using an AI model.
- [ ] Generate suggested follow-up questions.
- [ ] Queue messages while a reply is generating.
- [x] **P1** Show active background work in a task panel and surface reply progress in Android notifications.
- [x] Run prompts on a one-time, daily, or weekly schedule, save replies as chats, and notify when they finish.
- [ ] Offer a floating quick-reply overlay during background generation.

### Rich responses and sharing

- [x] **P1** Highlight code syntax and provide code wrapping, collapsing, and line numbers.
- [ ] Render inline and block LaTeX math.
- [ ] Render Mermaid diagrams.
- [ ] Show color swatches for supported color values and highlight quotations in replies.
- [ ] Open a message in a WebView preview.
- [x] **P1** Export an entire chat or selected messages as Markdown or an image.
- [x] **P1** Save or share exports, with options to include timestamps and reasoning.

### Media creation and translation

- [x] Generate images in the image workspace under Library.
- [ ] Add video generation.
- [x] Accept reference images for editing and expose supported aspect ratios.
- [x] Keep an image history with preview, save, share, and bulk deletion.
- [ ] Translate individual chat messages.
- [ ] Add a standalone translator with language selection, history, and copy/share actions.

## Models, assistants, and tools

### Custom providers and model management

- [x] **P0** Create and remove custom providers, enable or disable providers, and edit their base URLs and API paths.
- [x] **P1** Set custom request headers and body fields.
- [x] **P0** Test provider connections independently of sending a chat message.
- [x] **P0** Edit model capabilities, input and output modalities, context limits, and provider-specific options.
- [x] **P1** Favorite and reorder models.
- [x] **P1** Search the model catalog with multiple keywords and refresh it manually.
- [x] Browse each provider’s catalog from provider settings, star models, and see reported capabilities.
- [x] Filter models by Images, Reasoning, Tools, or Favorites and see which models are ready to accept images in ChatDeck.
- [ ] Import provider configurations by QR code.

### Provider-specific integrations

- [ ] Add ChatGPT subscription sign-in and usage display.
- [ ] Add Grok subscription sign-in and usage display.
- [ ] Configure custom provider balance and quota queries.
- [ ] Support Google Vertex AI authentication and Gemini Interactions.
- [ ] Expose Anthropic prompt-cache controls.

### Reusable assistants

- [x] **P1** Create reusable assistant profiles with their own model, system prompt, avatar, background, and tools.
- [x] **P1** Configure temperature, top-p, output limits, reasoning effort, and streaming per assistant.
- [x] **P1** Override assistant settings for an individual conversation.
- [ ] Set separate models and prompts for title generation, follow-up suggestions, translation, OCR, and memory tasks.

### Prompt customization

- [x] Save prompt templates and fill in variables when applying them.
- [ ] Add lorebooks that inject selected context when configured triggers match.
- [ ] Apply configurable regular expressions to input and output.
- [ ] Import SillyTavern character cards.

### Memory and context

- [ ] Store persistent, editable memory with shared and per-assistant scopes.
- [ ] Let an assistant search past conversations through a model tool.
- [ ] Consolidate saved memory manually or automatically.
- [x] **P1** Show context usage against the active model's limit.
- [x] Compact long chats manually or automatically near a known model context limit while preserving recent turns.
- [ ] Show compression checkpoints in the conversation and its message map.

### Web search and tool output

- [x] **P1** Run supported model-native web searches from a chat and display source citations.
- [x] Connect Tavily for external web search with linked sources.
- [ ] Add other external web search providers such as Exa and Brave.
- [ ] Configure a custom JavaScript search service.
- [x] **P1** Show tool calls, results, and elapsed time alongside the reply.
- [x] **P1** Show collapsible reasoning when the provider returns it.

### MCP, skills, and Android tools

- [ ] Connect to MCP servers with authentication and per-tool approval settings.
- [ ] Install reusable assistant skills from ZIP or GitHub and enable them per assistant.
- [ ] Provide assistant tools for JavaScript execution and chart display.
- [ ] Provide assistant tools for clipboard, calendar, and screen-time access.
- [ ] Add an optional Android UI interaction tool through Accessibility.

### Linux and SSH workspaces

- [ ] Create local Linux workspaces with a terminal, file manager, and editor.
- [ ] Mount shared storage and run commands in the background.
- [ ] Connect remote SSH workspaces, including through jump hosts.
- [ ] Give assistants access to files in the selected workspace.

## Data, settings, and Android integration

### Backup, import, and recovery

- [x] **P0** Export and restore local ZIP backups, including saved prompts and templates.
- [ ] Back up and restore through WebDAV.
- [ ] Back up and restore through S3-compatible storage.
- [x] Offer backup reminders.
- [ ] Import Chatbox conversation history.
- [ ] Import DeepSeek conversation history.
- [ ] Import Cherry Studio provider configurations.
- [ ] Add Safe Mode recovery with settings export and import.
- [ ] List uploaded files and support individual or bulk cleanup.

### Usage stats and diagnostics

- [x] **P1** Show usage totals and trends by date range, model, and source.
- [x] **P1** Show per-message token counts, generation speed, and timing in a compact, expandable stats row.
- [x] **P1** Provide a request log viewer with filters for outcome and failure reason.
- [x] Export the filtered usage and request log as CSV.
- [ ] Support a per-app network proxy and custom User-Agent.
- [x] Configure automatic retries for chats and scheduled prompts.

### Appearance and controls

- [x] Use Material You wallpaper colors on Android 12+ and optionally use a true-black dark background.
- [ ] Create custom color palettes.
- [x] **P1** Choose or import a chat font and adjust text size.
- [ ] Configure chat backgrounds and message bubble appearance.
- [ ] Toggle avatars, timestamps, and model details in chats.
- [x] **P1** Choose whether to follow the reply or keep the prompt at the top after sending.
- [ ] Offer volume-key scrolling, Enter-to-send, and configurable haptics.

### Browser access and Android shortcuts

- [ ] Serve the web interface on the local network with optional authentication.
- [x] **P1** Receive content from the Android Share menu.
- [ ] Translate selected text through Android's text action menu.
- [x] Open a new chat or the Images workspace from Android launcher shortcuts.
- [ ] Add a launcher shortcut for translation.

## ChatDeck additions

- [x] Start a private chat that keeps its messages, drafts, and attachments out of saved history, search, and backups, and skips request logging.
- [x] Keep reply controls in one compact row with secondary actions in the message menu.
- [x] Jump to the latest message while reading older messages.

## Reference material

- [RikkaHub 3.3.4 source](https://github.com/rikkahub/rikkahub/tree/3.3.4)
- [RikkaHub release history](https://github.com/rikkahub/rikkahub/releases)
- [RikkaHub documentation](https://docs.rikka-ai.com/)
