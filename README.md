# ChatDeck

ChatDeck is a native Android app for chatting with AI models, running scheduled prompts, and creating images with your own provider account. Choose a model from a built-in catalog or connect a custom HTTPS endpoint. Chats and image history are stored on your device, and model requests go directly to the selected provider.

[Get started](#get-started) · [Features](#features) · [Architecture](#architecture) · [Build and test](#build-and-test)

## Screenshots

| New chat | Conversation in dark mode |
| --- | --- |
| <img src="docs/screenshots/welcome.webp" width="230" alt="New chat with three prompt starters and the inline composer"> | <img src="docs/screenshots/chat.png" width="230" alt="Chat conversation in dark mode with a neutral user bubble"> |

| Chat history | Settings |
| --- | --- |
| <img src="docs/screenshots/drawer.png" width="230" alt="Chat history with Library, schedules, and settings"> | <img src="docs/screenshots/settings.webp" width="230" alt="Settings grouped by task"> |

[Usage in dark mode at 150% text](docs/screenshots/usage-dark.webp) · [1.5 UX audit follow-up](docs/ux-review/chatdeck-1.5.md) · [Earlier UX review and screenshot gallery](docs/ux-review/README.md)

## Get started

1. Install ChatDeck on Android 8.0 or newer. See [GitHub Releases](https://github.com/atopos-labs/ChatDeck/releases) or [build a preview APK](docs/releasing.md).
2. Tap **Connect a provider** in a new chat. For a ChatGPT subscription, choose **ChatGPT plan → Connect → Continue with ChatGPT** and approve plan usage in your browser. For an API account, choose its provider, enter the API key and tap **Save key**. Manage either connection under **Settings → Providers**.
3. Return to chat and choose a model if one was not selected automatically. Tap a starter to insert an editable first message. In **Settings → Models**, search by name or filter by **Images**, **Reasoning**, **Tools**, and **Favorites**. Tap **Save favorites** after changing your starred models.

The ChatGPT plan picker lists models available to the signed-in account. Eligible requests use that plan or its credits, including scheduled prompts that use the plan provider. **Manage usage** opens ChatGPT settings. The separate **OpenAI** provider uses API billing.

ChatDeck uses OpenAI’s on-device sign-in flow. For a paid or remotely hosted distribution, follow OpenAI’s partner process before launch. [OpenAI integration guide](https://developers.openai.com/siwc/token-sharing-open-source/)

## Features

| Where to look | What you can do |
| --- | --- |
| **Chat** | Stream replies, dictate or read messages aloud, and attach several files with a combined size preview. Edit a prompt, switch reply versions, or branch into another model. Open **Find in chat** to step through matches or browse the prompt outline. ChatDeck automatically summarizes older turns when sending near a known model context limit. Use **Compact chat** to run it manually and view the estimated token savings. The latest four user turns stay verbatim and the full transcript remains searchable. |
| **Chat drawer** | Organize conversations with folders and pins. Select multiple chats to archive or restore them together. Search chat titles or indexed message text and jump to a matching turn. |
| **Projects** | Open **Projects** from the chat drawer. Each project keeps its own new chat draft and attachments. Set shared instructions and a default model, add documents or move active chats into the project. Replies use the extracted document text, including XLSX cells and on-device OCR from textless PDF scans. Deleting a project clears its settings, shared documents and new chat draft. Saved chats remain. |
| **Hands-free voice** | In a saved chat or a new regular chat, open **+ → Start hands-free voice** and grant microphone access. ChatDeck sends recognized speech, reads the reply aloud, and listens for the next turn. Tap **Stop voice** to end the session. |
| **Scheduled prompts** | Set a one-time, daily, or weekly prompt for a selected model. Run it immediately, retry a failed run, or pause it. The previous successful reply stays accessible after a failure. Completion notifications use Android notification permission. |
| **Images** | Generate from text or edit with up to three reference images. Choose supported aspect ratios and quality settings. Preview, save, share, reuse, or delete creations from the local history. |
| **Assistants and saved prompts** | Reuse assistants with a model, system prompt, and generation preferences. Add placeholders like `{{topic}}` to a saved prompt, then fill and preview it before inserting it into a draft or schedule. Schedules keep a copy of the filled text. |
| **Web search** | Use native search on supported models or configure Tavily for cited search in saved chats. |
| **Appearance and usage** | Adjust fonts, speech controls, and chat text size. Enable wallpaper colors on Android 12+ or a true-black dark background in Appearance. Filter usage by date, model, outcome, or failure reason and export the selection to CSV. |
| **Estimated API spend** | See per-model prices in the model picker and use **Lowest price** to compare them. In **Settings → Usage & request log → Spend**, review costs by chat or schedule, set a daily budget alert, or override USD token rates. AnonRouter and OpenRouter charges take priority when reported. Other estimates use reported token counts and manual rates or prices from AnonRouter, OpenRouter and [models.dev](https://models.dev/). Partial totals cover only requests with enough pricing and usage data. |

On Android 17 and later, enable **Settings → Local network access** if you use a custom HTTPS provider or MCP server on your local network. Cloud services work with this permission off.

Long-press the ChatDeck launcher icon to open **New chat** or **Images**.

Ask a text model to chart a comparison or a trend. Supported replies render animated bars or lines in the chat. Tap the chart for a value or open **View data** for the full table.

Replies also render inline and block LaTeX and fenced Mermaid diagrams. Copy and Markdown export retain the original source.

For drafts of 2,000 characters or more, **Move draft to .txt file** preserves the text and frees the composer for a question. If a paste exceeds the 32,000-character message limit, ChatDeck offers to attach the full text, up to 100,000 characters.

Scheduled prompts run on your Android device. Android can defer a run while the device is offline or background work is restricted. **Run now** asks for confirmation before running an active one-time prompt early. A successful early run replaces the scheduled occurrence. In **Settings → Automatic retries**, choose zero to three retries for temporary failures in chats and scheduled prompts. The default is three.

### Providers and image models

ChatDeck includes native presets for **OpenAI**, **Anthropic**, and **Google Gemini**, plus catalogs such as **DeepSeek**, **OpenRouter**, **Grok**, **Qwen**, **Mistral**, **Groq**, **Poe**, and **AnonRouter**. **Settings → Providers** lists the available presets and lets you add custom HTTPS endpoints with configurable paths, headers, and request fields. Open a custom provider’s editor to remove its credentials and configuration while keeping its chats. Use **Enter model ID** for a model your catalog does not list.

The **Images** workspace supports **OpenAI Images**, **Gemini Interactions**, **OpenRouter Images**, and compatible custom Chat Completions models that return image data inline. Editing and aspect-ratio controls follow the selected model’s capabilities.

In **Settings → Models**, select a provider and a model to see its reported capabilities. Choose **Edit model settings → Customize this model** to override the defaults for that provider and model. For AnonRouter, ChatDeck supplements missing capabilities from its public catalog without sending your key.

## Architecture

![ChatDeck architecture showing the Compose UI, chat and image workflows, WorkManager, local storage, and direct provider requests](docs/architecture.svg)

[Editable Mermaid source](docs/architecture.mmd)

- [`ui/`](app/src/main/java/com/relaychat/ui) contains the Compose screens. [`ChatViewModel`](app/src/main/java/com/relaychat/ChatViewModel.kt) coordinates drafts, attachments, replies, and transient private sessions.
- [`ChatApi`](app/src/main/java/com/relaychat/network/ChatApi.kt) sends provider-specific requests and normalizes streaming replies. [`ImageStudio`](app/src/main/java/com/relaychat/ImageStudio.kt) manages image requests, previews, and local files.
- [`PromptScheduler`](app/src/main/java/com/relaychat/PromptScheduler.kt) uses WorkManager to dispatch due prompts. The worker stores replies in Room and lets Android surface completion notifications.
- [`ChatDatabase`](app/src/main/java/com/relaychat/data/ChatDatabase.kt) holds chats, indexed messages, assistants, schedules, and image records. [`KeyVault`](app/src/main/java/com/relaychat/data/KeyVault.kt) stores encrypted credentials in Android’s no-backup directory with keys managed by Android Keystore.

## Privacy and backups

[Read the privacy policy](PRIVACY.md).

- **Regular chats.** Chats, drafts, attachments, and usage records stay in app-private storage. The selected model provider receives the content needed to answer, and the provider’s data policies apply to that request.
- **Private chats.** ChatDeck keeps the conversation and draft in memory and uses temporary storage for attachments. Ending the session discards that state. Android blocks screen capture while the session is open. The provider still receives the content you send.
- **Android Auto Backup.** When enabled in Android, a completed backup can restore saved chats and selected settings after a reinstall with a compatible signing key. Provider credentials stay on the device and must be entered again after a reinstall. Android applies a 25 MB cloud backup limit per app.
- **ZIP backup.** **Settings → Back up & restore** saves chat transcripts, active compaction summaries, assistants, saved prompts and templates, reply versions, bookmarks, folders, saved attachments and projects. **The ZIP is readable without a passphrase and includes project instructions, model settings and extracted document text.** Restore keeps local chats and saved prompts when IDs conflict, keeps separate copies of conflicting projects, and recovers missing attachment files that an existing message still references. Image creations can be exported separately from **Settings → Back up & restore → Export generated images**. See the [backup format](BACKUP-FORMAT.md) for the exact contents and version support.

## Build and test

Use **JDK 17 or 21**, **Android SDK Platform 37.0**, **Build-Tools 36.0.0** and Platform-Tools. Let Android Studio configure the SDK path or set `ANDROID_HOME` before running Gradle from the repository root.

**macOS and Linux**

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

**Windows PowerShell**

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

Install the resulting APK on a connected device or running emulator.

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

For preview builds, signed APKs, and Play upload bundles, see [Releasing ChatDeck](docs/releasing.md).

Provider tests use local HTTP fixtures for request bodies, streaming events, image responses, and error handling. The [feature checklist](FEATURE_CHECKLIST.md) tracks shipped features and remaining work.
