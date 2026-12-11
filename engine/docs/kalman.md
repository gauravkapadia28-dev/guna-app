# Local-level Kalman filter (`kalman_level`)

Module `guna_engine.analysis.methods.kalman` (#267; ADR-004 §3). A smoothed level of a daily rating and its uncertainty (Durbin & Koopman, *Time Series Analysis by State Space Methods*, ch. 2). It forecasts every gaussian target and starts in shadow.

- **Model:** the day's value is the level plus noise (`s2_e`); the level takes a random step each day (`s2_w`).
- **Gaps:** a day with no value only widens the level's variance. It is never read as zero (ADR-003).
- **Fit:** `q = s2_w / s2_e` is the most likely of 0.01, 0.03, 0.1, 0.3, 1 and 3 (a tie keeps the smaller); `s2_e` has a closed form.
- **Forecast:** `mu` is the level, clipped to the field's range. `sigma` adds the level's variance, one `s2_w` per day from the last known day to the window, and `s2_e`; it is never below 1% of the range.
- **Little data:** with fewer than 3 known days it gives the target's prior (`basis: "prior"`).
