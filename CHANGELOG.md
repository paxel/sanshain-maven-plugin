# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).


## [2.9.0]

### Added

- A provide that Sanshain Service 2.22.0 refuses because it breaks without a new major, or changes a GA version, prints the compatibility report: what breaks, why, and for OpenAPI a proposal that keeps the old endpoint; the provide still fails ([sanmvn-1015](https://github.com/paxel/sanshain-maven-plugin/issues/40)).
- `mvn sanshain:compatibility` prints the compatibility report of every spec a provide would send, without providing, and fails the build when one would be refused, or warns under best effort; an older service gets a warning instead ([sanmvn-1015](https://github.com/paxel/sanshain-maven-plugin/issues/40)).

---

Historical changes have been moved to [OLDER_CHANGES.md](OLDER_CHANGES.md).
