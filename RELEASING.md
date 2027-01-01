# Releasing studio-dashboards

Versions follow [Semantic Versioning](https://semver.org): `MAJOR.MINOR.PATCH`, with an optional pre-release
suffix (`1.2.0-rc.1`).

- **MAJOR**: an incompatible change: a REST API, saved-file format or plugin setting that older content or clients can't use, or a newer minimum Pentaho Server
- **MINOR**: new, backwards-compatible functionality
- **PATCH**: backwards-compatible fixes only

## Where the version lives

`VERSION`, at the root, is the single source of truth. `main` always carries the **next** version as a
snapshot (`0.2.0-SNAPSHOT`); only a release commit, tagged `vX.Y.Z`, carries a plain version.
`scripts/version.sh` copies it into `backend/pom.xml` and `frontend/package.json` (and its lock file), and CI fails when they disagree:

```
scripts/version.sh                    # 0.2.0-SNAPSHOT
scripts/version.sh set 1.0.0-SNAPSHOT # e.g. after merging a breaking change: VERSION and the pom and package.json
scripts/version.sh check              # what CI runs
scripts/version.sh next minor         # 0.3.0-SNAPSHOT
```

## Builds

| Build | When | Result |
|---|---|---|
| Pull request | each push to a pull request | the build as a workflow artifact, kept 14 days |
| Snapshot | each push to `main` | the rolling **`snapshot`** pre-release: `studio-dashboards-X.Y.Z-SNAPSHOT.zip` and its `.sha256`, replaced on every push |
| Release | run by hand (below) | tag `vX.Y.Z` and a GitHub release with `studio-dashboards-X.Y.Z.zip`, its `.sha256` and generated notes |

Every build attaches a short `build-info.md`: the commit, the studio-common version bundled, and the Pentaho Server jars compiled against.

## Cutting a release

1. Merge what goes in, and make sure `main` is green.
2. **Actions › release › Run workflow** on `main`:
   - **version**: empty releases `VERSION` without `-SNAPSHOT`; or give one, such as `1.0.0` or `1.1.0-rc.1`
   - **next**: where `main` goes afterwards: `minor` (default), `patch` or `major`
   - **common_ref**: the studio-common tag or branch to build against (empty = its latest release)
3. The workflow builds and tests that exact version, then pushes `Release X.Y.Z` (tagged `vX.Y.Z`) and
   `Next development version` to `main` in one atomic push, and publishes the release. If `main` moved
   during the run, the push is refused and nothing is published: run it again.

A pre-release (`X.Y.Z-rc.N`) is published as a GitHub pre-release, and `main` stays on `X.Y.Z-SNAPSHOT`.
The bump commits are pushed with the workflow token, so they don't start a new snapshot build; the next push does.

## pentaho-studio-common

studio-dashboards bundles [pentaho-studio-common](https://github.com/rmansoor/pentaho-studio-common). Release
studio-common first: a release of studio-dashboards builds against studio-common's latest release (the `common_ref`
input picks another tag or branch), and records which one in the release notes. Pull requests and snapshots use
studio-common's branch of the same name, else `main`, as before.

The plugin folder carries `version.xml` (`<version branch="…" buildId="…">X.Y.Z</version>`), so an
installed studio-dashboards says which build it is.


## Version from the bump labels, dry run and approval (CWBA-1312)
Started without a version, the release workflow takes the last release tag and raises it by the highest `bump:*` label of the
pull requests merged since (`scripts/next-version.sh`; `bump:none` never produces a version; a merged PR without exactly one
bump label stops a real release). Run it with `dry-run` checked to see the version it would release: nothing is built,
committed, tagged or published, and the `release` environment is not used. A real run checks first that the GitHub
environment `release` exists and has a required reviewer (the owner creates it), builds, and then waits at the `publish` job
until the reviewer approves. Pass `version` to release a specific version.
