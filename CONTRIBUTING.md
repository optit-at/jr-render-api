# Contributing

- Changes come in as pull requests against `main`. The checks `Validate` (build, tests, wrapper checksum, Markdown) and `Image` (image build and smoke test) have to pass, and Copilot reviews each pull request. Pull requests are squash-merged.
- Commit messages and pull request titles follow [Conventional Commits](https://www.conventionalcommits.org/): `feat: …`, `fix: …`, `docs: …`, `chore: …`, with a scope where it helps.
- Run `./gradlew build` before you push; for changes to the image or its runtime, also the smoke test (see [README.md](README.md#development)).
- Tests use synthetic reports only. Never add a customer's report, font, host name or credentials, not even in a test (see [AGENTS.md](AGENTS.md)).
- A release is a `v<major>.<minor>.<patch>` tag on main, pushed by the repository owner; the *Publish* workflow builds, signs and publishes it once CI has passed on that commit on main ([deploy/README.md](deploy/README.md#releases)).
- Dependabot keeps dependencies, base images and actions current. A minor or patch update from a trusted source merges itself after a day's quarantine; anything else waits for a person.
- Security problems are reported privately, as [SECURITY.md](SECURITY.md) describes.
