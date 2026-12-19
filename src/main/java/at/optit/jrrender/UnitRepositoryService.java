package at.optit.jrrender;

import java.nio.file.Path;

import net.sf.jasperreports.engine.JasperReportsContext;
import net.sf.jasperreports.repo.FileRepositoryService;
import net.sf.jasperreports.repo.ReportResource;
import net.sf.jasperreports.repo.RepositoryService;
import net.sf.jasperreports.repo.Resource;

/**
 * Resolves the resource locations of one fill (subreports, images, ...) against the
 * report unit being rendered, as JasperReports Server does: a local name always
 * means the top-level unit's file, also inside a shared subreport.
 *
 * <p>Subreports come compiled from the {@link ReportStore}; other resource types are
 * read from the resolved file. A location that is not a file below the reports root
 * yields null, so the default services (classpath, for the fonts of font extensions)
 * still get their turn.
 */
final class UnitRepositoryService implements RepositoryService {

    private final ReportStore store;
    private final ReportStore.Unit unit;
    private final FileRepositoryService files;

    UnitRepositoryService(JasperReportsContext context, ReportStore store, ReportStore.Unit unit) {
        this.store = store;
        this.unit = unit;
        // Only paths from ReportStore.resolve reach it, absolute and already confined to
        // the reports root; resolving absolute paths is what it has to do with them.
        this.files = new FileRepositoryService(context, "/", true);
    }

    @Override
    public Resource getResource(String uri) {
        return null;
    }

    @Override
    public <K extends Resource> K getResource(String uri, Class<K> resourceType) {
        Path file = store.resolve(unit, uri);
        if (file == null) {
            return null;
        }
        if (resourceType == ReportResource.class) {
            ReportResource resource = new ReportResource();
            resource.setReport(store.report(file));
            return resourceType.cast(resource);
        }
        return files.getResource(file.toString(), resourceType);
    }

    @Override
    public void saveResource(String uri, Resource resource) {
        throw new UnsupportedOperationException("the report repository is read-only");
    }
}
