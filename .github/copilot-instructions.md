# Copilot instructions

[AGENTS.md](../AGENTS.md) has the build commands and the rules of this repository; [SECURITY.md](../SECURITY.md) has the threat model.

When you review a pull request:

- Measure security findings against SECURITY.md. Report authors, the operator and jars in `/fonts` are trusted: a finding that needs a hostile jrxml, font, jar, environment variable or host is out of scope. Do not raise its accepted risks again.
- The service answers JasperReports Server's report URL on purpose, so that callers only change their base URL. A finding that would change the URL, the parameter names or the `repo:` resolution has to keep that compatibility.
- OpenPDF stays on 1.x and Groovy on 4.x, which JasperReports 7 is built against; do not suggest upgrading them to a new major version.
