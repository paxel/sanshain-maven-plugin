# Configuration Reference

The Sanshain Maven Plugin is designed to be flexible, allowing configuration via `sanshain.yaml`, Maven properties, environment variables, or Maven `settings.xml`.

## `sanshain.yaml`

The plugin automatically looks for a `sanshain.yaml` file in your project's root directory. This keeps your `pom.xml` clean.

```yaml
sanshainUrl: https://sanshain.example.com
serviceName: order-service
compression: true
bestEffort: true
catalogInfo: catalog-info.yaml   # optional, pushed by sanshain:catalog (Sanshain Service 2.4.0+)

provides:
  - file: src/main/resources/openapi.yaml   # version read from info.version
  - file: src/main/resources/order.proto    # version read from // sanshain-version:
    apiType: proto

requires:
  - serviceName: user-service
    version: 2.3.0
    outputDirectory: target/generated-sources/sanshain/user-service
    endpoints:
      - method: GET
        path: /api/v1/users
      - method: GET
        path: /api/v1/users/{id}
```

You can override the configuration file location using the `configFile` property in your `pom.xml`:

```xml
<configuration>
    <configFile>${project.basedir}/my-sanshain-config.yaml</configFile>
</configuration>
```

Every relative path in `sanshain.yaml` (`file`, `openApiFile`, `asyncApiFile`, `protoFile`,
`outputDirectory`, `catalogInfo`) resolves against the directory that contains `sanshain.yaml`, never the working
directory. With the default location that is the project base directory, so nothing changes; a
`configFile` in another folder finds its spec files and output directories next to itself. Absolute
paths stay absolute. The default output directory (`target/generated-sources/sanshain`) stays under
the project's base directory.

## Unknown fields

A field in `sanshain.yaml` that no Sanshain client knows (a typo such as `catalogInf` or
`requires[0].outputDirectroy`) does not fail the build. The plugin names it once per goal and
carries on:

```
   /\_/\  ?
  ( O_o )   sanshain.yaml: unknown field 'catalogInf' - ignored
 ---U-U---
```

In strict mode (`-Dsanshain.strict=true` or `strict: true` in `sanshain.yaml`) the same cat says `rejected (strict)` and the goal fails. Best-effort
does not soften this, because it is a configuration error, not a failed call. Fields other Sanshain
clients know but this plugin does not use (for example `force`) are accepted silently. The removed
1.x fields still fail by name first.

## Annotations

Annotations are entries the project declares and the build fills in: a link to the requirements of
this release, the job that builds the system. Sanshain shows them; it never invents or interprets
them. They need Sanshain Service 2.13.0 or later.

```yaml
annotations:
  - scope: version
    name: requirements
    value: "http://solar.system/id-{{AREA}}/requirements/{{ID}}"
  - scope: system
    name: jenkins
    value: "https://jenkins.corp/job/payments"
```

- Every entry has exactly `scope` (`version` or `system`), `name` and `value`, all strings; anything
  else fails the goal with an error naming the entry, before any request. The service checks the
  limits (at most 20 per scope, a name of at most 40 letters, digits, `-` and `_`, a value of at most
  2048 characters) and answers `400` naming the entry.
- A placeholder `{{NAME}}` (letters, digits and `_` only, no spaces inside the braces) takes its value
  from the Maven property `-DNAME=value`, else the environment variable `SANSHAIN_SET_NAME`; the
  property wins and an empty value does not count. Anything else between double braces stays as
  written. `mvn verify -DAREA=payments -DID=4711` fills the example above.
- An entry with a placeholder nobody filled is left out with a warning, for example
  `annotation 'requirements' left out: {{ID}} is not set (-DID=… or SANSHAIN_SET_ID)`; the other
  entries are still sent. In strict mode the warning fails the goal before any request.
- `scope: version` entries travel on every provide and are stored with that version. `scope: system`
  entries travel on every call naming the system (provide, require, require bundle, catalog push) and
  are stored once per system, the latest call winning per name. A retire sends none; a dry run sends
  them as a real call would (the service stores nothing).
- A Sanshain Service before 2.13.0 refuses them; the plugin then repeats the call without them and
  warns once: `Sanshain Service before 2.13.0 does not take annotations; sending without them`.

## Versions and stability

- The **version** of a provide is never configured — it lives in the spec file itself (`info.version` for OpenAPI/AsyncAPI, a mandatory `// sanshain-version:` comment for proto). Accepted spellings are `MAJOR[.MINOR[.PATCH]]` with an optional leading `v`; omitted parts are zero (`v2` becomes `2.0.0`) and the stored version is always the full three-part form. The same applies to a `version` pin in `requires`.
- Every `requires` entry pins an **exact version** (`version: MAJOR.MINOR.PATCH`). No ranges, no `latest`. A pin that does not exist on the server fails the require immediately (`404`).
- **Stability** is declared per build: the default is `snapshot`; `-Dsanshain.ga=true` or `SANSHAIN_GA=true` provides as `ga`. There is no stability field in `sanshain.yaml`.
- **`autoGa: true`** in `sanshain.yaml` provides as `ga` whenever the build declares a stream: trunk (`-Dsanshain.trunk` / `SANSHAIN_TRUNK`) or a tag (`-Dsanshain.tag` / `SANSHAIN_TAG`), or both. Without a stream it stays `snapshot`. The first that is set decides: `-Dsanshain.ga` (true or false), then `SANSHAIN_GA` (an explicit `false` counts), then `autoGa` with a stream, then `snapshot`. There is no branch detection: CI declares trunk and tag on its protected pipelines only. The CI token's user needs the `releaser` role, and a trunk build that changes the spec without a version bump fails with `409 immutable_ga` and the proposed version. A retire never carries a stability.

## Streams: trunk and release branches

Alongside stability, a pipeline declares which **graph** its calls belong to. Like stability, this is
a property of the invocation and never appears in `sanshain.yaml` — the same checkout is built by
trunk CI and by a developer's laptop, and the trunk pin store is last-writer-wins, so a guess would
let a local build overwrite CI. Nothing is inferred from the git branch.

- **Trunk CI** — the build of your default branch — sets `-Dsanshain.trunk=true` or
  `SANSHAIN_TRUNK=true`. Its provides mark trunk's current version and its requires become the main
  graph's pins. Nightly re-runs of an unchanged build are wanted: they keep trunk data fresh instead
  of ageing out.
- **Release and hotfix pipelines** set `-Dsanshain.tag=<branch>` or `SANSHAIN_TAG=<branch>`. The
  calls update that release's graph instead of trunk. The branch must already exist — a releaser
  creates it at cut time. For an unknown one Sanshain still serves the call, records the build in no
  release graph and sends a warning, which the goal prints (strict mode fails on it).

Declaring both records the build in neither graph: the goal warns
`trunk and tag are mutually exclusive - this build is recorded in neither` and sends neither; under
strict mode it fails before any request is made. Streams never change what is served or
any version rule; they only decide which graph records the call.

## Retiring a protocol

Deleting a `provides` entry says nothing: Sanshain cannot tell a dropped protocol from a pipeline
that merely stopped running, so the capability tag, graph edges and channel contracts would linger.
Keep the entry and mark it retired:

```yaml
provides:
  - file: src/main/resources/asyncapi.yaml
    apiType: asyncapi
    retired: true
```

The plugin sends that family's provide call with `retired: true` and no document. Version history and
existing Consumer pins are untouched — only the capability is withdrawn.

Retiring is a role, like releasing: the build's token needs `releaser` (which it already holds if it
publishes GA) or a maintainer grant on this Producer, or the server answers `403`. Under
`-Dsanshain.dry.run=true` the call checks permission and retires nothing.

The configuration is validated at parse time, before any network call. Leftover 1.x fields (`branch`, `timeout`, `baseVersion`, `releaseBranches`, `stability` in the YAML) and `requires` entries without a `version` pin are rejected by name with a migration hint.

## Global Settings

The following settings can be specified in `sanshain.yaml`, overridden via Maven properties, or set as environment variables.

| Setting                     | `sanshain.yaml` | Maven Property           | Env Variable            | Default                                            |
|-----------------------------|-----------------|--------------------------|-------------------------|----------------------------------------------------|
| Sanshain URL                | `sanshainUrl`   | `-Dsanshain.url`         | `$SANSHAIN_URL`         | `http://localhost:3000`                            |
| Sanshain URL (settings.xml) | —               | —                        | —                       | via `<configuration><sanshainUrl>` in server entry |
| Token                       | —               | `-Dsanshain.token`       | `$SANSHAIN_TOKEN`       | — (optional)                                       |
| GA switch (provide only)    | —               | `-Dsanshain.ga`          | `$SANSHAIN_GA`          | unset (provide as `snapshot`)                      |
| Auto GA (provide only)      | `autoGa`        | —                        | —                       | `false` (GA on every trunk or tag build)           |
| Trunk stream                | —               | `-Dsanshain.trunk`       | `$SANSHAIN_TRUNK`       | `false`                                            |
| Branch stream               | —               | `-Dsanshain.tag`         | `$SANSHAIN_TAG`         | — (no branch)                                      |
| Compression                 | `compression`   | `-Dsanshain.compression` | `$SANSHAIN_COMPRESSION` | `true`                                             |
| Insecure                    | `insecure`      | `-Dsanshain.insecure`    | `$SANSHAIN_INSECURE`    | `false`                                            |
| Best Effort                 | `bestEffort`    | `-Dsanshain.bestEffort`  | `$SANSHAIN_BEST_EFFORT` | `false`                                            |
| Strict                      | `strict`        | `-Dsanshain.strict`      | —                       | `false`                                            |
| Service name                | `serviceName`   | `-Dsanshain.service.name`| `$SANSHAIN_SERVICE_NAME`| — (required)                                       |
| Dry-run                     | —               | `-Dsanshain.dry.run`     | —                       | `false`                                            |
| Combine                     | `combine`       | `-Dsanshain.combine`     | `$SANSHAIN_COMBINE`     | `true`                                             |
| Build URL (provide only)    | —               | `-Dsanshain.buildUrl`    | `$SANSHAIN_BUILD_URL`   | the runner's variable (GitHub, GitLab, Jenkins)    |
| Change URL (provide only)   | —               | `-Dsanshain.changeUrl`   | `$SANSHAIN_CHANGE_URL`  | the runner's variable (GitHub, GitLab, Jenkins)    |
| Tickets (provide only)      | —               | `-Dsanshain.tickets`     | `$SANSHAIN_TICKETS`     | — (comma-separated ids)                            |
| Note (provide only)         | —               | `-Dsanshain.note`        | `$SANSHAIN_NOTE`        | — (one line, at most 200 characters)               |
| Git branch (provide only)   | —               | `-Dsanshain.branch`      | `$SANSHAIN_BRANCH`      | the runner's variable, then the git `HEAD`         |
| Annotation placeholder      | `annotations`   | `-DNAME`                 | `$SANSHAIN_SET_NAME`    | — (entry left out with a warning)                  |

Boolean environment switches (`$SANSHAIN_GA`, `$SANSHAIN_TRUNK`, `$SANSHAIN_BEST_EFFORT`,
`$SANSHAIN_COMPRESSION`, `$SANSHAIN_INSECURE`, `$SANSHAIN_COMBINE`) are on when the value, trimmed and
in any case, is `true` or `1`; anything else is off. An explicit Maven property still overrides the
environment.

## Goal: `provide` Parameters

| Parameter     | Property                | Default                                   | Description                                                                        |
|---------------|-------------------------|-------------------------------------------|------------------------------------------------------------------------------------|
| `serviceName` | `sanshain.service.name` | —                                         | **Required.** The name of the service providing the API.                           |
| `openApiFile` | `sanshain.openapi.file` | `${project.build.directory}/openapi.yaml` | Path to the default OpenAPI YAML file.                                             |
| `sanshainUrl` | `sanshain.url`          | `http://localhost:3000`                   | URL of the Sanshain service.                                                       |
| `token`       | `sanshain.token`        | —                                         | Authentication token (prefer `settings.xml` or env variable).                      |
| `ga`          | `sanshain.ga`           | unset                                     | `true`: `ga`, `false`: `snapshot`, over `$SANSHAIN_GA` and `autoGa`.               |
| `trunk`       | `sanshain.trunk`        | `false`                                   | This build is trunk's. Also settable via `$SANSHAIN_TRUNK`.                        |
| `tag`         | `sanshain.tag`          | —                                         | This build is a sanshain-branch's. Also settable via `$SANSHAIN_TAG`.              |
| `compression` | `sanshain.compression`  | `true`                                    | Enable gzip compression for the upload.                                            |
| `insecure`    | `sanshain.insecure`     | `false`                                   | Ignore SSL certificate errors.                                                     |
| `bestEffort`  | `sanshain.bestEffort`   | `false`                                   | Don't fail the build on server errors.                                             |
| `serverId`    | `sanshain.serverId`     | `sanshain`                                | Server ID for `settings.xml` token lookup.                                         |
| `skip`        | `sanshain.skip`         | `false`                                   | Skip execution of all sanshain goals.                                              |
| `skipProvide` | `sanshain.provide.skip` | `false`                                   | Skip execution of the provide goal only.                                           |
| `dryRun`      | `sanshain.dry.run`      | `false`                                   | Validate without storing.                                                          |
| `combine`     | `sanshain.combine`      | `true`                                    | Enable recursive local combining/bundling of multi-file specifications.            |
| `strict`      | `sanshain.strict`       | `false`                                   | Fail on missing config or on a Sanshain warning, instead of warning.               |

## Goal: `catalog`

`sanshain:catalog` pushes the Backstage `catalog-info.yaml` named by `catalogInfo` (relative to
`sanshain.yaml`) to `PUT /catalog/<serviceName>`. It needs Sanshain Service 2.4.0 or later; all other
goals work with any 2.x service. Without `catalogInfo` it warns and skips (fails under strict); without
`sanshain.yaml` it fails (best effort skips it). It
takes `serviceName`, `sanshainUrl`, `token`, `serverId`, `compression`, `insecure`, `bestEffort`,
`trunk`, `skip`, `dryRun` and `strict` like the other goals (under `-Dsanshain.dry.run=true` it reads
and checks the file locally and pushes nothing); see the
[Maven client page](https://paxel.github.io/sanshain-service/developer/clients/maven.html#failure-modes) for output and failure modes.

## `requires`: `format: openapi`

A `requires` entry with `apiType: asyncapi` may set `format: openapi` to receive its endpoints as an
OpenAPI document instead of AsyncAPI (needs Sanshain Service 2.4.0 or later). It is the only allowed
combination; any other `apiType` or value fails before any call. The output file name is unchanged, so
to get both formats list the entry twice with different `outputDirectory`s. See the
[Maven client page](https://paxel.github.io/sanshain-service/developer/clients/maven.html#openapi-generator) for the consumer pom example.

## `requires`: `outputFile`

A `requires` entry may set `outputFile` to name the file the require writes inside `outputDirectory`,
for one endpoint and for a bundle alike, so adding an endpoint no longer renames it. The value is the
complete file name with its extension, used as written; a value with `/` or `\`, `.`, `..` or an
empty one fails before any call, and so do two entries that would write the same file. Without it the
names stay `<serviceName>_<path>_<METHOD>.yaml` and `<serviceName>_bundle.yaml` (`.proto` for proto).
A file under an earlier name is left alone.

## `requires`: the require-set hash

Every require and require bundle sends `requires_hash`, a SHA-256 over the `requires` section
(Sanshain Service 2.18.0): one line per endpoint of `serviceName`, `apiType` (lower case, `grpc` as
`proto`, `openapi` when not set), `version`, `method` (upper case for openapi) and `path`, sorted,
a repeated line once. `outputDirectory`, `outputFile` and `format` do not count. Sanshain numbers each new hash
of the Consumer, so the number changes exactly when a pin or an endpoint changes. A service before
2.18.0 refuses it; the plugin then repeats the call without it and warns once:
`Sanshain Service before 2.18.0 does not take the require-set hash; requiring without it`.

## Goal: `require` Parameters

| Parameter     | Property                | Default                 | Description                                                                  |
|---------------|-------------------------|-------------------------|------------------------------------------------------------------------------|
| `serviceName` | `sanshain.service.name` | —                       | **Required.** The name of the client service requesting the endpoints.       |
| `sanshainUrl` | `sanshain.url`          | `http://localhost:3000` | URL of the Sanshain service.                                                 |
| `token`       | `sanshain.token`        | —                       | Authentication token (prefer `settings.xml` or env variable).                |
| `compression` | `sanshain.compression`  | `true`                  | Enable gzip compression for downloads.                                       |
| `insecure`    | `sanshain.insecure`     | `false`                 | Ignore SSL certificate errors.                                               |
| `bestEffort`  | `sanshain.bestEffort`   | `false`                 | Don't fail the build on server errors.                                       |
| `serverId`    | `sanshain.serverId`     | `sanshain`              | Server ID for `settings.xml` token lookup.                                   |
| `skip`        | `sanshain.skip`         | `false`                 | Skip execution of all sanshain goals.                                        |
| `skipRequire` | `sanshain.require.skip` | `false`                 | Skip execution of the require goal only.                                     |
| `dryRun`      | `sanshain.dry.run`      | `false`                 | Validate without recording dependencies.                                     |
| `strict`      | `sanshain.strict`       | `false`                 | Fail on missing config or on a Sanshain warning, instead of warning.         |

## Advanced Modes

### Strict Mode
By default, the plugin warns and skips when an existing `sanshain.yaml` leaves configuration out.
Enable strict mode to fail the build instead:
```bash
mvn verify -Dsanshain.strict=true
```
or set `strict: true` in `sanshain.yaml`. An explicitly set `sanshain.strict` property (`true` or
`false`) wins over the yaml value. Strict mode also fails the build on unknown `sanshain.yaml` fields, on any warning Sanshain sends
(`strict: Sanshain warned: <text>`, after the call) and on a build declaring both trunk and a tag;
best-effort does not soften these.

### Best-Effort Mode
Designed for non-critical builds or parent POMs. When enabled, a failed call (server error, refusal,
timeout, network error) is logged as a warning and the goal goes on with the next `provides` or
`requires` entry. Missing configuration warns `Sanshain goal skipped (best effort): <message>`.

A broken `sanshain.yaml` (unreadable, invalid, removed 1.x fields, an unsupported `apiType`) fails
the build before any call. Best effort from `-Dsanshain.bestEffort` or `SANSHAIN_BEST_EFFORT` skips
the goal instead, with `Sanshain goal skipped (best effort): <message>`; `bestEffort: true` in the
broken file itself does not count.

Without `sanshain.yaml` the POM alone may configure a goal (`sanshain.service.name`, `sanshain.url`,
the default `target/openapi.yaml`). A goal that then lacks something it needs (a service name, a
spec file, `requires`, `catalogInfo`) fails with `Configuration file <path> not found: <message>`;
best effort skips it with a warning.

Strict mode wins over best effort: missing configuration, a broken file and a missing one a goal needs (strict
from `-Dsanshain.strict`), unknown fields, warnings, trunk and tag, and annotations still fail.
```bash
mvn verify -Dsanshain.bestEffort=true
```

### Dry-Run Mode
Validates requests against the service without persisting data or recording dependencies.
```bash
mvn verify -Dsanshain.dry.run=true
```

## Local Caching

The plugin uses a local cache at `target/.sanshain-cache.json` for:
- **ETag Caching**: Avoiding file rewrites if the downloaded snippet is unchanged (`304 Not Modified`). A dry run writes no ETag.
  The ETag is kept per output directory, so the same endpoint required into two directories is
  written to both, and a deleted output file is fetched again without `If-None-Match`.

Provides are never cached: every `provide` uploads, and the server treats a byte-identical
re-provide as a no-op.

The cache is deleted by `mvn clean`, which forces a full re-synchronization with the server.
