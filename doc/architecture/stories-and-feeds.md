# Stories and feeds

[Architecture index](../architecture.md)

## Publication ownership

A `Story` is a local publication or activity item, not the entry itself. It belongs to a node and optional feed,
may link to an entry, and owns ordering, publication attributes, read/view state, and summary metadata. A posting can
have several publications; grouped instants have parent/substory relationships.

[StoryOperations](../../src/main/java/org/moera/node/operations/StoryOperations.java) owns publication, updates,
ordering, and deletion. Feed identity is fixed at creation. Viewing permission and external source references belong
to the story independently of the entry. A picked posting's publications retain remote node/posting identity even when
access control omits the embedded posting. Picks preserve publication intent across retries and redirects.

The private [feeds](../../src/main/java/org/moera/node/data/Feed.java) `favorites` and `read-later` can each hold
a posting once. Saving locks the posting before checking membership, so a retry preserves the first story, its
position, read state and reminder history. A [unique index][distinct-index] enforces this per feed. Saved stories
keep a [local copy](persistence.md#references-and-sharings) even after the remote original disappears. Removing
a save affects only that feed. Explicit local deletion of the posting removes all its publications.

[distinct-index]: ../../src/main/resources/db/migration/V340__distinct_postings.sql

## Read Later reminders

[ReadLaterOperations](../../src/main/java/org/moera/node/operations/ReadLaterOperations.java) schedules new saves
on warm nodes and recalculates existing schedules on startup and when effective settings change. The
[saved story](../../src/main/resources/db/migration/V341__read_later_reminders.sql) owns the schedule. Its creation
time anchors the reminder period. Each subsequent interval starts at the last actual reminder, so a delayed run
publishes at most one new `news` story per save. In increasing mode, each publication advances the interval by
one step. Changing the initial interval or pausing reminders preserves the step. Fixed mode resets it to zero.

Each save has a [reminder preference](../../src/main/resources/db/migration/V342__story_reminders_enabled.sql).
[StoryController](../../src/main/java/org/moera/node/rest/StoryController.java) locks the story while changing that
preference and recalculating its schedule. A change triggers a story update after commit. Only the private
`read-later` story, its feed reference and its events carry the preference. Regular reminders require both the
save and the node to allow them.

Each reminder in `news` [records its source](../../src/main/resources/db/migration/V343__read_later_reminder_source.sql)
and copies the save's publication time. While the save exists, the API returns its ID and current feed moment.
Removing the save clears the reference and preserves the copied time. Saving the same posting again leaves earlier
reminders unchanged.

Saves remain after the reminder period by default. Automatic removal requires a final reminder even when either
setting disables regular reminders. The final reminder carries only the save's publication time because the save
is deleted in the same transaction. Each batch commits publication and schedule advancement or removal together.
A failed batch leaves the saves eligible for retry.

## Visibility

An `unset` story principal derives visibility from its entry; an explicit principal controls the story independently.
A private story is local-admin-only. Reading a story does not grant access to its posting: a response may retain story
metadata while omitting the posting. Feed queries, direct reads, posting feed references, events, and public output must
use the same effective story permission.

Changing visibility can create added/updated/deleted delivery for newly permitted, continuing, and excluded readers.
Entry permission changes affect inherited stories, not explicitly controlled ones. Field-level scope requirements live
in [access control](api-and-access-control.md#protect-every-representation).

Sources: [Story](../../src/main/java/org/moera/node/data/Story.java),
[V326](../../src/main/resources/db/migration/V326__story_view_principal.sql), and
[StoryVisibilityIT](../../src/test/java/org/moera/node/data/StoryVisibilityIT.java).

## Dates and deletion

The earliest timeline publication is derived from stories. Mutations lock the posting and refresh publications before
comparing that minimum; a changed minimum emits a publication-date signal, separate from a content edit. Picked copies
retain the original receiver's publication date independently of local publications.

User-facing story deletion requires feed-editing authority. Removing the last reference also checks posting-deletion
rights, because background cleanup can later remove the unused posting. Posting locks serialize concurrent removal;
missing permission rolls back deletion. The broad-delete override bypasses only the filter guard, not authorization.
Internal deletion helpers omit this user-facing check and must be chosen deliberately.

Story deletion leaves the posting for cleanup. A story with or without a feed, or a resolved link from any retained
revision, keeps a normal posting linked.
[PostingOperations](../../src/main/java/org/moera/node/operations/PostingOperations.java) locks candidates and rechecks
their references in batches per node. Each batch commits soft deletions and media
permission changes together, then releases its events. If a batch fails, a later run can retry the remaining postings.
Retention cleanup handles physical deletion. Media children follow their
[parent lifecycle](media.md#attachments-and-child-postings).

See [StoryController](../../src/main/java/org/moera/node/rest/StoryController.java),
[PostingRepository](../../src/main/java/org/moera/node/data/PostingRepository.java), and
[StoryControllerDeleteStoriesTest](../../src/test/java/org/moera/node/rest/StoryControllerDeleteStoriesTest.java).

## Instants and derived side effects

Instant creation in `Feed.INSTANT` starts only in a liberin receptor and delegates to a dedicated
[InstantsCreator](../../src/main/java/org/moera/node/instant/InstantsCreator.java) subclass. Creators own grouping and
instant-specific policy; controllers and incoming notification handlers do not construct instants directly.

Receptors also translate publication changes into client delivery, search/sharing notifications, and contact favors.
These reactions follow the [post-commit boundary](asynchronous-processing.md#commit-boundaries); their failure does not
roll back the publication. Sharing instants retain substory-to-sharing links so removal can rebuild or delete the group.
