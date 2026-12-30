<!-- Read CONTRIBUTING.md first. PRs with this template removed are closed.
     Title: type(area): what changed, e.g. "fix(player): keep the place when the network drops".
     Types: feat, fix, perf, docs, refactor, test, chore. -->

## What and why

<!-- The problem and what this does about it, in a few sentences. Link the issue: "Fixes #123". -->

## What changed

<!-- The changes, one bullet each, and the files worth a close look. -->

## Testing

<!-- Commands you ran and what you checked by hand, on which phone and Android version. Say what you didn't test. -->

## Measurements

<!-- Tables for performance or anything else you measured: before, after and how. Delete if there are none. -->

## Screenshots and videos

<!-- Required for any visual change: before and after, dark and light. A video for motion and gestures. -->

## Checklist

- [ ] This PR does one thing, and it's linked to an accepted issue (or is a small fix).
- [ ] Nothing here is on the never-list in `docs/SCOPE.md` (no downloads, no PO tokens or bot-check workarounds, no Google branding, no Premium features).
- [ ] It follows `docs/DESIGN.md`: 44dp touch targets, springs from `Motion.kt`, reduced motion respected, labels for TalkBack.
- [ ] `scripts/verify.sh` passes locally (guardrails, docs/baseline checks, offline tests, lint and debug APK).
- [ ] No cookies, tokens, signed URLs, recorded YouTube responses or personal data in code, tests or logs.
- [ ] New third-party code or dependencies are GPL-3.0-compatible and listed in `THIRD_PARTY.md`; copyright and attribution notices (`NOTICE`) are untouched.
- [ ] Anything new sent off the phone is described in `PRIVACY.md`.

## AI

<!-- Optional. If AI helped, name the model or models, e.g. Claude Fable 5.2. -->
