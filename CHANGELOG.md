# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).


## [2.7.0]

### Added
- The catalog push sends the build's Sanshain tag (`-Dsanshain.tag`, `SANSHAIN_TAG`): Sanshain Service 2.20.0 keeps the push in that sanshain-branch instead of the present day; an older service gets the push again without it, with a warning ([sanmvn-1012](https://github.com/paxel/sanshain-maven-plugin/issues/33)).
- A require that Sanshain Service answers with `X-Sanshain-Upgrade` logs the proposal under an alert cat; a strict build does not fail on it ([sanmvn-1013](https://github.com/paxel/sanshain-maven-plugin/issues/34)).
- `mvn sanshain:upgrade` moves the pinned versions in `sanshain.yaml` to the newest ones none of the required endpoints breaks in, and a deprecated endpoint to its named replacement; it keeps comments and formatting and commits nothing. Needs Sanshain Service 2.20.0 ([sanmvn-1013](https://github.com/paxel/sanshain-maven-plugin/issues/34)).

---

Historical changes have been moved to [OLDER_CHANGES.md](OLDER_CHANGES.md).
