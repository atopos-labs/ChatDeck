# ChatDeck

ChatDeck is a native Android chat client that streams replies directly from the selected provider using an API key you supply.

## Provider presets

- **Popular providers**, ordered by how often they appear in comparable BYOK clients, include DeepSeek, Groq, Mistral AI, Grok, Qwen, Kimi, SiliconFlow, MiniMax, Z.ai, Together AI, Fireworks AI, NVIDIA NIM, Perplexity, Hugging Face, Cerebras, Vercel AI Gateway, DeepInfra, Cohere, Poe, Xiaomi MiMo, Novita AI, SambaNova Cloud, Pollinations.AI, Hyperbolic, and AI/ML API.
- **Uncensored model catalogs** include Venice AI, NanoGPT, Chutes, Featherless.ai, Infermatic Core, Infermatic Credits, Arli AI, OpenUncensored, UncensoredLLM, and OpenRouter. The model picker prioritizes model names and IDs that identify these variants.
- **AnonRouter** uses its standard OpenAI-compatible API-key mode.
- **OpenAI, Anthropic, and Google Gemini** use their native APIs.

The provider preset supplies the API endpoint. Qwen uses Alibaba Model Studio’s Singapore endpoint, SiliconFlow uses its global endpoint, and Hugging Face accepts a token with Inference Providers permission. Infermatic issues a distinct key for its Core and Credits presets.

## Try it

1. Install the debug APK on an Android device or emulator running Android 8.0 (API 26) or newer.
2. Open ChatDeck and tap **Add API key**, or open **Menu → Settings → Providers**. Choose a provider and paste its API key.
3. Open **Menu → Settings → Providers** and tap **Models** beside a provider to search its catalog and see capabilities. Star models and tap **Save favorites** to keep them. In chat, tap the model control, select a model, then tap **Use model**. Use **Enter model ID** for a model missing from the list. API requests are billed according to your provider account.
4. Open a reply’s **Message actions** menu and tap **Try another model** to answer the same prompt in a separate chat. The branch icon next to a prompt opens the same picker.
5. Open **Menu → Settings → Appearance** to choose a theme, font, or chat text size. Chat text defaults to 60% of the previous default size. Tap **Save** to apply changes.
6. Open the top-left **Menu** to browse chat history or **Search chats and messages**. Tap a message snippet to jump to that message.
7. In the chat drawer, open a chat’s menu and tap **Pin chat** to keep it at the top. Use **Unpin chat** from the same menu to return it to the recent list.
8. Open **Menu → Settings → Back up & restore** to save or restore a ZIP with Android’s document picker and set optional reminders. Backups include chats, messages, message bookmarks, reply versions and response details, assistants, saved attachments, timestamps, custom-provider references, and folders. Restores keep existing chats and assistants. The ZIP excludes API keys, provider profiles, request headers, and request logs.
9. Open **Menu → Settings → Saved prompts** to manage templates. The composer’s plus menu inserts a saved prompt as editable text. Bookmark a message from its actions menu and find it under **Menu → Bookmarks**.
10. Save a Tavily API key in **Menu → Settings → Web search** to enable cited web search on models without native search, including AnonRouter. Turn it on in the chat composer. Private chats use native search where available.
9. Open **Menu → New private chat** for a temporary conversation.

Install over USB or onto a running emulator with this command.

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Build from source

Open the project in Android Studio with JDK 17 or 21. Install Android SDK Platform 35, SDK Build Tools 35.0.0, and Platform Tools. Set `ANDROID_HOME` to the SDK location or let Android Studio create `local.properties`.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. The unit tests use a local HTTP server to exercise provider requests, streaming formats, cancellation, and errors.

## Local data

API key files are encrypted with Android Keystore and kept in Android’s no-backup storage. Chats are stored in an app-private Room database. A live chat sends the conversation text to the model provider you choose. ChatDeck has no backend or app account. Provider billing and retention policies apply to those requests.

Private chats stay out of history, search, backups, and the request log. Ending the session or opening another chat discards its messages, draft, and temporary attachments. ChatDeck blocks screenshots during the session and clears any temporary attachment files on the next launch after Android kills the process. The selected provider still receives the messages and attachments you send.

**Back up & restore** in **Settings** writes a ZIP file to a location you choose. It contains chat titles, messages, saved attachment bytes and descriptors, timestamps, model choices, pins, folders, and custom-provider references, but not API keys, provider settings, request headers, or app preferences. The file isn’t encrypted. Restore uses a merge policy, so existing chats, attachments, and folders are never deleted or overwritten. See [BACKUP-FORMAT.md](BACKUP-FORMAT.md) for the format and its limits.
