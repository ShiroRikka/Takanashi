# AGENTS.md

Instructions for AI coding agents working in this repository.

## What this repo is

Takanashi is an Android video aggregation player (Kotlin, Jetpack Compose, single `:app` module,
`com.github.shirorikka.takanashi`). It already ships rule-driven video search, detail, playback,
casting, favorites and playback records. Rule content comes from the independent rule repository
`ShiroRikka/TakanashiRules`; the app never bundles rule content.

## Agent skills

### Issue tracker

GitHub Issues in [`ShiroRikka/Takanashi`](https://github.com/ShiroRikka/Takanashi) (public), via the `gh` CLI. See `docs/agents/issue-tracker.md`.

### Triage labels

The five canonical triage roles, each label string equal to its name: `needs-triage`, `needs-info`, `ready-for-agent`, `ready-for-human`, `wontfix`. See `docs/agents/triage-labels.md`.

### Domain docs

Single-context: one `GLOSSARY.md` at the repo root plus `docs/adr/`. See `docs/agents/domain.md`.

## Conventions

- Build with `./gradlew`. Run unit tests with `./gradlew test`.
- New worktrees need gitignored `local.properties`: run `scripts/setup-worktree.sh <worktree-path>`.
- Keep `local.properties` and any credentials out of source control; they are already gitignored.
- Prefer the package/module layout already in place rather than introducing new top-level modules.
- Navigation: `docs/agents/codebase-map.md` (pure logic vs controllers, test fakes, resources); research notes in `docs/research/`.
- Review standards: `CODING_STANDARDS.md`; quick mechanical style check: `bash scripts/ci/check-style.sh`.
- Commit guard: `scripts/git-hooks/pre-commit` runs the style check and unit tests; enable per clone/worktree with `git config core.hooksPath scripts/git-hooks` (`scripts/setup-worktree.sh` does it for new worktrees; `SKIP_PRECOMMIT=1` skips).
