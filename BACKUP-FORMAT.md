# ChatDeck backup format (version 1)

ChatDeck backups are ZIP files with one entry, `backup.json`. The content is logical chat data,
not a copy of the Room database. API keys, provider profiles, preferences, and other app-private
files are never included.

```json
{
  "format": "chatdeck.backup",
  "formatVersion": 1,
  "exportedAt": 1730000000000,
  "counts": { "conversations": 2, "messages": 3 },
  "data": {
    "conversations": [
      {
        "id": "8f14e45f-ceea-467a-9b3e-0f5c9d0a8f14",
        "title": "Trip planning",
        "provider": "OPENAI",
        "modelId": "gpt-4.1-mini",
        "modelLabel": "GPT-4.1 mini",
        "updatedAt": 1730000000000,
        "pinned": false
      }
    ],
    "messages": [
      {
        "id": "0b7f7e1a-3a5a-4c2e-9f4a-6f5f0d1e2a3b",
        "conversationId": "8f14e45f-ceea-467a-9b3e-0f5c9d0a8f14",
        "position": 0,
        "role": "USER",
        "text": "Hello",
        "status": "COMPLETE"
      }
    ]
  }
}
```

`provider` is a `Provider` enum name and `role`/`status` are `Role`/`MessageStatus` enum names.
`error` is optional on a message. Chats and messages are matched by their existing IDs.

## Restore policy

- The whole document is validated before anything is written.
- Restore runs in one Room transaction. A failure leaves the database untouched.
- Chats are inserted before messages so foreign keys are satisfied.
- A chat ID that already exists is never overwritten.
  - Identical content counts as already present and its messages are skipped.
  - Different content counts as a conflict; the copy on the device wins and its messages are skipped.
- Messages are only added together with a new chat. A message ID that already exists is skipped.
- `STREAMING` messages are stored as `STOPPED` so a restored reply cannot spin forever.

## Limits

- ZIP file: 64 MiB; JSON entry: 32 MiB.
- 10,000 chats and 200,000 messages.
- IDs: 128 characters. Titles: 200. Model IDs and labels: 512. Message text: 2,000,000.
  Errors: 8,000.
- Positions must be non-negative and unique per chat. Every message must reference a chat in the
  same document. Timestamps are bounded to a valid epoch range.
- Unknown JSON fields are ignored. Unknown ZIP entries and a newer `formatVersion` are rejected so
  an older app cannot silently drop data written by a newer one.

## Adding fields (attachments, custom-provider IDs)

Bump `formatVersion` and keep reading the old version. Because version 1 ignores unknown JSON fields
but rejects unknown ZIP entries, adding data that matters requires a new version and an explicit
v1 → v2 reader path.

For custom-provider IDs:

1. Add `customProviderId` to `BackupConversation`, `encode`, `decode` validation, and the
   `Conversation` mapping in `ChatBackupService`.
2. Include it in `Conversation.matches` in `BackupMerge.kt`; otherwise two chats with different
   provider bindings would be treated as identical.
3. Bump `BACKUP_FORMAT_VERSION` to 2 and accept version 1 with `customProviderId = null`.

For attachments:

1. Bump `BACKUP_FORMAT_VERSION` to 2 and accept both versions.
2. Add attachment records to `data` (or a new `data` section) with their own IDs and the owning
   message/chat ID. Validate them after chats and messages so all foreign keys exist in the
   document.
3. Store bytes as additional ZIP entries such as `attachments/<attachmentId>`. Update
   `BackupArchive` to accept only known entry names, cap entry count, cap each uncompressed entry,
   and cap total uncompressed bytes. Version 1 rejects extra entries, so this must be implemented
   with the version bump.
4. Extend restore insertion order to chats → messages → attachments, and skip attachments whose
   parent message was not added.
5. Never put API keys or credentials in the archive. If provider settings are ever backed up,
   keep keys out and preserve only non-secret identifiers.

Keep `counts`, per-chat ID uniqueness, per-chat `position` uniqueness, and the bounded-value checks
in sync with any new fields. Add focused unit tests for the new version and for v1 compatibility.
