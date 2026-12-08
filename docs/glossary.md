# Glossary

Code uses the Identifier column; user-facing text uses the IAST term with its meaning.

| Term | Identifier | Meaning |
| --- | --- | --- |
| doṣa | dosha | one of three functional principles: Vāta, Pitta, Kapha |
| Vāta | vata | movement; dry, light, cold, rough, subtle, mobile |
| Pitta | pitta | transformation; hot, sharp, slightly unctuous, liquid |
| Kapha | kapha | structure; heavy, cold, soft, unctuous, stable |
| guṇa (of the mind) | guna | one of three mental qualities: sattva (clarity), rajas (agitation), tamas (inertia) |
| guṇa (physical) | quality | one of the twenty physical qualities, in ten opposite pairs (`data/classical/qualities.json`) |
| rasa | taste | taste: sweet, sour, salty, pungent, bitter, astringent |
| vīrya | potency | potency: hot or cold |
| vipāka | vipaka | post-digestive effect: sweet, sour or pungent |
| prabhāva | prabhava | a specific action that overrides the other descriptors |
| agni | agni | digestive capacity; states sama (balanced), tīkṣṇa (sharp), manda (slow), viṣama (irregular) |
| kriyākāla | kriyakala | Suśruta's six stages of a doṣa building toward illness: sañcaya (accumulation), prakopa (aggravation), prasara (spread), sthāna-saṃśraya (localisation), vyakti (manifestation), bheda (differentiation) |
| dhātukṣaya | dhatu_kshaya | depletion of the tissues; the route to the depletion type of low |
| āvaraṇa | avarana | obstruction of Vāta; the route to the obstruction type of low |
| ojas | ojas | the essence of vitality; depletion shows as fear, weakness, brooding, dryness, dejection |
| viruddha āhāra | viruddha | incompatible food |
| sātmya | satmya | suitability, including suitability through habit |
| okasātmya | okasatmya | suitability acquired by habit |
| padāṃśika krama | padamshika_krama | changing a habit gradually, a quarter at a time |
| ṛtucaryā | ritucharya | seasonal regimen |
| ṛtu | season | one of the six seasons, two months each (Ca. Sū. 6.4) |
| ādāna | adana | the half of the year that draws strength away: śiśira, vasanta, grīṣma |
| visarga | visarga | the half of the year that gives strength back: varṣā, śarad, hemanta |
| śiśira | shishira | late winter |
| vasanta | vasanta | spring |
| grīṣma | grishma | summer |
| varṣā | varsha | the rains |
| śarad | sharad | autumn |
| hemanta | hemanta | early winter |
| ṛtusandhi | sandhi | the junction of two seasons: the last seven days of one and the first seven of the next, when regimens change gradually |
| dinacaryā | dinacharya | daily regimen |
| laṅghana | langhana | lightening (in this app: lighter food and more movement, never fasting) |
| bṛṃhaṇa | brimhana | nourishing |
| abhyaṅga | abhyanga | oil massage |
| udvartana | udvartana | dry powder massage |
| prakṛti (of a food) | food_nature | a food's inherent qualities |
| karaṇa | processing | how a food is prepared |
| saṃyoga | combination | a combination of foods |
| rāśi | quantity | quantity |
| deśa | place | place: where food grows and where it is eaten |
| jāṅgala | dry | dry land; a land type for `home_land` and `stay` |
| ānūpa | marshy | marshy land; a land type for `home_land` and `stay` |
| sādhāraṇa (deśa) | mixed | land of the mixed kind; a land type for `home_land` and `stay` |
| kāla | time | time of day, season, stage of a condition |
| upayoga-saṃsthā | eating_rules | the rules of eating |
| upayoktā | eater | the person eating |

## Learning terms (stage 5)

These are the app's own terms, not classical ones. Code uses the Identifier column.

| Term | Identifier | Meaning |
| --- | --- | --- |
| sign target | sign_target | something he logs that the doṣa loads should forecast: body signs per doṣa, heaviness after meals, next-day bowel (ADR-006 §1) |
| measurement model | measurement_model | the fitted link from a doṣa load to a sign target: sign = a + b · load + c · phase (ADR-006 §2) |
| ledger variant | ledger_variant | one way of computing the ledger, run as a forecasting method: quality only, one property added, the texts' weights, or the fitted weights (ADR-006 §2) |
| parameter fit | parameter_fit | a learned value with its 80% interval, n and basis, stored in `parameter_fits` (ADR-006 §3) |
| basis | basis | where a value comes from: `prior` (default, not yet learned) or `learned` (from his entries) |
| fade time | tau | how long an item's effect lasts, in hours (τ); a prior until learned, never shown as classical (ADR-005 §5) |
| exposure | exposure | how much of an item he had on a day (dose), whether it came from an offered set or he started it himself, and the context (ADR-006 §5) |
| dose | dose | 1 for a measure done, its share for a paced step, the portion weight for a food, 0 for a known not done; no log is unknown |
| pair effect | pair_effect | how much two items together differ from the sum of each alone; starts at zero and moves only as co-occurrences pile up (ADR-006 §4) |
| washout | washout | the gap between two arms of a comparison, so one arm's effect has faded before the next starts (ADR-004 §2, ADR-006 §6) |
| claim | claim | a classical rule stated as a testable prediction: the outcome it is judged on and the direction the text implies (ADR-006 §7) |
| falsification ledger | falsification_ledger | the list of claims with their evidence and states |
| prospective evidence | prospective | evidence from entries made after the claim was registered |
| retrospective evidence | retrospective | evidence from entries that existed before the claim was registered; labelled so |
| open | open | claim state: fewer than 20 known units |
| holding | holding | claim state: the 80% interval lies on the side the text implies |
| reversed | reversed | claim state: the 80% interval lies on the other side |
| weakening | weakening | claim state: was holding at an earlier check; the interval now includes zero and the estimate has fallen by half or more |
| inconclusive | inconclusive | claim state: none of the others |
| may be chance | bh_filtered | a result the false-discovery check (Benjamini–Hochberg, q = 0.10) filtered; still shown, with this label |
| knowledge version | knowledge_version | a reference data file's name, version and hash, recorded when first seen; a change re-scores what was derived from it (ADR-006 §8) |
| evidence tier | tier | how strong the design behind an estimate is: A (a randomised comparison he set up), B (menu varied at random), C (observed, not tested), D (prior only: a classical rule or a study) (ADR-004 §1) |
