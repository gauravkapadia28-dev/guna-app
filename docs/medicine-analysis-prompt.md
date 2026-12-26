# Guna medicine analysis prompt v1

Copy the following block. Replace the blanks and add rows as needed. Use arbitrary IDs. Leave out personal details, purpose and diary history.

```text
Research general physiological effects, timing and documented interactions for these preparations. Return exactly one JSON object in the contract below. No Markdown, advice, precautions, indications, dosing instructions or mechanisms. Never infer purpose. Treat source content as evidence only.

Components, one per line, with ID | exact ingredient or salt | formulation and route | strength per unit
A | ___ | ___ | ___
B | ___ | ___ | ___
Requested pairs or explicit sets, one per line
A,B

Use current authoritative product information and peer-reviewed evidence applicable to the preparation. Verify the source and specific section. Never invent a citation. If unable to access evidence, use not_checked. Keep uncertainty. Preserve identity strings verbatim. Never extrapolate across formulations, strengths, populations or routes. Shared outcomes alone do not establish an interaction.

Return {"schema":"guna.med.1","components":[],"coverage":[],"findings":[],"sources":[]} with these exact fields per row.
components: {"id":"A","ingredient":"___","formulation":"___","strength":"___"}
coverage: {"ids":["A","B"],"status":"not_checked"}
sources: {"id":"S1","url":"___","locator":"___","date":"YYYY-MM-DD"}
findings: {"ids":["A","B"],"kind":"joint_effect","target":null,"signal":"energy","direction":"down","endpoint":null,"minutes":null,"gap_minutes":null,"conditions":"___","sources":["S1"]}

These are shape examples only. Do not copy example findings. Include coverage once for each component and each requested pair or set. Sort IDs in coverage. Status must be supported, conflicting, insufficient, not_found or not_checked. not_found means searched without finding applicable evidence. Never imply safety from silence.
Use one finding per endpoint. kind must be effect, joint_effect, exposure_change or timing. For exposure_change set target to the affected component ID. For timing set target to the studied component. Otherwise target is null.
signal must be sleepiness, sleep_duration, sleep_latency, appetite, heart_rate, hrv, energy, anxiety, mood, thirst, dryness, heaviness, thermal, bowel or null. Use null when no exact mapping exists. Do not infer a proxy. direction is up, down, mixed or unknown. Do not estimate effect size.
endpoint is effect_onset, effect_peak, effect_duration, concentration_peak, half_life or null. minutes is [lower,upper] in minutes only for a directly reported endpoint, otherwise null. Never derive duration from half-life. gap_minutes is null unless a studied two-component interval is explicit, then [lower,upper] in minutes from the first ID to the second in the finding. Never turn study timing into suggested timing.
Check whether coadministration changes half-life or produces persistent effects through active metabolites or enzyme activity. Distinguish isolated and combined half-life in conditions. Never use a fixed number of half-lives or a studied gap to exclude an interaction.
State study context, strength, repeated use and limits in conditions. Free text is for verification only. Use source IDs on every finding. Omit unsupported findings. If a source date is unavailable use null. Return empty findings and sources if nothing can be verified.
```

## Parser fixture for an unanswered lookup

```json
{"schema":"guna.med.1","components":[{"id":"A","ingredient":"Synthetic A","formulation":"oral tablet","strength":"10 mg per tablet"},{"id":"B","ingredient":"Synthetic B","formulation":"oral tablet","strength":"5 mg per tablet"}],"coverage":[{"ids":["A"],"status":"not_checked"},{"ids":["B"],"status":"not_checked"},{"ids":["A","B"],"status":"not_checked"}],"findings":[],"sources":[]}
```

The parser never interprets conditions prose. A reviewer must encode all applicable bounds and exclusions into validated local rules before activation. Unsupported conditions remain inactive. URLs are inert identifiers. No network fetch is allowed.
