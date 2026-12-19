# Instructions for coding agents

## Scope

Work and review inside this repository only. Do not read files outside it: not the home directory, not other repositories, not tool or session folders. Everything a change or a review needs is here.

## Build and test

- Java 21. `./gradlew build` compiles with `-Xlint:all -Werror` and runs the tests.
- `docker build -f deploy/Containerfile -t jr-render-api:ci . && scripts/smoke-test.sh jr-render-api:ci` builds the image and runs it the way a host does.
- `npx --yes markdownlint-cli2@0.25.0` checks the Markdown.

CI runs all three on every pull request (jobs `Validate` and `Image`), and `Validate` also checks the quadlet in `deploy/systemd/` with Podman's generator. Releases and the host setup are in [deploy/README.md](deploy/README.md).

## Rules

- **No customer data.** No reports, report or folder names of a deployment, fonts that are not freely licensed, host names, IP addresses, ports, database names or credentials. Test fixtures are synthetic.
- **JasperReports stays on 6.x**, because 7.x reads a different jrxml format. OpenPDF stays on 1.x and Groovy on 4.x with it.
- **Callers switch from JasperReports Server by changing the base URL.** Keep the URL, the parameter handling (`userLocale`, `userTimezone`, repeated parameters for collections) and the `repo:` resolution compatible with the server.
- **Error messages go to the caller**: no paths, SQL or stack traces in them. **The access log carries no query string or parameter values.**
- **Reports read files below the reports folder only** (`UnitContext`, `UnitRepositoryService`); other locations go to the classpath or, as http(s) URLs, to the network.
- Few dependencies: the JDK's HTTP server and `java.util.logging`, no framework.
- The threat model is [SECURITY.md](SECURITY.md). Report authors, the operator and jars in `/fonts` are trusted; findings that start from them are out of scope, and its accepted risks are accepted.
