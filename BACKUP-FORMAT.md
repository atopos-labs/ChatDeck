# ChatDeck backup format (version 2)

ChatDeck backups are ZIP files. Version 2 contains `backup.json` plus one
`attachments/<attachmentId>` entry for every saved attachment. The content is logical chat data,
not a copy of the Room database. API keys, provider profiles, request headers, preferences, and
other app-private files are never included. `Conversation.customProviderId` is preserved as a
reference, but the custom provider's credentials and request options are not.

```json
{
  "format": "chatdeck.backup",
  "formatVersion": 2,
  "exportedAt": 1730000000000,
  "counts": {
    "conversations": 2,
    "messages": 3,
    "attachments": 1,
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
        "customProviderId": "custom_11111111-1111-4111-8111-111111111111"
      }
    ],
    "messages": [
      {
        "id": "0b7f7e1a-3a5a-4c2e-9f4a-6f5f0d1e2a3b",
        "conversationId": "8f14e45f-ceea-467a-9b3e-0f5c9d0a8f14",
        "position": 0,
        "role": "USER",
        "text": "Hello",
        "status": "COMPLETE",
        "createdAt": 1729000000100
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

`provider` is a `Provider` enum name and `role`/`status` are `Role`/`MessageStatus` enum names.
`error`, `createdAt`, and `customProviderId` are optional. Chats and messages are matched by their
existing IDs. Attachment IDs are canonical UUIDs and each attachment is owned by exactly one
message. The ZIP entry for an attachment is named `attachments/<attachmentId>` and its bytes must
match the descriptor's `size`. Attachment order in the `attachments` array is preserved as the
order shown in a message.

Version 1 contains only `backup.json` with chats and messages. It is still readable; fields that
version 1 could not store become `null` or empty, and a version 1 chat is considered unchanged when
the only differences are timestamps, custom-provider references, attachments, or folders.

## Restore policy

- The whole document and every referenced attachment entry are validated before anything is
  written.
- Attachment bytes are streamed into a unique app-private staging directory. ZIP entry names must
  be exactly `backup.json` or `attachments/<canonical UUID>`; traversal, absolute paths, directory
  entries, duplicate names, and unknown entries are rejected.
- Restore runs in one Room transaction. A failure leaves the database untouched.
- Chats are inserted before messages; attachments are written only for messages that are inserted.
- A chat ID that already exists is never overwritten.
  - Identical content counts as already present and its messages are skipped.
  - Different content counts as a conflict; the copy on the device wins and its messages are
    skipped.
- Messages are only added together with a new chat. A message ID that already exists is skipped.
- An attachment file that already exists with identical bytes is reused. A file with the same ID
  but different bytes rejects the restore so existing data is never overwritten.
- `STREAMING` messages are stored as `STOPPED` so a restored reply cannot spin forever.
- Chat folders are merged after the database commit. Existing folder names and assignments win;
  missing folders and assignments are added.

## Limits

- ZIP file: 64 MiB; JSON entry: 32 MiB; total uncompressed entries: 256 MiB.
- Entry count: 50,001 including `backup.json`; attachments: 50,000.
- 10,000 chats, 200,000 messages, and 10,000 folders.
- Attachment: 12 MiB each and at most 4 per message. Attachment names: 160 characters. Media
  types: 128 characters.
- IDs: 128 characters. Titles: 200. Folder names: 4,000. Model IDs and labels: 512. Message text:
  2,000,000. Errors: 8,000.
- Positions must be non-negative and unique per chat. Every message must reference a chat in the
  same document, and every attachment must reference a message and chat in the same document.
  Timestamps are bounded to a valid epoch range.
- Unknown JSON fields are ignored. Unknown ZIP entries and a newer `formatVersion` are rejected so
  an older app cannot silently drop data written by a newer one.

## Adding fields in a future version

Bump `formatVersion`, keep reading the old version, and update `counts` and the bounded-value
checks together. Add a focused round-trip test for the new version and a test that an older
document still decodes with safe defaults. Never put API keys, provider profiles, request headers,
or other credentials in the archive. If provider settings are ever backed up, keep secrets out and
preserve only non-secret identifiers.
