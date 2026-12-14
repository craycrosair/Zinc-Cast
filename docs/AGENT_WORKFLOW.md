# Zinc Cast — Agent Workflow (operative)

Claude Code is the **sole controller**. Antigravity (agy) is a subordinate implementer launched only
by Claude through `~/ZincCast-Setup/bin/zc agy-run` (hardened bubblewrap sandbox). The user approves
tasks and results and acts only where personal authorisation is required (§6).
Rationale and security evidence: `~/ZincCast-Setup/06_AGENT_WORKFLOW.md`,
`~/ZincCast-Setup/08_ANTIGRAVITY_SANDBOX_SECURITY_REVIEW.md`.

## 1. Task sequence (serial; one repository writer at any moment)
| # | Step (performed by Claude) | Lock |
|---|---|---|
| 1 | Inspect and write a bounded brief (T1) in `~/ZincCast-Setup/tasks/<id>/brief.md`; get user approval | none |
| 2 | `zc snapshot <id> --scope <path> …` (branch, HEAD, status, staged/unstaged diffs, SHA-256 manifest, in-scope content backup) | none |
| 3 | `zc lock acquire antigravity <id>` | antigravity |
| 4 | `zc agy-run <id> --prompt-file <brief> --mode accept-edits` (background; Claude waits, makes no repo writes) | antigravity |
| 5 | `zc scope-check <id>`: FAIL on out-of-scope change, deletion of pre-existing files, new symlinks, protected-path, Git-state or agent-config change | antigravity |
| 6 | `zc lock release antigravity <id>` (refused while agy runs or before the scope check) | none |
| 7 | Independent review: Claude + at most one specialist (§4); agy is not running | none |
| 8 | Corrections: new brief `<id>.r1` → steps 2–7. Small Claude fixes only with user approval under `zc lock acquire claude <id>.c1` + snapshot + scope check | per loop |
| 9 | Verification: build-verifier with the zc-safe-verify steps the task approved | none |
| 10 | Report evidence, open issues, approvals needed; update `docs/PROGRESS.md` under a short claude lock | claude → none |

**Stop conditions:** scope-check FAIL, protected-path change, agy timeout/crash, sign-in failure, a
usage limit at 96 % (§7), or a need for destructive actions, dependency/toolchain changes or weakened tests. Claude halts, leaves the
lock safe (`zc lock recover` writes an inspection report; it **never restores files**) and reports.

## 2. Writer lock
`~/ZincCast-Setup/state/WRITER` = `<owner> <task> <UTC> <pid@start|->`, owner ∈ `none | claude | antigravity`.
Changed only by `zc lock` (flock + atomic rename). Enforcement:
- **Claude**: the guard hook blocks Claude's Edit/Write in the repo unless owner is `claude`.
- **agy**: `zc agy-run` refuses unless owner is `antigravity <task>`, and bwrap makes everything outside the
  task scope read-only. A lock file alone cannot stop another process — the launcher + sandbox do.
- Stale: agy PID dead (start-time checked), or claude lock > 12 h → `zc lock recover`.

## 3. Antigravity constraints (technically enforced unless noted)
- File-editing tools only. Any non-allowlisted terminal command is auto-denied in headless mode and
  ends the run. Allowed read-only commands: `ls cat grep rg find head tail wc`.
- No git, adb, Gradle, Cargo, build scripts (masked or absent in the sandbox); no credentials, LAN,
  D-Bus services or host sockets; egress only to `oauth2.googleapis.com`, `daily-cloudcode-pa.googleapis.com`,
  `www.googleapis.com`.
- Writes only inside the task scope; protected paths read-only even inside scope.
- Not technically enforced (instruction + scope check + review): which in-scope files it edits and
  whether it follows the brief.

## 4. Review routing (one specialist per concern)
| Change touches | Reviewer |
|---|---|
| `android/**` UI, lifecycle, Media3, state | android-reviewer |
| Manifest, WebView, permissions, `net/`, `serve.rs`, `dlna/`, `cast/`, M3U, FFI surface, dependencies | security-reviewer |
| Both | security-reviewer first, android-reviewer for the remainder |
| Build/tests only | build-verifier |
| Docs only | main session |

## 5. Templates
**T1 — brief** (`tasks/<id>/brief.md`, also the agy prompt)
```text
ID | Goal (one sentence) | Allowed paths | Protected: AGENTS.md list + <extra>
Acceptance criteria | Evidence level required | Docs to read first (≤3) | Out of scope
Constraints for agy: file-editing tools only; no builds/tests/git; finish with the T2 report.
```
**T2 — agy report:** files changed (path: why) · assumptions · not done · risks · deviations (must be none)
**T3 — review:** scope check PASS/FAIL · findings `[sev] file:line – evidence – fix` · verified · not verified · recommendation
**T4 — verification:** command · exit · passed/failed/ignored · evidence level · date

## 6. User authorisation boundaries
Sign-in / OAuth / 2FA (user performs it; secrets never in chat) · keystore and signing decisions ·
sudo or package installs · external accounts, purchases, publishing · approval of each brief, each gate
and any file restore from a snapshot.

## 7. Usage-limit stop at 96 % (permanent owner rule, 2026-12-05; overrides implementation schedules)
Preserving project state matters more than fitting in one more task.

**Trigger.** Any tracked limit (5-hour session, weekly, or another account limit) reaches **96 % consumed**,
or will reach it before the current operation can safely finish. Count only genuine figures: a usage
warning or percentage that Claude Code shows in the session, or one the owner reports. Claude cannot open
the `/usage` panel or the status line itself, so it never invents or guesses a percentage and never scrapes
account data. With no figure available, any warning that the limit is near counts as the trigger.
**Pre-flight:** before each agy run, build, long test or specialist review, check the latest usage figure.
Do not start the operation if it, plus its scope check and lock release, could cross 96 %.

**Stop (in order).**
1. Start nothing new: no brief, agy run, specialist review, build, long test, install or costly verification.
2. Running agy task: **do not kill it.** `agy-run` terminates agy at its timeout, and a forced stop can cut
   off a file write. Let it end within its bounded `--timeout`, then run `zc scope-check <id>`. agy cannot be
   messaged during a run; it obeys the Antigravity line in AGENTS.md if its own quota runs low.
3. Claude's own work: let an atomic write or install in progress reach a safe state. Cancel long builds or
   tests only through their normal mechanism (the guarded wrapper's timeout/TaskStop, `gradlew --stop`).
   Never kill a process while it writes repository files.
4. No new writer: acquire no lock and launch nothing that writes to the repo.
5. Preserve everything as found: no revert, delete, discard, commit, push, binding regeneration,
   native-library restore or evidence removal; no reset, clean, stash, gc or rollback. Do not widen a task's
   scope to make the handoff easier. Never record an unfinished test as passed.

**Checkpoint** at `~/ZincCast-Setup/SESSION_HANDOFF_<YYYY-MM-DD>-USAGE-PAUSE.md`. If that file exists, add
`-2`, `-3` and so on; never overwrite. It contains no passwords, keys, OAuth tokens or keystore content.
- *Usage:* the limit type, the percentage and the reset time exactly as displayed, or "warning, no figure".
- *Project state:* roadmap phase, work package, batch and stage; completed, partial and remaining work;
  approved decisions; decisions awaiting the owner.
- *Repository integrity:* branch, HEAD, `git --no-optional-locks status` porcelain count, staged and
  unstaged summary, lock owner and task, snapshot path and its verification, relevant SHA-256 values,
  scope deviations or unexpected changes, interrupted operations.
- *Implementation:* files created, modified or deleted; what agy completed (T2); what Claude reviewed;
  open findings; corrections applied; paths to evidence and reports.
- *Verification:* last Rust and Android test results, lint and security-audit results, builds, incomplete
  tests and unresolved failures. Label each result host, emulator or physical device.
- *Continuation:* the exact first action, file paths, safe commands, operations not to repeat, approvals
  and restrictions in force, and the device or external authorisations still needed.

**Integrity before closing.** Confirm that every writer has stopped, including agy and background builds.
Confirm that HEAD is unchanged and no new staged files or commits exist. Take a fresh `zc snapshot <id>-pause`
where safe and run `zc scope-check` on the open task. Release the lock only when writers have stopped and
the state is verified. Otherwise keep it and record its owner, task and recovery path (`zc lock status`, then
`zc lock recover`, which writes an inspection report). Never edit or remove `state/WRITER` by hand.

**Close.** Confirm that the handoff exists and compute its `sha256sum`; the checksum goes in the report,
not the file. Re-check the repository and lock state, then give the owner a pause report: why execution
stopped, the limit and percentage observed, what was completed, what is incomplete, the handoff path and
checksum, the lock state, and the exact next action after the reset. **No further implementation in that
session.**

**Resume** (new session after the reset). Read the newest `*-USAGE-PAUSE.md`; it supersedes an older handoff
named in PROGRESS.md. Verify repository integrity and the lock, and reconcile the recorded state with the
actual repository. Resume at the first incomplete step. Repeat completed work or verification only for a
specific reason. Keep every recorded decision and approval, and do not ask the owner to repeat what the
handoff records.
