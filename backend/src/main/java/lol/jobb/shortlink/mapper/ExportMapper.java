package lol.jobb.shortlink.mapper;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import lol.jobb.shortlink.domain.ExportTask;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

@Repository
@RequiredArgsConstructor
public class ExportMapper {
    private final Store store;
    private final AccountMapper accounts;
    private final ExportTaskMapper records;

    public void lock(long userId) {
        accounts.lock(userId);
    }

    public int failInterrupted() {
        return records.update(null, Wrappers.<ExportTask>lambdaUpdate()
                .in(ExportTask::getStatus, "PENDING", "RUNNING")
                .set(ExportTask::getStatus, "FAILED")
                .set(ExportTask::getErrorMessage, "服务重启，请重新提交")
                .setSql("finished_at=utc_timestamp(3)"));
    }

    public long countRunning(long user) {
        return records.selectCount(Wrappers.<ExportTask>lambdaQuery()
                .eq(ExportTask::getUserId, user)
                .in(ExportTask::getStatus, "PENDING", "RUNNING"));
    }

    public long insertTask(long user, String type, String params) {
        ExportTask task = new ExportTask();
        task.setUserId(user);
        task.setExportType(type);
        task.setQueryParams(params);
        records.insert(task);
        return task.getId();
    }

    public int startTask(long id) {
        return records.update(null, Wrappers.<ExportTask>lambdaUpdate()
                .eq(ExportTask::getId, id)
                .eq(ExportTask::getStatus, "PENDING")
                .set(ExportTask::getStatus, "RUNNING")
                .setSql("started_at=utc_timestamp(3)"));
    }

    public int recordProgress(long rows, long id) {
        return records.update(null, Wrappers.<ExportTask>lambdaUpdate()
                .eq(ExportTask::getId, id)
                .set(ExportTask::getExportedRows, rows));
    }

    public int complete(String file, long size, long rows, long id) {
        return records.update(null, Wrappers.<ExportTask>lambdaUpdate()
                .eq(ExportTask::getId, id)
                .set(ExportTask::getStatus, "SUCCESS")
                .set(ExportTask::getFilePath, file)
                .set(ExportTask::getFileSize, size)
                .set(ExportTask::getExportedRows, rows)
                .setSql("finished_at=utc_timestamp(3), expire_at=utc_timestamp(3)+interval 24 hour"));
    }

    public int fail(String message, long id) {
        return records.update(null, Wrappers.<ExportTask>lambdaUpdate()
                .eq(ExportTask::getId, id)
                .set(ExportTask::getStatus, "FAILED")
                .set(ExportTask::getErrorMessage, message)
                .setSql("finished_at=utc_timestamp(3)"));
    }

    public List<Map<String, Object>> listTasks(long user, int size, long offset) {
        return store.rows("select id,export_type,case when status='SUCCESS' and expire_at<=utc_timestamp(3) then "
                + "'EXPIRED' else status end as "
                + "status,exported_rows,file_size,error_message,created_at,finished_at,expire_at from "
                + "export_task where user_id=? order by id desc limit ? offset ?", user, size, offset);
    }

    public long countTasks(long user) {
        return records.selectCount(Wrappers.<ExportTask>lambdaQuery().eq(ExportTask::getUserId, user));
    }

    public Map<String, Object> findTask(long id, long user) {
        return store.one("select id,export_type,case when status='SUCCESS' and expire_at<=utc_timestamp(3) then "
                + "'EXPIRED' else status end as "
                + "status,exported_rows,file_size,error_message,created_at,finished_at,expire_at from "
                + "export_task where id=? and user_id=?", id, user);
    }

    public Map<String, Object> findDownload(long id, long user) {
        return store
                .one("select status,file_path,expire_at>utc_timestamp(3) valid from export_task where id=? and "
                        + "user_id=?", id, user);
    }

    public List<Map<String, Object>> expiredTasks() {
        return store.rows(
                "select id,file_path from export_task where status='SUCCESS' and expire_at<=utc_timestamp(3)");
    }

    public int expire(Object id) {
        return records.update(null, Wrappers.<ExportTask>lambdaUpdate()
                .eq(ExportTask::getId, id)
                .set(ExportTask::getStatus, "EXPIRED"));
    }
}
