# Security

## Reporting a vulnerability

Report it privately on GitHub: **Security → Report a vulnerability** in this repository. Please do not open a public issue for it.

Only the latest release is supported; fixes ship as a new release.

## Threat model

The service is meant for a private network, next to the application that calls it. An instance renders reports from a mounted folder with the data of one database user and returns the documents to callers that hold the instance's credentials.

### Trusted

- **The operator**: whoever runs the host and the container, sets the environment (credentials, database URL, JasperReports properties) and controls the mounted folders.
- **Report authors.** A report is code. Its expressions run as Java or Groovy inside the service with the service's rights, and its queries run with the database user's rights. Whoever can write to the reports folder can run code in the service, as in JasperReports Server and Jaspersoft Studio. The protection is who may write there, not a sandbox.
- **Jars in `/fonts`**: they are on the classpath, so they are code too.
- **The database** and its administrators.

### In scope

Network callers, with or without credentials, who try to:

- get a report, or anything but `/health`, without valid credentials;
- read, name or load a file outside the reports folder through the URL or through parameter values;
- run code in the service, such as by pointing a report at a subreport of their own through a parameter value;
- make the service do more work than its limits allow (`JR_MAX_CONCURRENT_FILLS`, `JR_QUEUE_TIMEOUT_SECONDS`, the request read timeout), or stop it from answering others;
- learn internals from a response: stack traces, file paths, SQL, credentials or configuration.

Also in scope: an access log that records parameter values, and an accident in normal operation that weakens any of the above (a missing setting that leaves the service open, say).

### Out of scope

- A malicious or careless report, font or jar in the mounted folders, including a report that does something harmful with the parameter values it is given (see `$P!{}` below).
- An operator who changes the image, the environment, the mounted files or the host.
- Transport security. The service speaks plain HTTP and is meant for loopback or a private network; put a TLS proxy in front of it where the network is not trusted.
- Guessing the password. There is no rate limit; use a long random password.
- Load from a caller with valid credentials that stays within the limits, such as asking for large reports again and again.
- A vulnerability in the JasperReports Library that only a hostile report can reach. One that a request can reach is in scope.

### Accepted risks

- **One shared user and password per instance.** Anyone who has them can render every report of that instance with any parameter values. Callers that must not see each other's reports need separate instances.
- **`$P!{param}` in a report query** puts the value into the SQL text unchanged. A report that does this with a `String` parameter takes SQL from its callers. Parameters of other types are converted before they reach the report and cannot carry SQL. Review such reports, and prefer `$P{}`, which binds the value.
- **A report that opens a URL itself**, such as a subreport expression `new java.net.URL($P{param})`, goes around the lookup described below, so its callers choose the code it runs. Give a subreport expression the location as a `String`.
- **`/health` needs no credentials.** It shows the number of report units and of files that do not compile, never their names.
- **A 400 answer repeats the parameter value** that did not fit, to the caller who sent it, as `text/plain`.
- **Error details in the log are JasperReports' own.** When a fill fails, the log gets the library's exception, which can quote a value the report used, such as a resource location it built from a parameter. That is what the operator needs to find the cause, and the log is the operator's.

### What the service does about the in-scope threats

- Basic authentication on every report request; the credentials are compared as SHA-256 digests in constant time.
- A request path consists only of segments of letters, digits, `_` and `-`, so it cannot leave the reports folder. A resource location in a report, whatever a parameter puts into it, is a file below the reports folder, a classpath resource or an http(s) URL: never another file, a `file:` URL or a path relative to the working directory.
- A subreport or a data adapter is never fetched from an http(s) URL, because it is code: a compiled report runs its expressions, and loading it deserializes Java objects. What is fetched is plain data: images, style templates, resource bundles and data files.
- Error answers are short fixed texts; details go to the log. The access log has one line per request, refused ones included, with the path but no query string and no parameter values.
- A semaphore limits concurrent fills; a request that cannot get a slot within the queue timeout gets 503. The HTTP server drops a client that takes more than 30 seconds to send its request.
- The image runs as a non-root user and works with a read-only root file system and read-only mounts.
- Dependencies, base images and actions are pinned by version or digest and updated by Dependabot.
- Releases are signed with the repository's cosign key, and a host pulls only images that carry that signature ([deploy/README.md](deploy/README.md#signatures)). Only the repository owner can create a release tag, and the release is built only from a commit whose CI run on main passed.
