# Item profiles

`guna_engine.items` loads and checks item files under `data/schemas/item_profile.schema.json`
(ADR-005 §1). `load_items(name)` refuses a file that `validate_items` finds problems in, and
`item_by_id(items, id)` looks one up.

`validate_items` reports, in plain words:
- missing required fields;
- a property not allowed on the class (`rasa` and `vipaka` only on food and drink, `virya` on
  food, drink, applied and substance, `dosha_action` on measure, action and environment);
- an empty property list, or a strength outside (0, 1]: a property the item lacks is left out,
  never written as zero (ADR-003);
- a non-measure with no property at all;
- a fade class that doesn't fit the class: taste, potency and post_digestive for food and drink,
  effect for everything else;
- a fade prior that breaks `low_hours < median_hours < high_hours`, or a wide default that isn't a
  quarter to four times its median (ADR-005 §5);
- a missing source (hard rule 6);
- a `dominant_property` the item lacks.

`items_ca_su_27.json` converts the 17 foods of `foods_ca_su_27.json`, which is kept. Qualities
become `guna`, tastes become `rasa`, and an after-digestion phrase becomes `vipaka`. No
description names potency, so no item has `virya`. "Slightly" gives strength 0.5.
