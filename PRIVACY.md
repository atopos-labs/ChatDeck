# ChatDeck privacy policy

ChatDeck stores your chat history, drafts, settings, attachments, generated images, and request log on your Android device. It protects saved API credentials with Android Keystore and stores them in app-private files. You can delete individual chats, images, or keys in the app. Clearing app storage or uninstalling ChatDeck removes its local data. Files you have exported remain where you saved them.

## Requests to providers

ChatDeck connects directly to your configured API providers. To fulfill a request, the selected provider receives your API credential, the requested model and options, and the relevant prompts, chat history, or attachments. This also applies to scheduled prompts, image generation, title generation, and conversation compaction. Using provider-native web search is subject to that provider’s policies. If you enable Tavily search, ChatDeck sends the search query and your Tavily key to Tavily. Your providers’ privacy, retention, and billing policies apply to their requests.

ChatDeck fetches public model prices and capabilities from catalog services such as OpenRouter, models.dev, and AnonRouter. These public catalog requests do not include your chats or API keys. Catalog refreshes against a connected provider can use its API key. When you use Android dictation or text-to-speech, your selected Android speech service handles voice audio or text under its own policies.

Projects store shared instructions and extracted document text on your device. Chat requests in that project include the shared instructions and document text. Scanned PDF recognition runs on-device. Project data is included with folders in saved-chat backups.

Hands-free voice chat requests microphone access when you start a session. The Android speech recognizer processes each spoken turn, and ChatDeck sends the recognized text to the selected model. ChatDeck stops listening before reading a reply aloud and ends the voice session when you leave the chat or app.

## ChatGPT plan sign-in

OpenAI handles sign-in and consent in your system browser. ChatDeck keeps the returned account identifier, email and authorization tokens in encrypted app-private storage excluded from backups. Eligible chat requests go directly to OpenAI and use the selected ChatGPT account’s plan or credits. ChatDeck sends the local conversation context needed for each request. Signing out removes the local tokens and requests revocation from OpenAI. The saved account label and registration identifier remain on this device for future sign-in.

## Private chats and backups

Private chats keep messages and drafts in memory, use temporary storage for attachments, and exclude these chats from saved history, local search, backups, and ChatDeck’s request log. Closing the private chat discards the session on your device. The configured provider still processes the requests you send.

When you enable Android Backup on your device, Android can back up saved chats, drafts, attachments, generated images, and selected settings to your backup account. API keys, ChatGPT sign-in data, provider configurations, request logs, and imported font files stay outside the Android backup. After restoring, scheduled prompts are paused until you resume them.

You can export a local ZIP backup of saved chat content, saved prompts, and attachments. The ZIP is readable without a passphrase and excludes credentials. When you save or share any export, its destination controls access to the exported copy. You can review the [backup format](BACKUP-FORMAT.md).

For privacy questions, contact the maintainers through the repository. Keep credentials, chat contents, and backups out of public issues. [ChatDeck on GitHub](https://github.com/atopos-labs/ChatDeck)
