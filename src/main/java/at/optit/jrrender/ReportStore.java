package at.optit.jrrender;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import net.sf.jasperreports.engine.JRException;
import net.sf.jasperreports.engine.JRRuntimeException;
import net.sf.jasperreports.engine.JasperCompileManager;
import net.sf.jasperreports.engine.JasperReport;
import net.sf.jasperreports.engine.JasperReportsContext;
import net.sf.jasperreports.engine.design.JasperDesign;
import net.sf.jasperreports.engine.util.JRLoader;
import net.sf.jasperreports.engine.xml.JRXmlLoader;

/**
 * The reports folder, compiled and kept in memory.
 *
 * <p>Layout: a report unit is a folder holding {@code main.jrxml}; its path below the
 * root is the unit's name in the URL ({@code Sales/invoice/main.jrxml} is
 * {@code Sales/invoice}). Every other file in the unit folder is a resource of that
 * unit. Files elsewhere (shared subreports, images) are reachable by absolute
 * repository path, {@code repo:/Sales/shared/footer.jrxml}.
 *
 * <p>Every jrxml is compiled at startup. A poll then recompiles a file once it has
 * stayed unchanged for one interval, so a file still being written is never
 * compiled. A file that no longer compiles keeps serving its last good version.
 */
final class ReportStore implements AutoCloseable {

    static final String MAIN = "main.jrxml";
    private static final String REPO_PREFIX = "repo:";
    private static final String OLD_NAMESPACE = "http://jasperreports.sourceforge.net/jasperreports";
    private static final Logger LOG = Logger.getLogger(ReportStore.class.getName());

    record Unit(String path, Path dir, Path main) {
    }

    private record Stamp(FileTime modified, long size) {
    }

    /** The last good report of a file, and whether the file as it is now compiled. */
    private record Entry(JasperReport report, Stamp stamp, String error) {
    }

    private final Path root;
    private final JasperReportsContext context;
    private final ConcurrentHashMap<Path, Entry> entries = new ConcurrentHashMap<>();
    private final Map<Path, Stamp> pending = new HashMap<>();
    private volatile Map<String, Unit> units = Map.of();
    private ScheduledExecutorService reloader;

    ReportStore(Path root, JasperReportsContext context) {
        this.root = root.toAbsolutePath().normalize();
        this.context = context;
    }

    Path root() {
        return root;
    }

    /** Compiles everything below the root; returns once all files are done. */
    void loadAll() {
        long start = System.nanoTime();
        Map<Path, Stamp> files = scanSources();
        int threads = Math.max(1, Math.min(files.size(), Runtime.getRuntime().availableProcessors()));
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> jobs = new ArrayList<>();
            files.forEach((file, stamp) -> jobs.add(pool.submit(() -> compile(file, stamp))));
            for (Future<?> job : jobs) {
                job.get();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while compiling reports", e);
        } catch (java.util.concurrent.ExecutionException e) {
            throw new IllegalStateException("compiling reports failed", e.getCause());
        } finally {
            pool.shutdownNow();
        }
        units = findUnits(files.keySet());
        LOG.info(() -> String.format("loaded %d report units from %d jrxml files in %d ms, %d failed to compile",
                units.size(), files.size(), (System.nanoTime() - start) / 1_000_000, failedCount()));
    }

    void startReloading(Duration interval) {
        if (interval.isZero()) {
            return;
        }
        reloader = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "report-reload");
            thread.setDaemon(true);
            return thread;
        });
        reloader.scheduleWithFixedDelay(this::reloadSafely, interval.toMillis(), interval.toMillis(),
                TimeUnit.MILLISECONDS);
    }

    private void reloadSafely() {
        try {
            reload();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "report reload failed", e);
        }
    }

    /** One poll: compile files that changed and then stayed unchanged for one interval. */
    synchronized void reload() {
        if (!Files.isDirectory(root)) {
            // A mount that went away is not a folder that was emptied.
            LOG.warning(() -> "reports folder " + root + " is not available; keeping the reports loaded");
            return;
        }
        Map<Path, Stamp> files = scanSources();
        for (Map.Entry<Path, Stamp> file : files.entrySet()) {
            Path path = file.getKey();
            Stamp now = file.getValue();
            Entry entry = entries.get(path);
            if (entry != null && entry.stamp().equals(now)) {
                pending.remove(path);
            } else if (now.equals(pending.get(path))) {
                pending.remove(path);
                compile(path, now);
            } else {
                pending.put(path, now);
            }
        }
        Set<Path> gone = new HashSet<>(entries.keySet());
        gone.removeAll(files.keySet());
        gone.removeIf(path -> !path.getFileName().toString().endsWith(".jrxml"));
        for (Path path : gone) {
            entries.remove(path);
            LOG.info(() -> "removed " + relative(path));
        }
        pending.keySet().retainAll(files.keySet());
        Map<String, Unit> found = findUnits(files.keySet());
        found.keySet().stream().filter(name -> !units.containsKey(name))
                .forEach(name -> LOG.info(() -> "new report unit " + name));
        units = found;
    }

    Optional<Unit> unit(String path) {
        return Optional.ofNullable(units.get(path));
    }

    Collection<Unit> units() {
        return units.values();
    }

    int unitCount() {
        return units.size();
    }

    int failedCount() {
        return (int) entries.values().stream().filter(entry -> entry.error() != null).count();
    }

    /** The unit's main report, or an error the caller can answer with. */
    JasperReport mainReport(Unit unit) {
        Entry entry = entries.get(unit.main());
        if (entry == null || entry.report() == null) {
            throw new HttpError(500, "report " + unit.path() + " does not compile");
        }
        return entry.report();
    }

    /**
     * A subreport file: a compiled jrxml from memory, or a serialized .jasper. Compiles
     * on demand if the file appeared after the last poll.
     */
    JasperReport report(Path file) {
        String name = file.getFileName().toString();
        if (name.endsWith(".jasper")) {
            try {
                return (JasperReport) JRLoader.loadObject(context, file.toFile());
            } catch (JRException | ClassCastException e) {
                throw new JRRuntimeException("cannot load " + relative(file) + ": " + e.getMessage(), e);
            }
        }
        Entry entry = entries.get(file);
        if (entry == null) {
            synchronized (this) {
                entry = entries.get(file);
                if (entry == null) {
                    compile(file, stamp(file));
                    entry = entries.get(file);
                    if (entry.report() == null) {
                        // It may have been half-written (copied in place, without a temporary
                        // file): not kept, so the next request or poll compiles it again.
                        entries.remove(file);
                    }
                }
            }
        }
        if (entry.report() == null) {
            throw new JRRuntimeException("subreport " + relative(file) + " does not compile: " + entry.error());
        }
        return entry.report();
    }

    /**
     * Resolves a resource location the way JasperReports Server does for a report unit:
     * {@code repo:name} (or a bare name) is a file of the unit, {@code repo:/a/b} a path
     * below the root. A location ending in {@code .jasper} takes the jrxml beside it
     * when there is one, so a Studio project's {@code sub.jasper} reference works with
     * only the source deployed. Returns null when the location is not a file below the
     * root, so the next repository service (classpath, URLs) can try it.
     */
    Path resolve(Unit unit, String location) {
        if (location == null || location.isEmpty() || location.indexOf('\0') >= 0) {
            return null;
        }
        String name = location.startsWith(REPO_PREFIX) ? location.substring(REPO_PREFIX.length()) : location;
        Path candidate;
        if (name.startsWith("/")) {
            candidate = root.resolve(name.substring(1));
        } else if (name.contains(":") || name.contains("\\")) {
            return null;
        } else {
            candidate = unit.dir().resolve(name);
        }
        candidate = candidate.normalize();
        if (!candidate.startsWith(root) || isHidden(candidate)) {
            return null;
        }
        String fileName = candidate.getFileName() == null ? "" : candidate.getFileName().toString();
        if (fileName.endsWith(".jasper")) {
            Path source = candidate.resolveSibling(fileName.substring(0, fileName.length() - ".jasper".length())
                    + ".jrxml");
            if (Files.isRegularFile(source)) {
                return source;
            }
        }
        return Files.isRegularFile(candidate) ? candidate : null;
    }

    @Override
    public void close() {
        if (reloader != null) {
            reloader.shutdownNow();
        }
    }

    private void compile(Path file, Stamp stamp) {
        long start = System.nanoTime();
        try {
            JasperDesign design = JRXmlLoader.load(context, file.toFile());
            JasperReport report = JasperCompileManager.getInstance(context).compile(design);
            Entry previous = entries.put(file, new Entry(report, stamp, null));
            if (previous != null) {
                LOG.info(() -> String.format("recompiled %s in %d ms", relative(file),
                        (System.nanoTime() - start) / 1_000_000));
            }
        } catch (JRException | RuntimeException e) {
            Entry previous = entries.get(file);
            JasperReport keep = previous == null ? null : previous.report();
            String error = isOldFormat(file)
                    ? "it is in the format of JasperReports 6 or older; convert it to the format of version 7"
                    : e.getMessage() == null ? e.getClass().getName() : e.getMessage();
            entries.put(file, new Entry(keep, stamp, error));
            LOG.warning(() -> "cannot compile " + relative(file)
                    + (keep == null ? "" : "; keeping the previous version") + ": " + error);
            LOG.log(Level.FINE, "compile failure", e);
        }
    }

    /**
     * Whether the root element carries the namespace every jrxml had before version 7. The
     * library says only "Unable to load report" about such a file.
     */
    private static boolean isOldFormat(Path file) {
        XMLInputFactory factory = XMLInputFactory.newInstance();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        try (InputStream in = Files.newInputStream(file)) {
            XMLStreamReader reader = factory.createXMLStreamReader(in);
            try {
                while (reader.hasNext()) {
                    if (reader.next() == XMLStreamConstants.START_ELEMENT) {
                        return OLD_NAMESPACE.equals(reader.getNamespaceURI());
                    }
                }
            } finally {
                reader.close();
            }
        } catch (IOException | XMLStreamException e) {
            // Unreadable or no XML: the library's own message says what is wrong.
        }
        return false;
    }

    /**
     * Lists every jrxml below the root. An unreadable folder throws: a poll then
     * changes nothing (the next one retries), and a start fails with the reason.
     */
    private Map<Path, Stamp> scanSources() {
        if (!Files.isDirectory(root)) {
            LOG.warning(() -> "reports folder " + root + " does not exist");
            return Map.of();
        }
        Map<Path, Stamp> files = new HashMap<>();
        try (Stream<Path> walk = Files.walk(root)) {
            walk.filter(path -> !isHidden(path))
                    .filter(path -> path.getFileName().toString().endsWith(".jrxml"))
                    .forEach(path -> {
                        try {
                            BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class);
                            if (attributes.isRegularFile()) {
                                files.put(path, new Stamp(attributes.lastModifiedTime(), attributes.size()));
                            }
                        } catch (IOException e) {
                            // Deleted between listing and reading: the next poll sees it gone.
                        }
                    });
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read the reports folder " + root, e);
        }
        return files;
    }

    /**
     * Some copy tools, such as rsync, write into hidden temporary files; Studio, editors
     * and Git can leave hidden folders. They are neither scanned nor resolved.
     */
    private boolean isHidden(Path path) {
        for (Path part : root.relativize(path)) {
            if (part.toString().startsWith(".")) {
                return true;
            }
        }
        return false;
    }

    /** The units whose main report has been compiled (or has failed to); a new one waits for its first compile. */
    private Map<String, Unit> findUnits(Set<Path> sources) {
        Map<String, Unit> found = new HashMap<>();
        for (Path source : sources) {
            if (!MAIN.equals(source.getFileName().toString()) || !entries.containsKey(source)) {
                continue;
            }
            Path dir = source.getParent();
            if (dir.equals(root)) {
                continue;
            }
            List<String> segments = new ArrayList<>();
            root.relativize(dir).forEach(segment -> segments.add(segment.toString()));
            if (segments.stream().allMatch(ReportPath::isValidSegment)) {
                String name = String.join("/", segments);
                found.put(name, new Unit(name, dir, source));
            }
        }
        return Map.copyOf(found);
    }

    private static Stamp stamp(Path file) {
        try {
            BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
            return new Stamp(attributes.lastModifiedTime(), attributes.size());
        } catch (IOException e) {
            throw new JRRuntimeException("cannot read " + file.getFileName() + ": " + e.getMessage(), e);
        }
    }

    private String relative(Path file) {
        return root.relativize(file).toString();
    }
}
