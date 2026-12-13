# UI audit: Nectar vs Element X, Signal and Beeper

Written 2026-12-13 after testing the nightly. References:
[Element X Android](https://github.com/element-hq/element-x-android) (AGPL-3.0, same SDK),
[Signal Android](https://github.com/signalapp/Signal-Android) (AGPL-3.0, UX patterns for an
encrypted messenger), and Beeper (unified inbox across networks).

Legend: ✅ had it, 🟡 partial, ❌ missing. "PR A" / "PR B" is where the gap gets closed.

## Navigation and shell

| Area | Element X / Signal / Beeper | Nectar before | Plan |
|---|---|---|---|
| Top-level structure | Chats + spaces/settings (EX); chats, calls, stories, settings (Signal); inbox + contacts (Beeper) | One screen, ⋮ menu with sign out | ❌ → PR A: bottom tabs Chats, Contacts, Scheduled, Settings |
| Icons | Material/compound icon set | Unicode characters (←, ⋮, 🕒, +) | ❌ → PR A: Material icons everywhere |
| Own avatar → settings | Yes (EX) | No | ❌ → PR A |
| New chat / new group / join | FAB "Start chat" with user search, create room, join by address (EX) | None | ❌ → PR A |

## Chat list

| Area | Reference | Nectar before | Plan |
|---|---|---|---|
| Avatars | Everywhere | ✅ room avatar or initial | keep |
| Network icon on chat | Beeper badges every chat with its network | Text line "WhatsApp · Signal" on merged rows only | ❌ → PR A: coloured network badges on the avatar for every bridged chat and group |
| Invites | Accept / decline inline (EX) | "Invitation" preview line, no way to accept | ❌ → PR A |
| Long-press actions | Mark read/unread, favourite, mute, leave, settings (EX, Signal) | Long-press only on merged people, opened merge sheet | 🟡 → PR A: full action sheet, merge is one of the actions |
| Mute / favourite markers | Yes | No | ❌ → PR A |
| Filters, search | Yes | ✅ | restyled |

## Contact merging and send-later discoverability

| Area | Nectar before | Plan |
|---|---|---|
| Find merging | Hidden behind long-press on a chat row and a banner that only shows with suggestions | ❌ → PR A: Contacts tab listing every person with network chips, multi-select Merge, tap to see accounts and Unmerge, "How it works", suggestions card, badge on the tab |
| Find linking (follow-up) | Contacts tab existed but stayed empty when bridges didn't flag DMs as direct, and "merge" wasn't the word people looked for | ✅ Chats of you + one person (+ bridge bot) count as one-to-one; "Link contact" on the chat long-press sheet, chat info and profiles; Link button + FAB on Contacts; UI says link/unlink |
| Find scheduled messages | 🕒 text button in the top bar | 🟡 → PR A: Scheduled tab with a count badge, room info row; PR B: long-press Send to schedule |

## Conversation (timeline)

| Area | Element X / Signal | Nectar before | Plan |
|---|---|---|---|
| Bubbles, grouping | Grouped consecutive bubbles, tails, sender colour | 🟡 plain bubbles | PR B |
| Replies | Swipe to reply, quoted reply in bubble | ❌ | PR B |
| Edits | Edit own message, "(edited)" | 🟡 shows "edited", can't edit | PR B |
| Reactions | Quick bar + full emoji picker, who reacted | 🟡 quick reactions only | PR B |
| Read receipts | Avatars under the last read message (EX), ticks (Signal) | ❌ | PR B (with the privacy toggle from PR A) |
| Typing indicator | Yes, both send and show | ❌ | PR B (toggle in PR A) |
| Day dividers, unread marker | Yes | ✅ | keep |
| Rich text | HTML formatting, links clickable, mentions as pills | ❌ plain body only | PR B |
| Link previews | Signal yes, EX optional | ❌ | PR B (toggle in PR A) |
| Media viewer | Full screen, zoom, save, share | ❌ thumbnails only | PR B |
| Jump to latest | FAB with unread count | ❌ | PR B |
| Message actions | Reply, edit, copy, forward, pin, view source, report, delete | 🟡 copy, delete, react | PR B |
| Header → details | Tap room name | ❌ | PR A |
| Undecryptable messages | Explanation and fix (verify, backup) | ❌ generic text | Encryption thread (PR 14) |

## Room details, profiles, settings

| Area | Element X / Signal | Nectar before | Plan |
|---|---|---|---|
| Room/chat info | Avatar, topic, members, notifications, favourite, invite, leave, encryption, share link | ❌ | PR A |
| Per-chat notifications | All / mentions / mute | ❌ | PR A |
| User profile | Message, verify, block, copy ID | ❌ | PR A (verify after PR 14) |
| Block (ignore) user | Yes, plus a blocked list | ❌ | PR A |
| Edit own name and avatar | Yes | ❌ | PR A |
| Privacy settings (Signal) | Read receipts, typing indicators, link previews, screen security, blocked | ❌ | PR A |
| Theme | Light / dark / system | follows system only | PR A |
| Security & encryption | Verify session, recovery key, backup | ❌ | Encryption thread (PR 14); Settings row is wired for it |
| About / licences | Version, licence, source | ❌ | PR A |

## Not planned yet

Spaces, threads, polls (create), voice messages, location, disappearing messages (needs MSC
support on Synapse; not in the SDK's stable API), stories, multi-account, a unified timeline per
merged person (noted in the contact-merging work).
