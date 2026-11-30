# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).


## [2.6.0]

### Added
- A provide sends the git branch it was built from (`-Dsanshain.branch`, `SANSHAIN_BRANCH`, else the CI runner or git) and the target branch of its pull or merge request ([sanmvn-1011](https://github.com/paxel/sanshain-maven-plugin/issues/30)).
- Every require sends the hash of the `requires` section, so Sanshain Service 2.18.0 numbers the Consumer's require-set versions ([sanmvn-1011](https://github.com/paxel/sanshain-maven-plugin/issues/30)).
- A service before 2.18.0 that refuses the branch or the hash gets the call again without it, with a warning ([sanmvn-1011](https://github.com/paxel/sanshain-maven-plugin/issues/30)).

### Internal
- jackson-databind and jackson-dataformat-yaml 2.22.4 → 2.23.0 ([sanmvn-1010](https://github.com/paxel/sanshain-maven-plugin/issues/28)).
- JUnit 5.14.4 → 5.14.5 (platform 1.14.5), Mockito 5.24.0 → 5.25.0, Error Prone 2.52.0 → 2.53.0 ([sanmvn-1010](https://github.com/paxel/sanshain-maven-plugin/issues/28)).
- Workflow actions: ossf/scorecard-action v2.5.0 → v2.6.0, github/codeql-action v4.39.3 → v4.39.5 ([sanmvn-1010](https://github.com/paxel/sanshain-maven-plugin/issues/28)).

---

Historical changes have been moved to [OLDER_CHANGES.md](OLDER_CHANGES.md).
