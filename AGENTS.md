# Agent notes

## Getting changes into main

- Work on a branch and merge it into `main` through a pull request. Don't
  push to `main` directly.
- CI ([`.github/workflows/ci.yml`](.github/workflows/ci.yml)) checks every
  pull request and merges it automatically once it passes. To keep a pull
  request from merging, open it as a draft; marking it ready merges it when
  CI passes.
- `main` isn't protected: the repository is private, and GitHub's free plan
  doesn't protect branches of private repositories. Merging through pull
  requests is a convention that nothing enforces.
