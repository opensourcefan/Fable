# Audit Report — Chunk [XX]: [Chunk Name]

* **Cycle ID:** `[YYYY-MM-vX.Y.Z-model]`
* **Date:** `[YYYY-MM-DD]`
* **App Version / Commit:** `[vX.Y.Z / short-sha]`
* **Auditor Model:** `[Model Name]`
* **Scope Inspected:** `[List key directories/files actually read]`

---

## 1. Executive Summary

* **Overall Health Rating:** `[Strong / Solid with Gaps / Needs Attention / High Risk]`
* **Findings Breakdown:** `P0: X | P1: X | P2: X | P3: X`
* **High-Leverage Quick Wins (`⚡ QUICK WIN`):** `X`
* **Top 3 Takeaways:**
  1. ...
  2. ...
  3. ...

---

## 2. Top "Little Changes → Huge Wins" (`⚡ QUICK WIN`)

| ID | Title | Location (`file:line`) | Effort | Risk | Tradeoff | Expected Payoff |
| :--- | :--- | :--- | :---: | :---: | :---: | :--- |
| `C[XX]-QW1` | ... | `path/to/file:123` | S | Low | Pure Win | ... |

### 2b. Speed, Usability & Access Tradeoff Callouts *(Optional — include if any finding has a real tradeoff)*

| Finding ID | Tradeoff Verdict | What Fixing Might Cost (Speed / Clicks / Clutter / Access) | Recommended Sweet Spot / Worthy Sacrifice? |
| :--- | :---: | :--- | :--- |
| `C[XX]-YY` | `Tradeoff — Worth Weighing` / `Worthy Sacrifice` | ... | ... |

---

## 3. Detailed Findings

*(Order by Severity: P0 → P1 → P2 → P3. Every finding MUST be backed by direct code evidence.)*

### `[C[XX]-01]` [Short Descriptive Title]
* **Severity:** `P0 / P1 / P2 / P3`
* **Quick Win:** `Yes (⚡ QUICK WIN) / No`
* **Tradeoff Verdict:** `Pure Win` | `Tradeoff — Worth Weighing` | `Worthy Sacrifice / Optional`
* **Location:** `[relative/path/to/File.ext#L10-L45]`
* **What the User Actually Sees / Feels:**
  Plain-English description of how this presents to a real user (or explicitly note when it is invisible in single-admin LAN use and only presents under multi-user/edge conditions).
* **Speed / Usability / Access Tradeoff:**
  State explicitly whether fixing this makes the app faster, has zero UX cost, or trades away speed, instant access, click count, or visual cleanliness — and whether the current behavior may be a worthy sacrifice.
* **Evidence & Failure Mechanism:**
  Exact trace of what the code does today and under what condition it fails, leaks, lags, or degrades UX.
* **User / Live-App Impact:**
  Concrete effect in production (data integrity, UI freeze, wrong visibility, wasted CPU/RAM, etc.).
* **Recommended Fix (Conceptual — No Code Edits Yet):**
  Minimal, surgical fix approach (incorporating the lowest-friction sweet spot if a tradeoff exists).
* **Regression & Side-Effect Check:**
  Adjacent callers, DB/migration impact, or UI modes (including Phone Mode lock) to verify before implementing.
* **Suggested Verification:**
  Exact unit/integration test or live check needed to prove the fix.

---

## 4. Areas Verified Clean (No Issues Found)

Briefly list critical files/paths inspected in this chunk that passed scrutiny so future audit cycles know what was already checked at this version:
* `path/to/file` — checked for [X], confirmed safe because [Y].

---

## 5. Deferred / Out-of-Scope Observations

Note any cross-chunk issues spotted while reading code that belong to another chunk (e.g., `→ Hand off to Chunk 02`).
