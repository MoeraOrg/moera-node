# Presentation and integrations

[Architecture index](../architecture.md)

## Built-in Web UI

The Web UI serves limited clients, search engines, and AI agents. The full `moera-client-react` application is external.
Node policy, client discovery headers, and user-agent classification determine whether a request receives HTML,
virtual-page metadata, or a redirect. [UI controllers](../../src/main/java/org/moera/node/ui) prepare models for
[Handlebars templates](../../src/main/resources/templates). The frontend build packages local static assets and styles.

For virtual pages and postings, `HEAD` serves discovery metadata even when the Web UI is disabled. Local redirects
still apply, but `HEAD` skips automatic redirects to the client, model preparation, and HTML rendering.
[VirtualPageInterceptor](../../src/main/java/org/moera/node/global/VirtualPageInterceptor.java) completes simple
requests before the controller transaction. Controllers handle routes that require parameter validation or dynamic
headers. Posting pages use a [projection](../../src/main/java/org/moera/node/data/PostingViewAccessData.java)
to apply the [access rules](api-and-access-control.md#protect-every-representation) of `GET` without loading bodies.
HTML and media helpers must preserve those permissions and resolve backend-specific URLs.

## Discovery and text

`PublicPageOperations` persists moment ranges for stable timeline/comment pagination, not rendered HTML.
RSS/sitemap controllers expose public output, while jobs/receptors maintain pagination and sitemap records.
`IndexNowClient` scans changed entries, submits URLs grouped by host, then records successful submission separately.
Moera Search instead consumes [peer notifications](federation.md#search-subscribers) and owns an external index.

The [text package](../../src/main/java/org/moera/node/text) converts bodies, sanitizes presentation, derives headings,
and extracts references. [LinkPreviewController](../../src/main/java/org/moera/node/rest/LinkPreviewController.java)
fetches metadata directly or through linkpreview.net and owns preview media. Direct page parsing stops after the head
with a bounded input stream. Page and image requests connect only to public addresses in every profile, including
after redirects. A failed image download leaves the metadata available.
Previews embedded in `Body` participate in its signature. Producers use stable media references there and resolve
expiring URLs when rendering or responding. Editor-side preview production belongs to the client.

## Adapters

| Adapter | Node-side responsibility | Implementation |
| --- | --- | --- |
| Mail | Localized templates, recipient/verification policy, SMTP preparation | `mail/MailService` |
| FCM relay | Signed mobile push calls and client registration | `api/pushrelay/FcmRelay` |
| IndexNow | Changed-URL submission and progress marker | `indexnow/IndexNowClient` |
| linkpreview.net | Metadata retrieval for configured hosts | `linkpreviewnet/LinkPreviewNet` |
| Naming | Registered-name location/key lookup | `api/naming` |
| OCR.Space | Recognition transport; local jobs apply results | `ocrspace`, `operations/OcrJob` |
| S3 | Byte transfer/presigning; separate worker publishes metadata | `media/awss3` |

Paths are relative to [src/main/java/org/moera/node](../../src/main/java/org/moera/node). Naming/peer workflows belong
to [federation](federation.md), OCR to [media](media.md#processing), and S3 to [storage](media-storage.md#s3-migration).
[Client delivery](asynchronous-processing.md#client-delivery) owns WebSocket, SSE, FCM, and mail recovery semantics.

Deployment configures service endpoints/credentials and transport; hosted `Options` supplies node policy and identity.
Adapters do not share one uniform retry/durability contract. Their external effects are not part of a local database
transaction.
