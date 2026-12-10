# Adding a language

Choose a language tag and use it consistently in settings, translation catalogs, and push registration.
For tags with a script or region, check browser auto-detection and mail language matching. FCM Relay currently accepts
tags of up to eight characters in both the [registration handler][relay-register] and the [database][relay-db].

## moera-client-react — React interface

1. Create `src/i18n/locales/<tag>/message.json` from the [English catalog][react-en].
2. Translate its values. Preserve ICU argument names and use the new language's plural forms.
3. Import the catalog in [`src/i18n/index.ts`][react-i18n].
4. Add the catalog to `LANGUAGE_RESOURCES`.
5. Add the tag to `LANGUAGES_SUPPORTED`.
6. Add the tag and its native display name to the `language` setting in [`src/api/settings.ts`][react-settings].
   Settings and sign-up use this list.
7. Add the language to the React project in Tolgee.
8. Add the tag to `tolgee.push.language` in [`package.json`][react-package].
9. Sync the React catalog to Tolgee before exporting it to FCM Relay.
10. Check manual selection in Settings and sign-up.
11. Check automatic selection with the new language in the browser's preferences.

## moera-client-android — Android interface

1. Create `app/src/main/res/values-<qualifier>/strings.xml` from the [English resources][android-en].
   Use the Android resource qualifier for the selected tag.
2. Translate the strings. Preserve format arguments such as `%1$s`.
3. Switch languages in the app and check a native label, such as the notification action.

## moera-fcm-relay — Push notifications

1. Create `src/pushrelay/i18n/locales/<tag>/message.json` by running the local Relay
   `scripts/import-translations` script, if present. Otherwise, copy `instant-summary.*`, `feed-title.*`,
   and `new-posts-newsfeed` from the React catalog as flat keys.
2. Import the catalog in [Relay i18n][relay-i18n].
3. Add the catalog to `LANGUAGE_RESOURCES`.
4. Add the tag to `LANGUAGES_SUPPORTED`.
5. Build FCM Relay.
6. Verify the text of a push notification on an Android device registered with the new language.

## moera-node — Email

1. Add the tag to `email.language` in [`options.yaml`](../src/main/resources/options.yaml).
   React synchronizes the interface language to this setting.
2. Add the tag to `normalizeLanguage()` in [`MailService.java`](../src/main/java/org/moera/node/mail/MailService.java).
3. Translate the plain-text templates for `email-confirm`, `password-reset`, and `complaint-added` into
   `_<tag>.hbs.html` variants in the [mail template directory][mail-templates].
4. Translate the HTML templates for those three mail types into `_<tag>.html.hbs.html` variants.
5. Translate the shared footer into `part/bottom_<tag>.hbs.html`.
6. Include the translated footer from each new HTML template.
7. Check the subject and both body formats of a test message.

## moeraorg.github.io and moera-client-react — Sheriff Policy, if translated

1. Add `license/sheriff-policy-<tag>.md` to the website.
2. Add the tag to [`_data/license_nav.yml`][license-nav].
3. Add the tag to [`getSheriffPolicyLanguage()`][sheriff] in React.
4. Open the policy link from the sign-up form in the new language.

## moera-node — Recommendation language detection

Add the language to `SUPPORTED_LANGUAGES` in [`EntryLanguageDetector.java`][entry-language-detector].
This Lingua list applies to the subject and text of posts and comments.

## moera-node — OCR language detection

OCR post-processing uses a separate list limited to languages supported by the OCR service and backed by a
LanguageTool spelling dictionary in Moera Node. Check both before extending the list.

1. Add the Lingua language to `SUPPORTED_LANGUAGES` in [`OcrSpace.java`][ocr].
2. Add the matching LanguageTool module to [`pom.xml`](../pom.xml).
3. Add the Lingua-to-LanguageTool locale mapping to `languageTools` in [`OcrSpace.java`][ocr].
4. Check OCR post-processing with an image containing text in the new language.

## moera-search — Language detection and indexing

1. Add the Lingua language to the detector in [`LanguageAnalyzer.java`][search-analyzer].
2. Add language-specific subject, body, and media-text fields to [`IndexedDocument.java`][search-document].
   Use the existing Russian fields as a reference.
3. Populate the new fields in `LanguageAnalyzer.analyze()` when the detector identifies the new language.
4. Include the new fields alongside the default fields in `LanguageAnalyzer.getSearchFields()` for queries in
   the new language.
5. Define the new fields in the [OpenSearch mapping][search-mapping] with a suitable language analyzer.
6. Apply the mapping before deploying the search code that writes or queries those fields.
7. Reprocess existing postings, comments, and media text through the updated search ingestion.
8. Verify that queries with inflected words find both new and reprocessed content.

[react-en]: ../../moera-client-react/src/i18n/locales/en/message.json
[react-i18n]: ../../moera-client-react/src/i18n/index.ts
[react-settings]: ../../moera-client-react/src/api/settings.ts
[react-package]: ../../moera-client-react/package.json
[android-en]: ../../moera-client-android/app/src/main/res/values-en/strings.xml
[relay-i18n]: ../../moera-fcm-relay/src/pushrelay/i18n/index.ts
[relay-register]: ../../moera-fcm-relay/src/pushrelay/rpc/methods/register.ts
[relay-db]: ../../moera-fcm-relay/migrations/V2__clients_table.sql
[mail-templates]: ../src/main/resources/templates/mail/
[web-templates]: ../src/main/resources/templates/
[license-nav]: ../../moeraorg.github.io/_data/license_nav.yml
[sheriff]: ../../moera-client-react/src/util/sheriff.ts
[entry-language-detector]: ../src/main/java/org/moera/node/text/EntryLanguageDetector.java
[ocr]: ../src/main/java/org/moera/node/ocrspace/OcrSpace.java
[search-analyzer]: ../../moera-search/src/main/java/org/moera/search/index/LanguageAnalyzer.java
[search-document]: ../../moera-search/src/main/java/org/moera/search/index/IndexedDocument.java
[search-mapping]: ../../moera-search/doc/mappings.txt
