# Idempotent posting and comment creation

Implemented. The four create routes under `/moera/api` accept one optional `Idempotency-Key`.
The first successful write wins. Reusing a key with different valid content returns the existing result.
Store only the key for deduplication. Do not store a body digest or apply the new body on a repeat.

| POST route | Identity in addition to the key | Result on repeat |
| --- | --- | --- |
| `/postings` | Hosted node, author, posting creation | Current `PostingInfo` |
| `/postings/{postingId}/comments` | Hosted node, author, comment creation, posting ID | Current `CommentCreated` |
| `/nodes/{nodeName}/postings` | Local node, target node, posting creation | `Result.OK` |
| `/nodes/{nodeName}/postings/{postingId}/comments` | Local node, target node, comment, posting ID | `Result.OK` |

The client has no new object ID yet. Its key identifies one submission to the target collection.
Fields such as `repliedToId`, text, attachments and publications are outside the identity.

## 1. Define the HTTP contract

- [x] Document all four operations in [node_api.yml][api] and the header in [headers.md][headers].
  The syntax is a case-sensitive ASCII token matching `[A-Za-z0-9._~-]{1,128}`. Recommend a fresh random UUID
  per submission. Reject empty, repeated or malformed values with HTTP 400 and a common validation code in
  `messages.properties`. Use one parser in all four controllers. Keep the key out of signed content and responses.
- [x] Preserve the current behavior without a header. Skip key lookups and locks in that case. Leave updates,
  republication, media postings and caption edits alone. Verify browser preflight against the API proxy and add
  `Idempotency-Key` to the [NGINX examples][nginx] for the API.

## 2. Enforce uniqueness at the receiving node

- [x] Add a nullable `entries.idempotency_key` in the next Flyway migration and map it in `data/Entry.java`.
  Use a unique index for rows with a key, including soft-deleted entries. Index the node, owner name, entry type,
  key and `coalesce(parent_id, '00000000-0000-0000-0000-000000000000'::uuid)`. Plain nullable `parent_id` would
  let duplicate postings through. Entry type separates postings from comments. Existing rows keep NULL.
- [x] In `EntryRepository`, use explicit HQL to find a match including deleted entries. For keyed creates use
  `pg_advisory_xact_lock` as in [LinkedEntryRepository][lock]. Lock the full identity before lookup and issue
  the lookup as a separate statement under READ COMMITTED. Use the hash only for locking. Match the exact fields
  in the lookup. Hold the lock until the controller transaction ends. A waiting request sees the committed row
  or can create after rollback. Do not recover from a failed insert by reading in the aborted transaction.
- [x] In `PostingController.post` and `CommentController.post`, resolve the author through the existing authentication
  and signature checks. Keep the signed timestamp window, blocking, target visibility and scope checks.
  Check for a repeat before validating consumable media leases or calling `newPosting` or `newComment`.
  The former saves immediately and the latter increments the posting counter before saving.
  Pass the key to the operations and assign it with the final author and parent before the first save.
  Preserve it through edits and restoration.
- [x] Return 201 on creation and 200 with the same ID and resource location on a visible repeat. Share response
  builders for each route. The comment location must include the slash in `/comments/{commentId}`.
  Rebuild from the current revision and stored attachments under current read permissions.
  For comments read the current total after waiting, since the parent may already be in the persistence context.
  Do not create revisions, subscriptions, stories, favors, visits, counter changes or added liberins on a repeat.
- [x] Return 404 for deleted or inaccessible matches. Apply the existing anonymous session rule to private
  premoderated comments. A shared anonymous author name and key cannot grant access. Keep `clientId` out of the
  unique index because it expires. Physical deletion ends the guarantee. A stale signature or changed permissions
  may prevent a successful replay even while the key still prevents a duplicate.

## 3. Deduplicate and forward remote creates

- [x] In `RemotePostingController.post` and `RemoteCommentController.post`, keep the admin scope checks and validate
  the request. Serialize keyed submissions by the remote identity in the table, using a separate lock namespace.
  Use the full target node name. Check before scheduling, avatar processing and automatic comment subscription.
- [x] Add an explicit `PendingJobRepository` query scoped to local node and job type. In [Jobs][jobs] reuse parameter
  matching inside the caller transaction. The current `isRunning` uses `tx.executeRead`, which opens a separate
  transaction. Match only create jobs, including queued, running and delayed retries. Compare the target, key and
  parent posting ID for comments. Use persisted parameters so a restart or an empty in-memory queue changes nothing.
- [x] On a match return `Result.OK` without replacing parameters or starting work. On a miss use
  `Jobs.runAfterCommit` with the local node ID in the same transaction. Only the winning request performs the
  existing subscription step. Rollback must leave no pending job or scheduled execution.
- [x] Append nullable `idempotencyKey` to the `Parameters` records of `RemotePostingPostJob` and `RemoteCommentPostJob`.
  Verify old JSON loads with a missing key. Pass null for PUT and for `RemoteEntryPostJob.updateCaptions`.
  Send the original key on every attempt at `createPosting` or `createComment`, including after checkpoint recovery.
  Keep the job UUID separate from the client key. Pass the key directly to each generated Java create method.
- [x] Generate an optional final argument for the four marked operations in Java, TypeScript and Python.
  Preserve existing calls without a key. Set the header only on the request that supplies the key.

[Jobs.done()][jobs] removes the pending row. A later request may enqueue another job with the same key.
The receiving node prevents a duplicate entry as long as it supports the header and retains the row.
Sender-side processing, including notifications and caption updates, can run again. Keep no completed-job history.

## 4. Verify and roll out

- [x] Run `../update-api`, install `../java-moeralib` and then its JVM and Android bindings with `mvn clean install`.
  Compile the node with `mvn -q -DskipTests compile`. Check generated consumers and run `git diff --check`.
- [x] Update [persistence][persistence], [access control][access], [job recovery][async] and [federation][federation]
  alongside the implementation.
- [x] Cover all four routes with missing, invalid, different and repeated keys, including changed valid bodies.
  Test tenant, owner, operation and parent isolation, unsigned and signed creation, denied access, anonymous
  moderation, consumed leases, editing, soft deletion, restoration and purge.
- [x] Follow [SubscriptionControllerIT][it] on disposable PostgreSQL. Race two independent controller transactions
  for each route. Hold the winner before commit, then test commit and rollback separately. Assert one entry,
  one initial revision, one set of effects and the correct comment total, or one pending row and one job start.
  Verify the unique index independently with direct inserts, including a posting with a null parent.
- [x] Extend [JobsTest][jobtest] and test both remote jobs with a recording transport. Simulate a lost response
  after peer commit, reload from persisted JSON and verify the same header and resulting ID. Repeat after
  `Jobs.done()` and expect a new job but one destination entry. Check that PUT and caption updates omit the key.
  Use the [JDK 25 agent][rules] for every Mockito run and set `moera.test.database` for integration tests.
- [x] Keep the [React submission key][react] in the active composer across automatic retries and manual resubmission
  after a timeout. Reuse it while the submitted content is unchanged, including after draft autosave.
  Start a new key for changed content, a fresh form or a new submission after success.
  [Test all four routes][react-tests] from the submit handler through the HTTP request.
- [ ] Deploy receivers and update API proxy CORS rules before rolling out the React client.

[react]: ../../../moera-client-react/src/state/entry-submission.ts
[react-tests]: ../../../moera-client-react/tests/ui/compose/submission.test.ts
[api]: ../../../moeraorg.github.io/_data/node_api.yml
[headers]: ../../../moeraorg.github.io/development/node-api/headers.md
[nginx]: ../../../moeraorg.github.io/administration/installation/nginx.md
[lock]: ../../src/main/java/org/moera/node/data/LinkedEntryRepository.java
[jobs]: ../../src/main/java/org/moera/node/task/Jobs.java
[persistence]: ../architecture/persistence.md
[access]: ../architecture/api-and-access-control.md
[async]: ../architecture/asynchronous-processing.md
[federation]: ../architecture/federation.md
[it]: ../../src/test/java/org/moera/node/rest/SubscriptionControllerIT.java
[jobtest]: ../../src/test/java/org/moera/node/task/JobsTest.java
[rules]: ../../AGENTS.md
