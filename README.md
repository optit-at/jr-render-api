# jr-render-api

A small HTTP service that renders JasperReports® templates (`.jrxml`) to PDF and HTML.

It answers the report URL of the JasperReports Server REST API, `GET /jasperserver/rest_v2/reports/<folder>/<report>.<pdf|html>?<parameters>`, so an application that fetches its documents from a JasperReports Server only changes its base URL.

## Status

In development: it renders reports from a folder, locally and in CI, and is not in production anywhere yet. A release publishes a signed image that hosts pick up on their own; [deploy/README.md](deploy/README.md) describes the releases and the host setup.

## Why

JasperReports Server Community Edition was discontinued on 2024-01-25; existing installations get no more fixes. Many of them use only a small part of the server: render a report with a few parameters over a JDBC connection and return the PDF. This service does that part with the JasperReports Library (LGPL-3.0), which is maintained.

## What it does

- Renders PDF and HTML at the JasperReports Server report URL, behind basic authentication.
- Reads reports from a folder: jrxml, subreports and images as plain files, kept in git and deployed with rsync. `repo:` references resolve the way the server resolves them, so existing reports work unchanged.
- Compiles every report at startup and again when a file changes, and renders from memory.
- Runs as one container per customer, each with its own reports, fonts and database credentials.

It does not replace the rest of the server: there is no repository UI, no users, no scheduler, no input controls and no dashboards. Reports are designed and previewed in Jaspersoft® Studio with a local data adapter.

It uses JasperReports Library 6.21.5, the last release of the 6.x line, because it reads the same jrxml format as JasperReports Server 6 and 7. Version 7 of the library needs every report converted first.

## The reports folder

A report unit is a folder that holds `main.jrxml`. Its path below the reports folder is its name in the URL:

```text
/reports/
  Sales/
    invoice/
      main.jrxml          → GET /jasperserver/rest_v2/reports/Sales/invoice.pdf
      lines.jrxml         a subreport of the unit
      logo.png            an image of the unit
    shared/
      footer.jrxml        a subreport several units use
```

Folder and unit names consist of letters, digits, `_` and `-`. Files and folders whose names start with a dot are ignored, as compile sources and as resources (rsync writes into such temporary files, and a git checkout has `.git`).

Resource locations in a report resolve like this:

| Location in the jrxml | Resolves to |
| --- | --- |
| `"repo:lines.jrxml"` or `"lines.jrxml"` | a file in the folder of the unit being rendered, also when a shared subreport asks |
| `"repo:/Sales/shared/footer.jrxml"` | a path below the reports folder |
| `"repo:lines.jasper"` | `lines.jrxml` beside it, if there is one (a Jaspersoft Studio project references compiled files) |
| a name that is not a file of the unit | the classpath (the fonts of font extensions, for one) |
| `"http://…"`, `"https://…"` | fetched |

No other file is ever read: not by an absolute path, a `file:` URL or a path relative to the working directory, whatever a report puts into the location.

Every jrxml is compiled at startup. The folder is then polled: a changed file is compiled once it has stayed unchanged for one interval, so a file that is still being copied is never compiled half-written. A file that no longer compiles keeps serving its last good version, and the log says why. `.jasper` files are read as they are.

## Requests

`GET /jasperserver/rest_v2/reports/<unit>.pdf` or `.html`, with basic authentication. Query parameters become report parameters of the same name, converted to the parameter's declared type:

| Type | Accepted values |
| --- | --- |
| `String`, `Object` | as sent |
| `Integer`, `Long`, `Short`, `Byte`, `BigDecimal`, `BigInteger`, `Double`, `Float`, `Number` | decimal numbers, `.` as decimal separator |
| `Boolean` | `true`, `false` |
| `java.util.Date`, `java.sql.Timestamp`, `LocalDateTime` | `2026-12-19` or `2026-12-19T14:30[:00]`, in the service's time zone |
| `java.sql.Date`, `LocalDate` | `2026-12-19` |
| `java.sql.Time` | `14:30[:00]` |
| `Locale` | `de`, `de_AT` or `de-AT` |
| `Collection`, `List`, `Set` | the parameter repeated (`?id=1&id=2`), each value converted to the nested type |

`userLocale` (`de_AT`) and `userTimezone` (`Europe/Vienna`) set the report's locale and time zone, as on the server. A parameter that is not sent gets the report's default value. A number default of another class than the declared one is converted to it, as the server converts it: in Groovy, the default `0` of a `BigDecimal` parameter is an `Integer`, which the report's query would fail on. Parameters the report does not declare are ignored.

| Status | When |
| --- | --- |
| 200 | the document, with `Content-Length` and `Content-Disposition: attachment; filename="<unit>.<pdf\|html>"` |
| 400 | a parameter value does not fit its type, or the query string is malformed |
| 401 | missing or wrong credentials |
| 404 | no such unit, or not a valid report path |
| 405 | not a GET |
| 500 | the report does not compile, or filling or exporting failed (details in the log) |
| 503 | starting up, every fill slot is still busy after the queue timeout, or the database is unavailable; worth a retry |

HTML embeds its images as data URIs. Every response carries an `X-Request-Id` (the caller's, if it sends a plain one). The access log has one line per request with that id, refused requests included; `/health` is not logged.

`GET /health` needs no credentials. It answers `503 {"status":"starting"}` until every report is compiled and warmed up, then `200 {"status":"ok","reports":<units>,"failed":<files that do not compile>}`.

## Configuration

Environment variables:

| Variable | Default | Meaning |
| --- | --- | --- |
| `JR_AUTH_USER`, `JR_AUTH_PASSWORD` | required | the one user callers authenticate as |
| `JR_REPORTS_DIR` | `/reports` | the reports folder |
| `JR_BIND_ADDRESS`, `JR_PORT` | `0.0.0.0`, `8080` | where to listen |
| `JR_DB_URL` | none | JDBC URL; without it reports render with no data. Oracle (`jdbc:oracle:thin:…`) is built in |
| `JR_DB_USER`, `JR_DB_PASSWORD` | required with `JR_DB_URL` | database credentials |
| `JR_DB_FETCH_SIZE` | `200` | rows per round trip |
| `JR_DB_STATEMENT_CACHE_SIZE` | `50` | Oracle statement cache per connection |
| `JR_MAX_CONCURRENT_FILLS` | `4` | reports filled at once; also the size of the connection pool |
| `JR_QUEUE_TIMEOUT_SECONDS` | `60` | how long a request waits for a fill slot before it gets 503 |
| `JR_PDF_COMPRESSED` | `true` | compress PDFs |
| `JR_RELOAD_INTERVAL_SECONDS` | `5` | how often the reports folder is polled; `0` turns reloading off |
| `JR_WARMUP` | `true` | render every report once, without data, before reporting healthy |
| `JR_WARMUP_BUDGET_SECONDS` | `120` | the service turns healthy after this long at the latest; a report still warming up finishes in the background |
| `JR_JASPER_PROPERTIES` | none | a properties file of JasperReports settings for this instance |
| `TZ`, `JAVA_TOOL_OPTIONS` | UTC, none | the JVM's time zone and options, for example `-Duser.language=de -Duser.country=AT` for the default locale |

The JasperReports settings are the library's own, with one exception that matches JasperReports Server: a font a report names but the service does not have falls back to the JVM's default font (`net.sf.jasperreports.awt.ignore.missing.font=true`). `JR_JASPER_PROPERTIES` sets others and can override that one.

### Coming from JasperReports Server

Reports laid out on a JasperReports Server with a library older than 6.20.5 (server 7.8 has 6.14) come out the same with these two lines in the `JR_JASPER_PROPERTIES` file:

```properties
# Keep the line breaks the fill measured; the HTML export writes them out, so the
# browser breaks text where the engine did, as on the server.
net.sf.jasperreports.text.save.line.breaks=true
# Measure text as libraries before 6.20.5 did, truncating its height. Without it a
# stretching text can be up to a point taller, and everything below it moves.
net.sf.jasperreports.legacy.text.measuring=true
```

They describe how the reports were laid out, not the service, so the file belongs with the reports: in the reports folder, say, as `JR_JASPER_PROPERTIES=/reports/jasperreports.properties`. It is read at startup. The second line is a bridge: once the reports are adjusted to the current text measuring, for example when they are converted to library 7, it goes. `text.save.line.breaks` can also be set per report or per text field.

### Fonts

The image has DejaVu (JasperReports' default font families) and fontconfig. Put JasperReports font extension jars, the ones Jaspersoft Studio exports, into the folder mounted at `/fonts`: every jar there is on the classpath. A font with `pdfEmbedded` set ends up in the PDF.

## Run it locally

With Docker or Podman, from a checkout:

```sh
cp .env.example .env                  # set the password, and the database if there is one
mkdir -p local/reports local/fonts    # reports and font extension jars go here
docker compose up --build
curl -u reports:change-me -o out.pdf 'http://127.0.0.1:8080/jasperserver/rest_v2/reports/<folder>/<unit>.pdf?<parameters>'
```

The container runs as a non-root user with a read-only root file system, as on a host. It uses host networking, so a database tunnel on this machine is reachable.

## Deploy it

One container per customer on a Podman host, as a systemd service that follows the release line `v0` and accepts only images signed by this repository. [deploy/README.md](deploy/README.md) has the releases, the host setup and the per-customer instances.

## Development

Java 21 and nothing else; the Gradle wrapper fetches Gradle.

```sh
./gradlew build                                         # compile (warnings are errors) and test
docker build -f deploy/Containerfile -t jr-render-api:ci .
scripts/smoke-test.sh jr-render-api:ci                  # run the image the way a host does
```

The tests run synthetic reports against an in-memory H2 database: Groovy and Java expressions, local and shared subreports, images, barcodes, typed parameters, and the HTTP answers. See [CONTRIBUTING.md](CONTRIBUTING.md) for how changes get in, and [SECURITY.md](SECURITY.md) for the threat model and how to report a vulnerability.

### How it stays fast

- Every report is compiled at startup and kept in memory; a request only fills and exports.
- A fixed pool of database connections stays open, one per fill slot, so no request waits for a logon. Oracle connections fetch `JR_DB_FETCH_SIZE` rows per round trip instead of 10 and cache their statements, which matters most for subreports that run their query once per row of their master. Their session shows `jr-render-api` as program and module and the unit as action.
- At most `JR_MAX_CONCURRENT_FILLS` reports fill at once; the others wait in arrival order. Requests run on virtual threads, so waiting costs nothing.
- The document is built in memory and sent with its length: a failure is an error status, never a truncated file.
- The warm-up loads fonts, the PDF library and the expression runtimes before the first real request.
- The log has one line per request with the time spent waiting, filling and exporting, the page count and the size.

## No customer data in this repository

The service is generic. Reports, fonts that are not freely licensed, report parameters, host names and connection details belong to each deployment and never to this repository. Tests use synthetic reports and an in-memory database.

## License

MIT, see [LICENSE](LICENSE). The container image ships the JasperReports Library and its other dependencies unmodified, as separate jar files under their own licenses.

JasperReports and Jaspersoft are trademarks of their owners. This project is not affiliated with them.
