# Medicine research and lookup

**Proposed pre-release feature 1 of 8.** This is a build plan. It authorizes no change to [the privacy and medicine rules](../CLAUDE.md). The phone release stays on hold.

## What someone should be able to answer

1. What exactly is in this product, including every ingredient and strength?
2. What is it generally used for, and what is known about how it works?
3. Which effects might matter when reading my diary, when were they observed in studies, and what remains uncertain?
4. Where did each claim come from, how current is it, and does it apply to this preparation?

A person can research a medicine without adding it, save a profile without identifying it, and record a dose without doing research. Reading a page never indicates that someone took a medicine or has a condition. No dosage selection, interaction clearance, suggested alternatives, changes, reminders or treatment ranking.

## Walkthrough

**From Medicines.** Put a “Look up” action above the list and “Research” beside each active or stopped item. A blank lookup opens an empty search, with examples of supported inputs and the library date. Opening from a saved medicine starts a local search using its name and form. Show the original name unchanged. Never treat the profile's first dose as package strength.

**From Add or Edit.** “Check this product” opens the same screen over the unfinished form. Back restores every field and scroll position, including incomplete effect rows. From a dose entry, show “About this medicine” only after a profile is selected. Returning preserves time, amount, taken/skipped status and notes. No additional tap on the normal recording path.

**Identify.** Type a brand, generic ingredient, combination or reviewed local-language alias. Result rows show the full brand with suffix, manufacturer, market, form, release type and each ingredient with strength per unit. Offer filters only when they distinguish results. A comparison view lines up differing fields and asks the user to check the strip, box or leaflet. A single hit still needs checking. A person can open an ingredient page without asserting a product match.

**Worked example, fictional data.** “Sample A” finds an ordinary tablet, “Sample A SR” and “Sample A Plus”. The last has a second ingredient. Typing “Sample A” never selects the first. Typing “Sample A SR” puts that exact name first. If the pack says a different strength, show “Strength differs” and leave the match unresolved. A handwritten cue remains usable for logging. No inference from colour, shape or transliteration.

**Read.** The first screen shows the product identity, scope of the match, short general-use summary, review date and coverage gaps. Expand sections independently.

| Section | Contents and limits |
|---|---|
| Composition | Ingredients, salt, amount and denominator, route, formulation and release. Show which fields are unknown. |
| What it does | Separate labelled uses, mechanism, and findings from studies. Never infer the user's reason for taking it. |
| Relevant to my diary | Group supported findings by sleep, energy, appetite, mood, bowel and other existing signals. Each row explains the measured outcome and evidence. No automatic direction or magnitude in the profile. |
| Timing | Show sourced endpoints with units, preparation and study context. Distinguish time to peak concentration, half-life and reported symptom onset. Leave absent endpoints blank with an explanation. |
| Warnings and limits | Prominent source-backed precautions with jurisdiction and date. An incomplete review must say so. No computed “safe together” verdict or personalised advice. |
| Sources | Each claim opens its own citation, section or page, population, source date, reviewer date, limitations and any conflicting findings. Read the reviewed summary offline. |

For combinations, separate evidence about the complete product from evidence about individual ingredients. Do not add effects together. Do not infer a guṇa or doṣa from a drug class or symptom. Keep subjective experience separate for its own future plan.

**Return or save.** Default action is Back. A separate “Use name and form” action on a checked product previews a field-by-field difference in Add/Edit. Only selected changes enter the draft. Require the normal Save to persist. Never overwrite a nickname, hidden doses or existing fields silently. Ingredient-only pages offer no profile autofill. First release rechecks the match on reopening and stores no persistent personal product link.

## Identification rules

- Keep original strings for display. Build separate search keys with Unicode normalization, case folding and whitespace cleanup. Preserve meaningful punctuation, decimal strength, suffixes, salts, ratios, route and modified-release markers.
- Rank full exact names, curated aliases, ingredient sets, then prefix suggestions. Typo suggestions are visibly labelled and require a new search. Never select by popularity. Return ties together in stable order.
- Compare a combination as a set of ingredient identities with individual strength denominators. Missing an ingredient, an incompatible unit or an extra component blocks a product match. Never equate a tablet amount with a liquid concentration.
- Distinguish “Possible products”, “Ingredient information only”, “Details conflict”, “Outside library coverage” and “Library unavailable”. No result ever blocks logging. AYUSH, proprietary mixtures and supplements keep their own declared composition and evidence scope. Never translate a traditional name into an assumed pharmaceutical equivalent.
- Design inputs include [Indian medicine references](Reports/Distill/Cards/S03a.md), [substance identity](Reports/Distill/Cards/S03b.md) and [medication diary distinctions](Reports/Distill/Cards/S04a.md). These are design notes, never product evidence.

## Research and review process

1. Define a public, non-personal pilot coverage list. Include single ingredients, similar brands, combinations, different release forms and at least one documented coverage gap. Publish a coverage manifest. Never derive the public list from the private profile.
2. Establish identity using a dated, market-specific product insert or manufacturer label. Check the relevant regulator and record its scope. A historical [CDSCO combination list](https://www.cdsco.gov.in/opencms/resources/UploadCDSCOWeb/2018/UploadApprovalNewDrugs/dciApprovedfdc.pdf) is dated evidence only. Verify current information separately. Check redistribution terms before importing any dataset or excerpt.
3. Research by ingredient, route, formulation, outcome and population. Review local prescribing information first. [DailyMed](https://www.dailymed.nlm.nih.gov/dailymed/about-dailymed.cfm) can provide US label context. Keep jurisdiction and approval status explicit. Use [PubMed](https://pubmed.ncbi.nlm.nih.gov/about/) to locate reviews and studies, then inspect the underlying publication. Search snippets alone cannot support a claim.
4. Record study design, comparator, duration, endpoint, direction, uncertainty and applicability. Preserve denominators and comparator rates when reporting frequency. Keep observed associations, label reports and mechanistic hypotheses distinct. Show disagreement side by side. Never treat an unreported effect as absent.
5. A second reviewer checks product identity, citation support, omissions and wording. Require qualified clinical review for clinical summaries before publication. Automated extraction can propose candidates only. Unreviewed material stays outside the released library.
6. Stamp each item with review and next-review dates. Check for label changes, corrections, retractions and withdrawals before each library release. Flag overdue material. Suppress withdrawn claims on update. Offline copies cannot know about changes published since the last update, so show the installed date.

## Offline delivery and missing products

Ship a baseline library inside the signed APK. No internet permission, WebView, automatic browser launch, remote autocomplete, telemetry, external AI call, clipboard monitoring or background polling. Searches stay in memory. Clear them when the lookup closes. Keep queries, result IDs and personal names out of logs, crash text, saved state, backups and exports. Avoid keyboard learning and use the same screen protection as the diary.

**No match.** Offer “Check the spelling”, “Search an ingredient” and “Continue with my own name”. Show a checklist of details needed for identification. Research can happen separately, outside Guna. There is no outgoing request file or automatic sharing. The offline fallback cannot provide instant research on an uncovered product.

**Update without a phone release.** Proposed second delivery path, contingent on having a trusted publisher. Use Android's document picker for a reviewed, signed public library file. Verify its signature against a pinned publisher key with an established platform library before parsing the contents. Keep the signing key separate from APK signing. Enforce file, nesting, record and string limits. Reject unknown formats, broken references, duplicate IDs, rollback and incompatible versions. Show version, review date, changes and withdrawals before confirmation. Stage in app-private no-backup storage, swap atomically and retain the working library on failure. Never use personal-pack import. If no publisher is available, ship updates through signed APKs only and say so in the UI.

## Implementation contracts

| Component | Proposed change |
|---|---|
| Public reference data | Define a versioned JSON schema under `data/schemas/`. Build a reproducible UTF-8 library and alias index in `engine/src/guna_engine/data/`. Keep synthetic fixtures separate from production records. |
| Product | Stable ID, revision, market, manufacturer, full display name, reviewed aliases with language, route, form, release, ingredient list, identity citations, review status. Each ingredient has its own ID, label, salt, decimal amount string, unit and denominator. |
| Evidence | Claim ID, subject type and ID, topic, plain-language text, evidence type, jurisdiction, study context, limitations, optional diary topic tags, source IDs and locators, review dates and status. Each source records title, issuer, version/date, identifier or URL and reuse decision. |
| Engine | Add `medicine_reference.py` with a pure loader, validator, search and detail reader. Keep the index immutable per library revision. Fail closed on invalid data. Existing diary and estimates remain available even if the library fails. |
| Bridge | Add read-only `medicine_reference.status`, `.search`, `.detail` and `.source` under the same prefix in `bridge.py`. Search takes query, optional form/market and page token. Return revision, scope, candidate IDs, match reasons and conflicts. Detail requires ID and revision. A revision change prompts a fresh search. No store handle or profile ID required. |
| Android | Add a dedicated Compose screen and ViewModel under `medicines/`. Debounce typing, cancel stale requests, keep results paged and run loading off the UI thread. Open from Medicines and the existing dose form without reconstructing the parent. Add an offline Guide page. |
| Safety boundary | Keep `pack.medicines`, `medicine.save`, `medicine.stop` and `medicine_dose` semantics unchanged. Do not call `FormInput.withMedicine` for lookup. Preserve `doseDetails` and `moreDoses`. No personal database migration or new Health Connect permission. |

The [current exposure calculation](../engine/docs/medicine.md) uses the first profile dose and a simplified timing curve. Missing effect size already has a numerical default. Therefore even an apparently incomplete imported effect could change estimates. The lookup path must never write classes, dose amounts, timing curves or effects. A separate reviewed proposal would be needed for assisted model configuration.

## Build order and acceptance gates

Work through one packet at a time. Each should leave the normal diary usable.

1. **Identity and evidence fixtures.** Approve a sample card, source policy and pilot coverage. Create fictional collision, combination, unsupported, stale and conflicting cases. Reject unreviewed production claims, missing locators and invalid units in the build.
2. **Offline reader.** Implement the schema, compiler, index, bridge and Python tests. Verify ranking, suffixes, multilingual aliases, decimal units, reversed ingredient order, missing components and stable pagination. Verify a corrupt library leaves diary startup intact.
3. **Research screen.** Build search, compare, detail and citation navigation with synthetic data. Exercise no results, rapid typing, offline cold launch, revision change, TalkBack, large text and narrow screens. Verify a stale response cannot replace a newer query.
4. **Diary entry points.** Add the three routes and explicit draft preview. Test Back, cancel, rotation and interrupted editing with multiple doses, stopped medicines and unsaved dose details. Compare profile history, dose rows, estimates and frozen outputs before and after browsing. Require identical results.
5. **Content and updates.** Run the review process on the pilot. Check identical names across markets manually. Test interrupted, altered, stale and valid updates if the optional importer ships. Keep the previous valid revision on failure. Confirm that a restored phone can still log without restoring the library.
6. **Release verification.** Run engine pytest in UTF-8 mode, Ruff, Android unit and Compose tests, lint and release APK checks. Inspect the merged APK for network permissions. Run on a real phone in airplane mode. Time cold load and repeated queries at pilot scale, inspect logs for synthetic markers and verify no search traces in export or backup. Record the build, library revision and results.

**Ready for release** when an unfamiliar covered product can be checked against its pack, a claim can be traced offline, an ambiguous product stays unresolved, and a missing product can still be logged. Require a reviewed, useful pilot library before calling this feature complete. A working search screen with only sample data does not qualify.

## Decisions before coding

- Confirm the missing-product route. The default above maintains the offline rule. Any external query requires a separate privacy decision covering exactly which terms leave the phone, the destination and consent.
- Choose pilot coverage and who will review it. Keep private product lists outside the repository. Decide whether a signed file update channel is worth maintaining alongside APK updates.
- Confirm whether research should remain informational or whether a later proposal should allow individually reviewed evidence to inform estimates. The initial implementation keeps these independent.
