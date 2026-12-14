package lol.jobb.shortlink.service;

import java.nio.file.Path;
import java.util.Map;

/** 报表导出。 */
public interface IExportService {
    Object create(Map<String, ?> params);

    Object list(int page, int size);

    Map<String, Object> status(long id);

    Path download(long id);
}
