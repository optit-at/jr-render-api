package at.optit.jrrender;

import java.util.List;

import net.sf.jasperreports.engine.JasperReportsContext;
import net.sf.jasperreports.engine.SimpleJasperReportsContext;
import net.sf.jasperreports.repo.RepositoryService;

/**
 * The JasperReports context of one fill and its export. Its only repository is the
 * report unit's ({@link UnitRepositoryService}): JasperReports' default repository,
 * which a plain child context would still consult after it, reads absolute paths,
 * {@code file:} URLs and paths relative to the working directory, so a location a
 * report builds from a parameter could reach any file the service can read.
 */
final class UnitContext extends SimpleJasperReportsContext {

    private final List<RepositoryService> repository;

    UnitContext(JasperReportsContext parent, ReportStore store, ReportStore.Unit unit) {
        super(parent);
        this.repository = List.of(new UnitRepositoryService(this, store, unit));
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> List<T> getExtensions(Class<T> extensionType) {
        if (extensionType == RepositoryService.class) {
            return (List<T>) repository;
        }
        return super.getExtensions(extensionType);
    }
}
