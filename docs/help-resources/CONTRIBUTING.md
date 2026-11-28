# Maintaining the resource catalogue

Add or correct one attributed record in `catalog.json`, using an existing category
and declared device tag. Give it a stable lowercase ID; keep that ID when correcting
its title or URL so existing reading places can still resolve. Add a device label
to `categories.json` only when it improves browsing. Do not duplicate URLs.

Required fields are `id`, `title`, `description`, `category`, `related_categories`,
`resource_type`, `provider`, `url`, `device_tags`, `system_tags`, `skill_level`,
`source_type`, `last_verified`, `last_checked`, `review_interval_days`, `status`,
`notes` and `user_note`. Follow an existing record for the exact JSON types.

Use the creator's original title and provider name. Write an original, short summary;
do not copy articles or package media. `notes` explains editorial decisions for
maintainers. `user_note` contains only useful, concise guidance for readers.

Classify a first setup walkthrough as beginner; material assuming emulator or file
management knowledge as intermediate; firmware, specialist configuration or recovery
as advanced. An official resource comes from the responsible developer or vendor.
An independent creator is not an official developer; a forum or user discussion is
community material. Preserve those distinctions.

Open the exact HTTPS destination and verify the title, author, intended device or
emulator, current instructions and any security-sensitive prerequisites. Check the
original YouTube video/channel, not a repost. A successful HTTP response alone does
not establish current or safe instructions. Do not add ROM, BIOS, credential,
stream-extraction or unauthorized content downloads. New hosts require explicit
editorial review before joining `approved_hosts`; never broaden the URL validator.

Set `last_checked` to the date actually inspected. Set `last_verified` only when the
resource is suitable for active recommendation. Use `null` where verification is
unestablished. Dates are not automatically advanced by builds or schema checks.
Use a 90-day interval for changing installation/firmware guides and 180 days for
stable official documentation or community destinations.

Mark an outdated, access-blocked, misleading or unresolved record `review`, with a
specific reason in `notes`. Review records are excluded from the app's active list.
Mark a removed/dead resource `retired` rather than silently pointing its ID at a
different creator or topic. Record a replacement separately where appropriate.

Run the offline schema command in the README and review the resulting app cards
and original destinations. Submit the JSON and source/review notes together through
the project's normal contribution process. Network availability is deliberately not
a mandatory build dependency. A catalogue edit is an application input and requires
its affected review; contributor prose alone is not bundled.
