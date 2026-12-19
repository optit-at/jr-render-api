# jr-render-api

A small HTTP service that renders JasperReports® templates (`.jrxml`) to PDF and HTML.

It answers the report URL of the JasperReports Server REST API, `GET /jasperserver/rest_v2/reports/<folder>/<report>.<pdf|html>?<parameters>`, so an application that fetches its documents from a JasperReports Server only changes its base URL.

## Status

In development. Nothing in this repository is usable yet.

## Why

JasperReports Server Community Edition was discontinued on 2024-01-25; existing installations get no more fixes. Many of them use only a small part of the server: render a report with a few parameters over a JDBC connection and return the PDF. This service does that part with the JasperReports Library (LGPL-3.0), which is maintained.

## What it will do

- Render PDF and HTML at the JasperReports Server report URL, behind basic authentication.
- Read reports from a folder: jrxml, subreports, images and fonts as plain files, kept in git and deployed with rsync. `repo:` references resolve the way the server resolves them, so existing reports work unchanged.
- Compile every report at startup and again when a file changes, and render from memory.
- Run as one container per customer, each with its own reports, fonts and database credentials.

It does not replace the rest of the server: there is no repository UI, no users, no scheduler, no input controls and no dashboards. Reports are designed and previewed in Jaspersoft® Studio with a local data adapter.

## No customer data in this repository

The service is generic. Reports, fonts that are not freely licensed, report parameters, host names and connection details belong to each deployment and never to this repository. Tests use synthetic reports and an in-memory database.

## License

MIT, see [LICENSE](LICENSE). The container image ships the JasperReports Library and its other dependencies unmodified, as separate jar files under their own licenses.

JasperReports and Jaspersoft are trademarks of their owners. This project is not affiliated with them.
