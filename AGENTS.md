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

## Keeping the report up to date

Our report, in
[VAMR-Team/slam_smartphone_report](https://github.com/VAMR-Team/slam_smartphone_report),
describes this repository: its architecture, components and results. When a
change here makes something the report says or shows outdated, such as a
component's name, the flow of data, the dataset format, the backend interface
or a number we report, update the report as well. If you can't, say in the
pull request's description what in the report is now outdated.
