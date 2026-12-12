# ChatDeck backup format (version 8)

ChatDeck backups are ZIP files. The archive contains `backup.json` plus one
`attachments/<attachmentId>` entry for every distinct attachment file. The content is logical chat data,
not a copy of the Room database. API keys, provider profiles, request headers, request logs,
preferences, and other app-private files are never included. `Conversation.customProviderId` and
an assistant's `providerId` are preserved as references, but the provider's credentials, base URL,
and request options are not. A conversation's system-prompt override and an assistant's generation
settings are user data, not provider credentials.

```json
{
  "format": "chatdeck.backup",
  "formatVersion": 8,
  "exportedAt": 1730000000000,
  "counts": {
    "conversations": 1,
    "messages": 1,
    "attachments": 1,
    "replyAlternatives": 1,
    "assistants": 1,
    "savedPrompts": 1,
    "folders": 1,
    "folderAssignments": 1
  },
  "data": {
    "conversations": [
      {
        "id": "8f14e45f-ceea-467a-9b3e-0f5c9d0a8f14",
        "title": "Trip planning",
        "provider": "OPENAI",
        "modelId": "gpt-4.1-mini",
        "modelLabel": "GPT-4.1 mini",
        "updatedAt": 1730000000000,
        "pinned": false,
        "createdAt": 1729000000000,
        "customProviderId": "custom_11111111-1111-4111-8111-111111111111",
        "assistantId": "22222222-2222-4222-8222-222222222222",
        "assistantOverrides": "{\"temperature\":0.5}",
        "assistantModelOverride": false,
        "archived": false
      }
    ],
    "messages": [
      {
        "id": "0b7f7e1a-3a5a-4c2e-9f4a-6f5f0d1e2a3b",
        "conversationId": "8f14e45f-ceea-467a-9b3e-0f5c9d0a8f14",
        "position": 0,
        "role": "ASSISTANT",
        "text": "Hello",
        "status": "COMPLETE",
        "createdAt": 1729000000100,
        "variantOrdinal": 1,
        "bookmarkedAt": 1729000000200,
        "replyMetadata": "{\"reasoning\":\"Checked the dates.\",\"usage\":{\"input\":12,\"output\":34,\"total\":46}}"
      }
    ],
    "replyAlternatives": [
      {
        "messageId": "0b7f7e1a-3a5a-4c2e-9f4a-6f5f0d1e2a3b",
        "ordinal": 0,
        "text": "Hi",
        "status": "COMPLETE",
        "createdAt": 1729000000050
      }
    ],
    "savedPrompts": [
      { "id": "prompt-1", "title": "Packing list", "text": "What should I pack for {{destination}}?" }
    ],
    "assistants": [
      {
        "id": "22222222-2222-4222-8222-222222222222",
        "name": "Trip planner",
        "providerId": "OPENAI",
        "modelId": "gpt-4.1-mini",
        "modelLabel": "GPT-4.1 mini",
        "avatar": "🧭",
        "background": "ACCENT",
        "generationData": "{\"systemPrompt\":\"Plan compact trips.\"}",
        "archived": false
      }
    ],
    "attachments": [
      {
        "id": "11111111-1111-4111-8111-111111111111",
        "messageId": "0b7f7e1a-3a5a-4c2e-9f4a-6f5f0d1e2a3b",
        "conversationId": "8f14e45f-ceea-467a-9b3e-0f5c9d0a8f14",
        "name": "photo.png",
        "mediaType": "image/png",
        "size": 2048
      }
    ],
    "folders": {
      "folders": [
        { "id": "folder-1", "name": "Trip planning" }
      ],
      "assignments": {
        "8f14e45f-ceea-467a-9b3e-0f5c9d0a8f14": "folder-1"
      }
    }
  }
}
```

`provider` is a `Provider` enum name. `role`, `status`, and an assistant's `background` are
`Role`, `MessageStatus`, and `AssistantBackground` enum names. `error`, `createdAt`,
`customProviderId`, `assistantId`, `assistantOverrides`, `generationData`, `replyMetadata`, and `bookmarkedAt` are
optional. Chats and messages are matched by their existing IDs. Attachment IDs are canonical UUIDs.
Each attachment descriptor references one message, and `counts.attachments` counts descriptors.
Multiple messages can reference the same attachment ID if their descriptors agree on `size`.
An attachment ID can appear only once per message. There is one ZIP entry for each distinct ID,
named `attachments/<attachmentId>`, and its bytes must match the declared size. Attachment order
in the `attachments` array is preserved as the order shown in each message.

`variantOrdinal` is the active reply version shown in the message row. Every other stored version
for that message appears in `replyAlternatives`, keyed by `(messageId, ordinal)`. The active version
may also appear in `replyAlternatives`. When `variantOrdinal` is greater than zero, at least one
alternative must exist for the message, and the ordinal may not jump past the highest stored
alternative plus one. `replyMetadata` is the serialized response metadata (reasoning, usage, tool
activity, sources, and timing) for that version. It is preserved verbatim as a bounded JSON object.

`assistantId` refers to an assistant in the same document. `assistantOverrides` is the serialized
`GenerationPreferences` override for that conversation, and `assistantModelOverride` records
whether the conversation selected its own model instead of inheriting the assistant's model.
`generationData` is the assistant's serialized default `GenerationPreferences`. Both generation
blobs are bounded JSON and are validated before anything is written.

Version 2 added timestamps, custom-provider references, chat folders, and attachment descriptors.
Version 1 contains only `backup.json` with chats and messages. Versions 1 through 7 are still readable.
Version 4 adds the optional `bookmarkedAt` timestamp. Restored messages from earlier formats are unbookmarked. Fields that
an older version could not store become `null`, empty, or `0`, and an older chat is considered
unchanged when the only differences are fields that version could not store. In particular, reply
metadata, reply alternatives, assistant profiles, and conversation assistant settings are ignored
when comparing a version 1 or version 2 chat.

Version 5 preserves the `archived` flag on each conversation. Chats imported from earlier versions
start in the main list. Archive status is ignored when comparing an earlier backup to an existing chat.

Version 6 supports shared attachment IDs so a backup can preserve the original attachment links
when a chat is branched. Versions 2 through 5 require a distinct attachment ID per descriptor.

Version 7 adds an optional `compaction` object inside each conversation with a saved,
active summary. It stores `throughPosition` (the last summarized message position), `fingerprint`
(the 64-character lowercase SHA-256 fingerprint of the ordered, normalized message prefix), and
`summary` (up to 4,096 characters). The prefix must include a user message and end at the stated
position. For each message in position order, the digest includes ID, decimal position, role, normalized
status, text, and the compact JSON array of attachment descriptors (`id`, `name`, `mediaType`, `size` in
that order). Each value is UTF-8 with a four-byte big-endian length prefix. All original messages and
attachment bytes are still included.
Version 6 and earlier have no saved compaction to restore or compare.

Version 8 adds the required `data.savedPrompts` array and corresponding `counts.savedPrompts`.
Each record stores the prompt ID, title and verbatim text, including template placeholders and
whitespace. A backup can contain just saved prompts. Earlier archives contain no saved prompts.
Schedules and their filled-in prompt copies stay on the device.

## Restore policy

- The whole document and every referenced attachment entry are validated before anything is
  written.
- Attachment bytes are streamed into a unique app-private staging directory. ZIP entry names must
  be exactly `backup.json` or `attachments/<canonical UUID>`; traversal, absolute paths, directory
  entries, duplicate names, and unknown entries are rejected.
- Restore runs in one Room transaction. A failure leaves the database untouched.
- Assistants are inserted before chats; chats before messages; messages before reply alternatives;
  attachments are written for inserted messages. Restore can also recover a missing attachment
  file when an existing message in the same chat still references its exact descriptor.
- Saved prompts are matched by ID. Restore adds missing prompts, skips exact matches and keeps
  local edits when the title or text differs. The preview reports each count before restore.
- An assistant, chat, or message ID that already exists is never overwritten.
  - An existing assistant profile keeps the device copy; a missing profile is inserted.
  - A chat counts as already present when its conversation and message data match the fields supported by the backup version. This includes bookmark timestamps from version 4 onward.
  - A different chat counts as a conflict; the copy on the device wins and its messages are skipped.
- Reply alternatives and reply metadata are restored only together with a newly inserted message.
  Alternatives for an existing chat or a skipped message ID are not merged into the device.
- Messages are only added together with a new chat. A message ID that already exists is skipped.
- A valid compaction is restored with a new chat if its complete summarized prefix is present after
  message ID conflicts are resolved. An existing chat keeps its current compaction.
- An attachment file that already exists with identical bytes is reused. A file with the same ID
  but different bytes rejects the restore so existing data is never overwritten.
- `STREAMING` messages are stored as `STOPPED` so a restored reply cannot spin forever.
- Chat folders are merged after the database commit, including empty folders. Existing folder names
  and assignments for chats on the device take precedence. An incoming assignment applies only
  when its chat is also present in the backup. When the same folder ID has different project
  settings or documents (including a plain folder versus a project), restore keeps both versions.
  New assignments use a separate restored copy. Repeating the restore reuses an unchanged copy.

## Limits

- ZIP file: 64 MiB; JSON entry: 32 MiB; total uncompressed entries: 256 MiB.
- Entry count: 50,001 including `backup.json`; attachment descriptors: 50,000.
- 10,000 chats, 200,000 messages, 500,000 reply alternatives, 10,000 assistants, and 10,000
  folders. Up to 10,000 saved prompts, each with a nonblank title of up to 80 characters and
  nonblank text of up to 32,000 characters.
- Attachment: 12 MiB each and at most 4 per message. Attachment names: 160 characters. Media
  types: 128 characters.
- IDs: 128 characters. Titles: 200. Folder names: 4,000. Assistant names: 80. Assistant avatars:
  16. Model IDs and labels: 512. Message and alternative text: 2,000,000. Errors: 8,000.
  Generation blobs: 256,000. Reply metadata: 2,000,000.
- Positions and reply ordinals must be non-negative and bounded. Positions are unique per chat and
  reply ordinals are unique per message. Every message must reference a chat in the same document,
  every attachment must reference a message and chat in the same document, every reply alternative
  must reference an assistant message in the same document, and every conversation `assistantId`
  must reference an assistant in the same document. Timestamps are bounded to a valid epoch range.
- Unknown JSON fields are ignored. Unknown ZIP entries and a newer `formatVersion` are rejected so
  an older app cannot silently drop data written by a newer one.

## Adding fields in a future version

Bump `formatVersion`, keep reading the old version, and update `counts` and the bounded-value
checks together. Add a focused round-trip test for the new version and a test that an older
document still decodes with safe defaults. Never put API keys, provider profiles, request headers,
request logs, or other credentials in the archive. If provider settings are ever backed up, keep
secrets out and preserve only non-secret identifiers.
