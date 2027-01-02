package at.optit.jrrender;

import java.io.File;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;

import net.sf.jasperreports.engine.JRRuntimeException;
import net.sf.jasperreports.engine.JasperReportsContext;
import net.sf.jasperreports.repo.DefaultRepositoryService;
import net.sf.jasperreports.repo.FileRepositoryService;
import net.sf.jasperreports.repo.InputStreamResource;
import net.sf.jasperreports.repo.ReportResource;
import net.sf.jasperreports.repo.RepositoryContext;
import net.sf.jasperreports.repo.RepositoryService;
import net.sf.jasperreports.repo.Resource;
import net.sf.jasperreports.repo.ResourceBundleResource;

/**
 * Resolves the resource locations of one fill (subreports, images, ...) against the
 * report unit being rendered, as JasperReports Server does: a local name always
 * means the top-level unit's file, also inside a shared subreport.
 *
 * <p>Subreports come compiled from the {@link ReportStore}; other resource types are
 * read from the resolved file. A location that is not a file below the reports root
 * is looked up on the classpath (the fonts of font extensions, for one) or fetched
 * when it is an http(s) URL; it is never read as any other file.
 *
 * <p>A report is code, and a caller can choose a location a report builds from a
 * parameter. So nothing that carries code is fetched: no report and no data adapter,
 * only what {@link #WEB_TYPES} lists.
 */
final class UnitRepositoryService implements RepositoryService {

    /**
     * What an http(s) URL may be fetched as: plain bytes (images, style templates, data
     * files) and message bundles. A compiled report would run its expressions, and
     * reading it deserializes Java objects; a data adapter can name jars and drivers.
     */
    private static final Set<Class<? extends Resource>> WEB_TYPES =
            Set.of(InputStreamResource.class, ResourceBundleResource.class);

    private final ReportStore store;
    private final ReportStore.Unit unit;
    private final FileRepositoryService files;
    private final DefaultRepositoryService webAndClasspath;

    UnitRepositoryService(JasperReportsContext context, ReportStore store, ReportStore.Unit unit) {
        this.store = store;
        this.unit = unit;
        // Only paths from ReportStore.resolve reach it, absolute and already confined to
        // the reports root; resolving absolute paths is what it has to do with them.
        this.files = new FileRepositoryService(context, "/", true);
        this.webAndClasspath = new WebAndClasspathRepositoryService(context);
    }

    @Override
    public Resource getResource(String uri) {
        return null;
    }

    @Override
    public <K extends Resource> K getResource(String uri, Class<K> resourceType) {
        Path file = store.resolve(unit, uri);
        if (file != null) {
            if (resourceType == ReportResource.class) {
                ReportResource resource = new ReportResource();
                resource.setReport(store.report(file));
                return resourceType.cast(resource);
            }
            return files.getResource(file.toString(), resourceType);
        }
        // Past this point only a classpath name (no scheme) or an http(s) URL; a
        // file: URL, a jar: URL or an unresolved repo: location is not found.
        if (uri == null || !(isWebUrl(uri) || uri.indexOf(':') < 0)) {
            return null;
        }
        if (isWebUrl(uri) && !WEB_TYPES.contains(resourceType)) {
            throw new JRRuntimeException("a " + resourceType.getSimpleName() + " is not fetched from the web: " + uri);
        }
        return webAndClasspath.getResource(uri, resourceType);
    }

    @Override
    public void saveResource(String uri, Resource resource) {
        throw new UnsupportedOperationException("the report repository is read-only");
    }

    private static boolean isWebUrl(String uri) {
        String lower = uri.toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    /**
     * JasperReports' default repository without its file lookup: given a URL it
     * fetches it, given a name it searches the classpath.
     */
    private static final class WebAndClasspathRepositoryService extends DefaultRepositoryService {

        WebAndClasspathRepositoryService(JasperReportsContext context) {
            super(context);
        }

        // The only file lookup of DefaultRepositoryService.getInputStream;
        // UnitRepositoryServiceTest pins that it stays off.
        @Override
        protected File resolveFile(RepositoryContext context, String uri) {
            return null;
        }
    }
}
