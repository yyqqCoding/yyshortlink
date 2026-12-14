package lol.jobb.shortlink.mcp;

import lol.jobb.shortlink.auth.Actor;
import lol.jobb.shortlink.domain.dto.LinkCreateDTO;
import lol.jobb.shortlink.service.IAnalyticsService;
import lol.jobb.shortlink.service.IExportService;
import lol.jobb.shortlink.service.IGroupService;
import lol.jobb.shortlink.service.ILinkService;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
public class McpTools {
    private final IGroupService groups;
    private final ILinkService links;
    private final IAnalyticsService analytics;
    private final IExportService exports;

    public McpTools(IGroupService groups, ILinkService links, IAnalyticsService analytics,
            IExportService exports) {
        this.groups = groups;
        this.links = links;
        this.analytics = analytics;
        this.exports = exports;
    }

    private void writable() {
        if (Actor.current().authType().equals("MCP")) {
            Actor.current().write();
        }
    }

    @Tool(name = "list_groups", description = "列出当前用户全部分组及未删除链接数量")
    public Object listGroups() {
        return groups.list();
    }

    @Tool(name = "create_group", description = "创建分组，最多100个")
    public Object createGroup(String name) {
        writable();
        return groups.create(name);
    }

    @Tool(name = "rename_group", description = "重命名本人分组，默认分组可重命名")
    public Object renameGroup(String groupId, String name) {
        writable();
        return groups.rename(Long.parseLong(groupId), name);
    }

    @Tool(name = "create_short_link", description = "创建8位随机短码，目标必须为外部HTTP(S)网址")
    public Object createLink(String targetUrl, String name, @ToolParam(required = false) String remark,
            @ToolParam(required = false) String groupId, @ToolParam(required = false) String expireAt) {
        writable();
        return links.create(new LinkCreateDTO(targetUrl, name, remark,
                groupId == null ? null : Long.valueOf(groupId), expireAt));
    }

    @Tool(name = "batch_create_short_links", description = "原子创建1至100条短链接")
    public Object batchCreate(List<LinkCreateDTO> items) {
        writable();
        return links.batch(items);
    }

    @Tool(name = "list_short_links", description = "搜索分页列出本人短链接，pageSize最多100")
    public Object listLinks(@ToolParam(required = false) String groupId,
            @ToolParam(required = false) String keyword, @ToolParam(required = false) String status,
            @ToolParam(required = false) Integer page, @ToolParam(required = false) Integer pageSize) {
        return links.list(groupId == null ? null : Long.valueOf(groupId), keyword, status, page == null ? 1 : page,
                pageSize == null ? 20 : pageSize);
    }

    @Tool(name = "get_short_link", description = "获取本人链接及历史删除状态")
    public Object getLink(String linkId) {
        return links.detail(Long.parseLong(linkId));
    }

    @Tool(name = "update_short_link",
            description = "修改链接目标、名称、备注、有效期和分组，不能修改短码。changes可含targetUrl/name/remark/expireAt/groupId")
    public Object updateLink(String linkId, Map<String, Object> changes) {
        writable();
        return links.update(Long.parseLong(linkId), changes);
    }

    @Tool(name = "set_link_status", description = "启用或停用链接，status为0或1")
    public Object status(String linkId, int status) {
        writable();
        return links.change(List.of(Long.valueOf(linkId)), "status", null, status);
    }

    @Tool(name = "move_short_links", description = "迁移1至100条本人链接到本人分组")
    public Object move(List<String> linkIds, String groupId) {
        writable();
        return links.change(linkIds.stream().map(Long::valueOf).toList(), "move", Long.valueOf(groupId), null);
    }

    @Tool(name = "get_statistics_overview", description = "精确PV/UV。query含scopeType(LINK/GROUP)、scopeId、range(TODAY/"
            + "YESTERDAY/LAST_7_DAYS/LAST_30_DAYS/ALL/CUSTOM)，CUSTOM需startDate/endDate")
    public Object overview(Map<String, Object> query) {
        return analytics.overview(analytics.scope(query));
    }

    @Tool(name = "get_visit_trend", description = "查询趋势，最多366点，query为统计范围")
    public Object trend(Map<String, Object> query, @ToolParam(required = false) String granularity) {
        return analytics.trend(analytics.scope(query), granularity);
    }

    @Tool(name = "get_visit_distribution", description = "按BROWSER/OS/DEVICE/SOURCE/HOUR/WEEKDAY查询PV分布")
    public Object distribution(Map<String, Object> query, String dimensionType,
            @ToolParam(required = false) Integer topN) {
        return analytics.distribution(analytics.scope(query), dimensionType, topN == null ? 10 : topN);
    }

    @Tool(name = "compare_short_links", description = "比较2至20条本人链接，跨链接UV不能累加")
    public Object compare(List<String> linkIds, Map<String, Object> query) {
        return analytics.compare(linkIds.stream().map(Long::valueOf).toList(), query);
    }

    @Tool(name = "get_statistics_report", description = "综合统计报告含总览、趋势、四类维度、新老访客")
    public Object report(Map<String, Object> query) {
        return analytics.report(analytics.scope(query));
    }

    @Tool(name = "export_statistics", description = "异步导出，exportType为ACCESS_LOGS或STATISTICS。query为统计范围，文件仅可登录Web下载")
    public Object export(String exportType, Map<String, Object> query) {
        writable();
        var p = new HashMap<String, Object>(query);
        p.put("exportType", exportType);
        return exports.create(p);
    }

    @Tool(name = "get_export_status", description = "查询本人导出任务状态和Web下载地址")
    public Object exportStatus(String taskId) {
        return exports.status(Long.parseLong(taskId));
    }
}
