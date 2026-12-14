package lol.jobb.shortlink.service.impl;

import com.alibaba.excel.EasyExcel;
import com.fasterxml.jackson.databind.ObjectMapper;
import lol.jobb.shortlink.auth.Actor;
import lol.jobb.shortlink.common.Problem;
import lol.jobb.shortlink.domain.dto.AnalyticsScope;
import lol.jobb.shortlink.mapper.ExportMapper;
import lol.jobb.shortlink.mapper.ExportReader;
import lol.jobb.shortlink.service.IAnalyticsService;
import lol.jobb.shortlink.service.IExportService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** 报表导出业务实现。 */
@Service
public class ExportServiceImpl implements IExportService {
    private final ExportReader reader;
    private final ExportMapper mapper;
    private final IAnalyticsService query;
    private final Path root;
    private final ObjectMapper json;
    private final TransactionTemplate tx;

    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(20), r -> new Thread(r, "xlsx-export"), new ThreadPoolExecutor.AbortPolicy());

    public ExportServiceImpl(ExportReader reader, ExportMapper mapper, IAnalyticsService query,
            @Value("${shortlink.export-dir}") String dir, ObjectMapper json, PlatformTransactionManager manager)
            throws Exception {
        this.reader = reader;
        this.mapper = mapper;
        this.query = query;
        this.root = Path.of(dir).toAbsolutePath().normalize();
        this.json = json;
        this.tx = new TransactionTemplate(manager);
        Files.createDirectories(root);
        mapper.failInterrupted();
        try (var files = Files.list(root)) {
            files.filter(p -> p.getFileName().toString().endsWith(".part")).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (Exception ignored) {
                }
            });
        }
    }

    @Override
    public Object create(Map<String, ?> params) {
        var actor = Actor.current();
        actor.write();
        String type = Objects.toString(params.get("exportType"), "STATISTICS");
        Problem.require(Set.of("ACCESS_LOGS", "STATISTICS").contains(type), "导出类型无效");
        var scope = query.scope(params);
        var members = query.members(scope);
        Problem.require(members.size() <= 10000, "导出范围过大，请选择更小分组");
        long id = Objects.requireNonNull(tx.execute(t -> {
            mapper.lock(actor.userId());
            if (mapper.countRunning(actor.userId()) > 0) {
                throw new Problem(409, "已有导出任务正在运行");
            }
            try {
                return mapper.insertTask(actor.userId(), type,
                        json.writeValueAsString(Map.of("scopeType", scope.type(), "scopeId", "" + scope.id(),
                                "linkIds", members.stream().map(Object::toString).toList(), "startDate",
                                scope.start().toString(), "endDate", scope.end().toString())));
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                throw new IllegalStateException(e);
            }
        }));
        try {
            executor.execute(() -> run(id, scope, members, type));
        } catch (RejectedExecutionException full) {
            fail(id, "导出队列已满，请稍后重试");
            throw new Problem(503, "导出队列已满，任务已标记失败");
        }
        return Map.of("taskId", "" + id, "status", "PENDING", "exportedRows", 0);
    }

    private void run(long id, AnalyticsScope scope, List<Long> members, String type) {
        if (mapper.startTask(id) != 1) {
            return;
        }
        Path temp = root.resolve(id + ".part"), file = root.resolve(id + ".xlsx");
        long total = 0;
        try {
            List<String> columns = type.equals("ACCESS_LOGS")
                    ? List.of("id", "linkId", "name", "accessTime", "browser", "os", "device", "sourceDomain")
                    : List.of("linkId", "name", "statDate", "pv", "uv");
            try (var writer = EasyExcel.write(temp.toFile())
                    .excelType(com.alibaba.excel.support.ExcelTypeEnum.XLSX)
                    .head(columns.stream().map(List::of).toList()).build()) {
                boolean logs = type.equals("ACCESS_LOGS");
                var args = new ArrayList<Object>();
                args.add(scope.user());
                args.addAll(members);
                args.add(scope.start());
                args.add(scope.end());
                if (logs) {
                    args.set(args.size() - 2, java.sql.Timestamp
                            .from(scope.start().atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant()));
                    args.set(args.size() - 1, java.sql.Timestamp
                            .from(scope.end().plusDays(1).atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant()));
                }
                if (!logs) {
                    long pv = reader.pageViews(members, args);
                    long uv = reader.visitors(members, args);
                    var summary = EasyExcel.writerSheet(0, "汇总").head(List.of(List.of("指标"), List.of("值")))
                            .build();
                    writer.write(
                            List.of(List.of("范围", scope.type() + " " + scope.id()),
                                    List.of("开始日期", scope.start().toString()),
                                    List.of("结束日期", scope.end().toString()), List.of("时区", "Asia/Shanghai"),
                                    List.of("链接数", members.size()), List.of("PV", pv), List.of("去重 UV", uv)),
                            summary);
                }
                int sheetNo = logs ? 0 : 1, sheetRows = 0;
                var sheet = EasyExcel.writerSheet(sheetNo, "数据1").build();
                writer.write(Collections.emptyList(), sheet);
                long cursor = 0;
                Object boundary = null;
                while (true) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw new InterruptedException();
                    }
                    var rows = reader.page(logs, members, args, boundary, cursor);
                    if (rows.isEmpty()) {
                        break;
                    }
                    var last = rows.get(rows.size() - 1);
                    cursor = Long.parseLong(last.get(logs ? "id" : "linkId").toString());
                    boundary = logs ? last.get("accessTime") : last.get("statDate");
                    if (sheetRows + rows.size() > 1000000) {
                        sheet = EasyExcel.writerSheet(++sheetNo, "数据" + (sheetNo + (logs ? 1 : 0))).build();
                        sheetRows = 0;
                    }
                    var data = new ArrayList<List<Object>>();
                    for (var row : rows) {
                        var line = new ArrayList<Object>();
                        for (String c : columns) {
                            Object value = row.get(c);
                            String text = value == null ? "" : value.toString();
                            if (!text.isEmpty() && "=+-@".indexOf(text.charAt(0)) >= 0) {
                                text = "'" + text;
                            }
                            line.add(value instanceof Number ? value : text);
                        }
                        data.add(line);
                    }
                    writer.write(data, sheet);
                    total += rows.size();
                    sheetRows += rows.size();
                    mapper.recordProgress(total, id);
                    if (Files.size(temp) > 512L * 1024 * 1024) {
                        throw new IllegalStateException("文件超过512MB限制");
                    }
                }
            }
            if (Files.size(temp) > 512L * 1024 * 1024) {
                throw new IllegalStateException("文件超过512MB限制");
            }
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            mapper.complete(file.getFileName().toString(), Files.size(file), total, id);
        } catch (Exception e) {
            try {
                Files.deleteIfExists(file);
                Files.deleteIfExists(temp);
            } catch (Exception ignored) {
            }
            fail(id, "导出失败，请缩小范围后重试");
        }
    }

    private void fail(long id, String message) {
        mapper.fail(message, id);
    }

    @Override
    public Object list(int page, int size) {
        Problem.require(page >= 1 && size >= 1 && size <= 100, "分页参数无效");
        long user = Actor.current().userId();
        return Map.of("records", mapper.listTasks(user, size, (page - 1L) * size), "total",
                mapper.countTasks(user));
    }

    @Override
    public Map<String, Object> status(long id) {
        var row = mapper.findTask(id, Actor.current().userId());
        if ("SUCCESS".equals(row.get("status"))) {
            row.put("downloadUrl", "/api/exports/" + id + "/download");
        }
        return row;
    }

    @Override
    public Path download(long id) {
        var row = mapper.findDownload(id, Actor.current().userId());
        if (!"SUCCESS".equals(row.get("status")) || !Boolean.TRUE.equals(row.get("valid"))
                && !Integer.valueOf(1).equals(row.get("valid")) && !Long.valueOf(1).equals(row.get("valid"))) {
            throw new Problem(410, "文件未完成或已过期");
        }
        Path path = root.resolve(Objects.toString(row.get("filePath"))).normalize();
        if (!path.startsWith(root) || !Files.isRegularFile(path)) {
            throw Problem.missing();
        }
        return path;
    }

    @Scheduled(fixedDelay = 300000)
    public void cleanup() {
        var rows = mapper.expiredTasks();
        for (var row : rows) {
            try {
                Path p = root.resolve(row.get("filePath").toString()).normalize();
                if (p.startsWith(root)) {
                    Files.deleteIfExists(p);
                }
                mapper.expire(row.get("id"));
            } catch (Exception ignored) {
            }
        }
    }

    @jakarta.annotation.PreDestroy
    public void stop() throws InterruptedException {
        executor.shutdown();
        if (!executor.awaitTermination(20, TimeUnit.SECONDS)) {
            executor.shutdownNow();
        }
    }
}
