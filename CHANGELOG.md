# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).


## [2.8.0]

### Added

- A `requires` entry's `outputFile` names the file the require writes inside `outputDirectory`, so adding an endpoint no longer renames it ([sanmvn-1014](https://github.com/paxel/sanshain-maven-plugin/issues/37)).

### Changed

- Two `requires` entries that write the same file are refused when `sanshain.yaml` is read, naming both; before, the later one overwrote the earlier ([sanmvn-1014](https://github.com/paxel/sanshain-maven-plugin/issues/37)).

---

Historical changes have been moved to [OLDER_CHANGES.md](OLDER_CHANGES.md).
